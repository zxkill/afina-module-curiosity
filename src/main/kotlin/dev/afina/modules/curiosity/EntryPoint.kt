package dev.afina.modules.curiosity

import dev.afina.core.integrations.BuiltinModule
import dev.afina.core.integrations.ModuleFactory
import dev.afina.core.integrations.ModuleHost
import dev.afina.core.integrations.ModuleManifest
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolCallResult
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.intArg
import dev.afina.core.integrations.stringArg
import dev.afina.core.model.PermissionDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = CuriosityModule(host, manifest)
}

private fun JsonObject.boolArg(name: String): Boolean? =
    stringArg(name)?.trim()?.lowercase()?.let {
        when (it) { "true", "1", "yes", "да" -> true; "false", "0", "no", "нет" -> false; else -> null }
    }

private fun <T> curiosityResult(r: CuriosityResult, block: () -> T): ToolCallResult =
    if (r.ok) ToolCallResult(true, r.message) else ToolCallResult.failure(r.errorCode.ifBlank { "failed" }, r.message)

private fun jStr(o: JsonObject, name: String): String? = (o[name] as? JsonPrimitive)?.contentOrNull
private fun jInt(o: JsonObject, name: String): Int? = (o[name] as? JsonPrimitive)?.intOrNull
private fun jBool(o: JsonObject, name: String): Boolean? = (o[name] as? JsonPrimitive)?.booleanOrNull
private fun jObj(o: JsonObject, name: String): JsonObject? = o[name] as? JsonObject
private fun parseJsonObj(raw: String): JsonObject? = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()

private data class FlushOutcome(val confirmed: Int, val pending: Int, val detail: String)

private data class LookupOutcome(
    val ok: Boolean, val errorCode: String = "", val message: String = "",
    val sourceIds: List<String> = emptyList(), val originalId: String = "", val originalTitle: String = "",
    val originalUrl: String = "", val originalDate: Long = 0L,
    val queryUsed: String = "", val wikiQuery: String = "", val contraQuery: String = "",
    val retellingVerified: Int = 0, val retellingUnclear: Int = 0, val citingCount: Int = 0,
    val contradictionVerifiedId: String = "", val contradictionTitle: String = "",
    val contradictionUrl: String = "", val contradictionDate: Long = 0L,
    val relationAgent: String = "", val warning: String = "",
)

private data class PublishOutcome(
    val shared: Boolean, val text: String = "", val diaryEventId: String = "",
    val initiativeId: String = "", val sourceRef: String = "",
)

private class CuriosityModule(
    private val host: ModuleHost,
    override val manifest: ModuleManifest,
) : BuiltinModule {
    private val db = CuriosityDb(host.context)
    private val store = SqliteCuriosityStore(host.context, db)
    private val service = CuriosityService(store)
    private val moduleCreatedAt = System.currentTimeMillis()
    private val recoveredUsers: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val hostVersion: String = runCatching {
        val info = host.context.packageManager.getPackageInfo(host.context.packageName, 0)
        info.versionName.orEmpty()
    }.getOrDefault("")

    override suspend fun authorize(context: ToolCallContext, tool: ToolManifest): PermissionDecision? {
        if (context.userId == null) return PermissionDecision(false, reason = "user_required")
        return null
    }

    private fun now() = System.currentTimeMillis()
    private fun epoch(context: ToolCallContext, name: String): Long? =
        context.args.stringArg(name)?.trim()?.toLongOrNull() ?: context.args.intArg(name)?.toLong()

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        val userId = context.userId ?: return ToolCallResult.failure("unauthorized", "Доступно только владельцу.")
        if (recoveredUsers.add(userId)) {
            runCatching { service.recoverStaleRunning(userId, moduleCreatedAt, now()) }
            runCatching { service.syncWorkingCoreVersion(userId, hostVersion, now()) }
        }
        // Resume reconciliation with the home executor as soon as any durable remote
        // cancellation/deletion intent is pending (including after a Core restart).
        if (service.pendingRemoteOps(userId).isNotEmpty()) {
            runCatching { flushRemoteOps(userId, now()) }
        }
        return try {
            when (tool.name) {
                "curiosity_topics" -> topics(context, userId)
                "curiosity_sources" -> sources(context, userId)
                "curiosity_lab" -> lab(context, userId)
                "curiosity_project" -> project(context, userId)
                "curiosity_journal" -> journal(context, userId)
                "curiosity_update" -> update(context, userId)
                else -> ToolCallResult.failure("unknown_tool", "Неизвестный инструмент.")
            }
        } catch (e: Throwable) {
            android.util.Log.e("AfinaCuriosity", "tool ${tool.name} failed: ${e.javaClass.simpleName}", e)
            ToolCallResult.failure("module_error", "Не удалось выполнить действие исследования.")
        }
    }

    // ------------------------------------------------------------ remote executor intent sync

    private suspend fun flushRemoteOps(userId: String, at: Long): FlushOutcome {
        val cfg = service.labConfig(userId)
        val pending = service.pendingRemoteOps(userId)
        if (pending.isEmpty()) return FlushOutcome(0, 0, "")
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) {
            return FlushOutcome(0, pending.size, "нет сохранённых данных подключения исполнителя")
        }
        var confirmed = 0
        var failedDetail = ""
        for (op in pending) {
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    if (op.action == "purge") {
                        LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256,
                            "DELETE", "/v1/jobs/${op.jobId}", timeoutMs = 5000)
                    } else {
                        LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256,
                            "POST", "/v1/jobs/${op.jobId}/cancel", "{}", timeoutMs = 5000)
                    }
                }
            }
            val resp = response.getOrNull()
            if (resp == null) {
                val err = "network:${response.exceptionOrNull()?.javaClass?.simpleName ?: "error"}"
                service.recordRemoteOp(userId, op.id, "pending", err, at)
                failedDetail = err
                break
            }
            when {
                resp.status == 200 -> {
                    val body = parseJsonObj(resp.body)
                    val bodyOk = body?.let { jBool(it, "ok") } != false
                    if (bodyOk) {
                        service.recordRemoteOp(userId, op.id, "confirmed", "http_200", at)
                        confirmed++
                    } else {
                        service.recordRemoteOp(userId, op.id, "pending", "http_200_not_ok", at)
                        failedDetail = "http_200_not_ok"
                    }
                }
                resp.status == 404 -> {
                    service.recordRemoteOp(userId, op.id, "confirmed", "not_found", at)
                    confirmed++
                }
                else -> {
                    service.recordRemoteOp(userId, op.id, "pending", "http_${resp.status}", at)
                    failedDetail = "http_${resp.status}"
                }
            }
        }
        val remaining = service.pendingRemoteOps(userId).size
        return FlushOutcome(confirmed, remaining, failedDetail)
    }

    private fun remoteFlushText(out: FlushOutcome): String = when {
        out.confirmed == 0 && out.pending == 0 -> ""
        out.pending > 0 -> " Подтверждено исполнителем: ${out.confirmed}; ожидает ответа исполнителя: ${out.pending}${if (out.detail.isNotBlank()) " (${out.detail})" else ""}."
        else -> " Исполнитель подтвердил удалённых операций: ${out.confirmed}."
    }

    private fun remoteLabel(job: LabJob): String = when (job.remoteState) {
        "pending" -> when (job.remoteAction) {
            "purge" -> "; удаление на исполнителе ожидает подтверждения"
            "cancel" -> "; отмена на исполнителе ожидает подтверждения"
            else -> "; удалённая операция ожидает подтверждения"
        }
        "confirmed" -> when (job.remoteAction) {
            "purge" -> "; удаление исполнителем подтверждено"
            "cancel" -> "; отмена исполнителем подтверждена"
            else -> "; подтверждено исполнителем"
        }
        else -> ""
    }

    // ------------------------------------------------------------ diary / initiative bridges

    private fun hashText(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private suspend fun publishFinding(
        userId: String, projectId: String, at: Long, priorPublished: Boolean = false,
    ): PublishOutcome {
        val payload = service.sharePayload(userId, projectId, at) ?: return PublishOutcome(false)
        val sourceRef = payload.getValue("sourceRef")
        val attemptId = payload["attemptId"].orEmpty()
        val attempt = service.project(userId, projectId)?.attempts?.firstOrNull { it.id == attemptId }
        val diarySig = hashText(payload.getValue("diaryTitle") + "\n" + payload.getValue("diaryContent"))
        val initiativeSig = hashText(payload.getValue("initiativeTopic") + "\n" + payload.getValue("initiativeReason"))
        val wasPublished = priorPublished || attempt?.publishedDiarySignature?.isNotBlank() == true ||
            attempt?.publishedInitiativeSignature?.isNotBlank() == true
        // Reanalysis/correction replaces the old diary note and initiative reason instead of letting
        // host dedup return a stale conclusion. Unchanged reanalysis keeps the existing delivery.
        val retractedDiary = wasPublished && attempt?.publishedDiarySignature != diarySig
        if (retractedDiary) runCatching { host.diary.retractSource(userId, sourceRef) }
        if (wasPublished && attempt?.publishedInitiativeSignature != initiativeSig) {
            runCatching { host.initiatives.closeInitiativesBySource(userId, sourceRef) }
        }
        var diaryContent = payload.getValue("diaryContent")
        var diaryId = runCatching {
            host.diary.recordEvent(userId, payload.getValue("diaryTitle"), diaryContent,
                sourceRef, "result", at, payload.getValue("dedupKey"))
        }.getOrNull()
        if (diaryId == null && retractedDiary) {
            // Memory tombstones retracted content hashes; a restored identical conclusion still needs a
            // distinct record after retraction of the stale one.
            diaryContent = diaryContent.take(3400) + " (пересмотр ${at})"
            diaryId = runCatching {
                host.diary.recordEvent(userId, payload.getValue("diaryTitle"), diaryContent,
                    sourceRef, "result", at, payload.getValue("dedupKey"))
            }.getOrNull()
        }
        val initiativeId = runCatching {
            host.initiatives.queueInitiative(userId, payload.getValue("initiativeTopic"),
                payload.getValue("initiativeReason"), sourceRef, payload.getValue("priority").toIntOrNull() ?: 3)
        }.getOrNull()
        if (diaryId != null || initiativeId != null) {
            runCatching {
                service.markUpdateShared(userId, projectId, at,
                    if (diaryId != null) diarySig else "",
                    if (initiativeId != null) initiativeSig else "")
            }
        }
        return PublishOutcome(diaryId != null || initiativeId != null, payload.getValue("text"),
            diaryId.orEmpty(), initiativeId.orEmpty(), sourceRef)
    }

    /** New audited analysis retracts an older diary/initiative publication for the same attempt. */
    private suspend fun retractAttemptPublication(userId: String, projectId: String, attemptId: String, at: Long) {
        val p = service.project(userId, projectId) ?: return
        val sourceRef = "curiosity:${p.topicId}"
        val attempt = p.attempts.firstOrNull { it.id == attemptId }
        val hadStored = attempt?.publishedDiarySignature?.isNotBlank() == true ||
            attempt?.publishedInitiativeSignature?.isNotBlank() == true ||
            attempt?.analysisDecision?.isNotBlank() == true ||
            p.lastSharedAttemptId == attemptId
        if (!hadStored) return
        runCatching { host.diary.retractSource(userId, sourceRef) }
        runCatching { host.initiatives.closeInitiativesBySource(userId, sourceRef) }
        runCatching { service.clearAttemptPublication(userId, projectId, attemptId, at) }
    }

    private suspend fun revokeTopicSourceCopies(
        userId: String, topicIds: Set<String>, retractDiary: Boolean, at: Long,
    ) {
        for (topicId in topicIds) {
            val sourceRef = "curiosity:$topicId"
            runCatching { host.initiatives.closeInitiativesBySource(userId, sourceRef) }
            if (retractDiary) runCatching { host.diary.retractSource(userId, sourceRef) }
        }
    }

    // ------------------------------------------------------------ public sources lookup and honest relation checks

    private suspend fun performPublicLookup(userId: String, topic: InterestTopic, queryOverride: String, at: Long): LookupOutcome {
        val query = service.cloudSearchQuery(userId, topic.id, queryOverride, at)
        if (query.isBlank()) return LookupOutcome(false, "unsafe_or_empty_query", "Не удалось составить безопасный публичный запрос: закрытая деталь не отправляется в сеть.")
        val (fetch, works) = withContext(Dispatchers.IO) { PublicWeb.openAlexSearch(query, 5) }
        if (fetch.status != 200) {
            return LookupOutcome(false, "public_lookup_failed", "Публичный поиск OpenAlex недоступен (HTTP ${fetch.status}); запрос без закрытых деталей: «$query».")
        }
        val original = works.firstOrNull { it.doi.isNotBlank() && it.publishedAt > 0 && it.abstractText.isNotBlank() }
            ?: works.firstOrNull { it.doi.isNotBlank() && it.publishedAt > 0 }
            ?: works.firstOrNull()
            ?: return LookupOutcome(false, "no_public_sources", "Публичных публикаций по безопасному запросу «$query» не найдено.")
        val doiCheck = withContext(Dispatchers.IO) { PublicWeb.verifyOtherDoi(original.url) }
        val originalEvidence = buildString {
            append("OpenAlex API HTTPS 200; запись ${original.openAlexId}; дата ${original.publishedLabel}; DOI ${original.doi.ifBlank { "нет" }}; SHA записи ${original.recordSha256.take(16)}")
            if (doiCheck.first > 0) append("; ссылка DOI ответила HTTP ${doiCheck.first}")
        }
        val (origRes, originalSource) = service.addSource(
            userId, topic.id, "publication", original.title, original.url, origin = "OpenAlex",
            author = original.authors, originalPublishedAt = original.publishedAt, retrievedAt = at,
            note = original.abstractText.take(600), verified = true, httpStatus = fetch.status,
            contentSha256 = original.recordSha256, evidence = originalEvidence, queryUsed = query,
            relationStatus = "original", relationEvidence = "Первичная запись OpenAlex HTTPS 200", now = at,
        )
        if (!origRes.ok || originalSource == null) return LookupOutcome(false, origRes.errorCode, origRes.message)
        val sourceIds = mutableListOf(originalSource.id)
        val warnings = mutableListOf<String>()

        // Wikipedia pages are never assumed to be retellings of the first paper. Fetch
        // the page wikitext and require an actual DOI/URL reference to the original.
        val safeTitleQuery = service.cloudSearchQuery(userId, topic.id, topic.title, at)
        val wikiQueries = listOf(safeTitleQuery, query).filter { it.isNotBlank() }.distinct()
        val wikiHits = mutableListOf<Triple<WikiHit, WikiSummary, String>>()
        withContext(Dispatchers.IO) {
            outer@ for (wikiQuery in wikiQueries) {
                for (lang in listOf("ru", "en")) {
                    if (wikiHits.size >= 3) break@outer
                    val (wf, hits) = runCatching { PublicWeb.wikiSearch(wikiQuery, lang, 3) }.getOrNull() ?: continue
                    if (wf.status != 200) continue
                    for (hit in hits) {
                        if (wikiHits.size >= 3) break
                        if (wikiHits.any { it.first.title.equals(hit.title, ignoreCase = true) }) continue
                        val (sf, sum) = runCatching { PublicWeb.wikiSummary(hit, lang) }.getOrNull() ?: continue
                        if (sf.status == 200 && sum != null && sum.extract.isNotBlank()) wikiHits += Triple(hit, sum, lang)
                    }
                }
            }
        }
        var retellingVerified = 0
        var retellingUnclear = 0
        for ((hit, sum, lang) in wikiHits.take(3)) {
            val (wt, wikitext) = withContext(Dispatchers.IO) { runCatching { PublicWeb.wikiWikitext(hit, lang) }.getOrNull() }
                ?: (HttpFetch(0, "", "", "") to "")
            val hay = wikitext.lowercase()
            val refs = listOfNotNull(
                original.doi.takeIf { it.isNotBlank() }?.let { "doi:$it" },
                original.url.takeIf { it.isNotBlank() }?.let { "url:$it" },
                original.openAlexId.takeIf { it.isNotBlank() }?.let { "openalex:$it" },
            ).filter { ref ->
                val key = ref.substringAfter(':').lowercase().removePrefix("https://").removePrefix("http://")
                key.length >= 8 && hay.contains(key)
            }
            val linked = wt.status == 200 && refs.isNotEmpty()
            val relStatus = if (linked) "retelling_verified" else "secondary_unclear"
            if (linked) retellingVerified++ else retellingUnclear++
            val evidence = if (linked) {
                "В викитексте страницы (${lang}.wikipedia.org, HTTPS ${wt.status}) найдена ссылка на оригинал: ${refs.joinToString(", ")}; SHA страницы ${wt.sha256.take(12)}"
            } else {
                "В викитексте страницы (${lang}.wikipedia.org, HTTP ${wt.status}) не найдена ссылка/DOI/URL оригинальной публикации; считать пересказом нельзя; SHA ${wt.sha256.take(12)}"
            }
            val (sr, src) = service.addSource(
                userId, topic.id, if (linked) "summary" else "secondary", "Википедия: ${sum.title}", hit.url,
                origin = "Wikipedia ($lang)", author = "Wikipedia", originalPublishedAt = sum.timestampMs,
                retrievedAt = at, retellsSourceId = if (linked) originalSource.id else null,
                note = sum.extract.take(700), verified = true, httpStatus = 200, contentSha256 = sum.contentSha256,
                evidence = "Wikipedia REST summary HTTPS 200; язык $lang", queryUsed = safeTitleQuery.ifBlank { query },
                relationStatus = relStatus, relationEvidence = evidence, now = at,
            )
            if (sr.ok && src != null) sourceIds += src.id
        }
        if (retellingVerified < 2) warnings += "подтверждённых пересказов: $retellingVerified (связь не подтверждена у $retellingUnclear)"

        // Citation-graph links are verified through OpenAlex filter=cites:<id>, not guessed by title.
        var citingCount = 0
        withContext(Dispatchers.IO) { /* network only; state mutation below */ }
        val (citingFetch, citingWorks) = withContext(Dispatchers.IO) { PublicWeb.openAlexCiting(original.openAlexId, 2) }
        if (citingFetch.status == 200) {
            for (cw in citingWorks.take(2)) {
                val (cr, csrc) = service.addSource(
                    userId, topic.id, "citing_publication", cw.title, cw.url, origin = "OpenAlex citation graph",
                    author = cw.authors, originalPublishedAt = cw.publishedAt, retrievedAt = at,
                    note = cw.abstractText.take(450), verified = true, httpStatus = citingFetch.status,
                    contentSha256 = cw.recordSha256,
                    evidence = "OpenAlex API HTTPS 200, filter=cites:${original.openAlexId.substringAfterLast('/')}; дата ${cw.publishedLabel}; DOI ${cw.doi.ifBlank { "нет" }}",
                    queryUsed = "cites:${original.openAlexId.substringAfterLast('/')}",
                    relationStatus = "cites_original",
                    relationEvidence = "Граф цитирования OpenAlex связывает работу с оригиналом (filter=cites); это цитирование, не пересказ и не обязательно согласие",
                    now = at,
                )
                if (cr.ok && csrc != null) { sourceIds += csrc.id; citingCount++ }
            }
        }

        // Candidate contradiction requires comparing concrete claims and exact quotes.
        val contraQuery = service.cloudSearchQuery(userId, topic.id,
            "$query critique OR rebuttal OR \"failure to replicate\" OR contradiction", at)
        var contraVerifiedId = ""; var contraTitle = ""; var contraUrl = ""; var contraDate = 0L; var relationAgent = ""
        if (contraQuery.isNotBlank()) {
            val (cf, cworks) = withContext(Dispatchers.IO) {
                runCatching { PublicWeb.openAlexSearch(contraQuery, 5) }.getOrNull()
            } ?: (HttpFetch(0, "", "", "") to emptyList())
            val candidates = if (cf.status == 200) cworks.filter {
                it.openAlexId != original.openAlexId && !it.title.equals(original.title, ignoreCase = true) && it.abstractText.isNotBlank()
            }.take(2) else emptyList()
            if (candidates.isEmpty()) {
                warnings += "противоречащая публикация не подтверждена: нет кандидатов с аннотациями"
            } else if (original.abstractText.isBlank()) {
                warnings += "противоречащая публикация не подтверждена: нет аннотации оригинала для сопоставления тезисов"
            } else {
                val verdicts = AthenaAgent.verifyCandidateRelations(host, userId, original.title, original.abstractText,
                    candidates.map { Triple(it.openAlexId, it.title, it.abstractText) },
                    "curiosity-rel-${System.nanoTime()}")
                val byId = if (verdicts.ok) verdicts.value.orEmpty().associateBy { it.id } else emptyMap()
                if (verdicts.ok) relationAgent = "${verdicts.provider}/${verdicts.model}"
                else warnings += "содержательное сравнение недоступно: ${verdicts.message.ifBlank { verdicts.errorCode }}"
                for (cand in candidates) {
                    val verdict = byId[cand.openAlexId]
                    val relation = verdict?.relation ?: "unclear"
                    val status = when (relation) {
                        "contradicts" -> "contradicts_verified"
                        "supports" -> "supports_original"
                        "unrelated" -> "unrelated_verified"
                        else -> "relation_unclear"
                    }
                    val evidence = verdict?.evidence ?: ("Связь не подтверждена: ${if (!verdicts.ok) "модель недоступна (${verdicts.errorCode})" else "модель не вернула сравнение для этой работы"}; противоречие не установлено")
                    val note = buildString {
                        append(cand.abstractText.take(450))
                        if (status == "contradicts_verified") {
                            append(" [Сопоставление: тезис оригинала «${verdict?.originalClaim?.take(140)}» против «${verdict?.candidateClaim?.take(140)}»; цитаты подтверждены]")
                        } else if (status == "relation_unclear") {
                            append(" [Связь с оригиналом не подтверждена: ${verdict?.reason?.take(160) ?: "нет содержательного сравнения"}]")
                        }
                    }
                    val (cr, csrc) = service.addSource(
                        userId, topic.id, if (status == "contradicts_verified") "contradicting_publication" else "related_publication",
                        cand.title, cand.url, origin = "OpenAlex", author = cand.authors,
                        originalPublishedAt = cand.publishedAt, retrievedAt = at, note = note,
                        verified = true, httpStatus = cf.status, contentSha256 = cand.recordSha256,
                        evidence = "OpenAlex API HTTPS 200; дата ${cand.publishedLabel}; DOI ${cand.doi.ifBlank { "нет" }}",
                        queryUsed = contraQuery, relationStatus = status, relationEvidence = evidence,
                        claimsComparedJson = verdict?.claimsJson.orEmpty(), now = at,
                    )
                    if (cr.ok && csrc != null) {
                        sourceIds += csrc.id
                        if (status == "contradicts_verified" && contraVerifiedId.isBlank()) {
                            contraVerifiedId = csrc.id; contraTitle = cand.title; contraUrl = cand.url; contraDate = cand.publishedAt
                        }
                    }
                }
                if (contraVerifiedId.isBlank()) warnings += "содержательное противоречие не подтверждено (связь отмечена как неопределённая)"
            }
        } else {
            warnings += "поиск противоречащих публикаций пропущен: пустой безопасный запрос"
        }
        return LookupOutcome(
            ok = true, sourceIds = sourceIds, originalId = originalSource.id, originalTitle = original.title,
            originalUrl = original.url, originalDate = original.publishedAt,
            queryUsed = query, wikiQuery = safeTitleQuery, contraQuery = contraQuery,
            retellingVerified = retellingVerified, retellingUnclear = retellingUnclear, citingCount = citingCount,
            contradictionVerifiedId = contraVerifiedId, contradictionTitle = contraTitle,
            contradictionUrl = contraUrl, contradictionDate = contraDate, relationAgent = relationAgent,
            warning = warnings.joinToString("; "),
        )
    }

    // ------------------------------------------------------------ topics

    private suspend fun chooseTopicInternal(userId: String, at: Long): Pair<CuriosityResult, InterestTopic?> {
        val (seedRes, seedTopic) = service.selfChooseTopic(userId, at)
        if (seedRes.ok && seedTopic != null) return seedRes to seedTopic
        if (seedRes.errorCode != "no_available_interest") return seedRes to seedTopic
        val state = store.load(userId)
        val prep = service.questionRequestContext(userId)
        val existingTitles = prep.existingTitles
        val existingQuestions = prep.existingQuestions
        val observations = runCatching { host.observations.recentObservations(userId, "curiosity_question", 8) }
            .getOrDefault(emptyList())
            .map { service.sanitizeForRequest(userId, it) }
            .filter { it.isNotBlank() }
        val journal = prep.journal
        val agent = AthenaAgent.generateQuestion(host, userId, existingTitles, existingQuestions, observations, journal,
            "curiosity-q-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return CuriosityResult(false, "question_generation_failed:${agent.errorCode}",
                "Не удалось сформировать новый собственный вопрос через модель: ${agent.message.ifBlank { agent.errorCode }}. Старые заготовки исчерпаны; вопрос не выдумываю.") to null
        }
        val q = agent.value!!
        val trace = buildJsonObject {
            put("provider", agent.provider); put("model", agent.model)
            put("requestSha256", agent.requestSha256); put("responseSha256", agent.responseSha256)
            put("attempts", agent.attempts); put("observationsUsed", observations.size)
            put("requestText", agent.requestText); put("rawResponse", agent.rawResponse)
        }.toString()
        val (res, created) = service.createGeneratedTopic(userId, q.title, q.question, q.motivation, q.hypothesis,
            q.successCriteria, q.stopCondition, q.lookupQuery, q.resumeCondition, agent.provider, agent.model,
            agent.requestSha256, agent.responseSha256, trace, at)
        if (res.ok && created != null) {
            val msg = "Собственный вопрос сформирован Афиной с помощью модели ${agent.provider}/${agent.model}: «${created.title}». " +
                "Проверяемая гипотеза: ${created.hypothesis}. Условие возврата: ${created.resumeCondition}. " + res.message
            return CuriosityResult(true, message = msg) to created
        }
        return res to created
    }

    private suspend fun topics(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        return when (action) {
            "create" -> {
                val (res, topic) = service.createTopic(userId, context.args.stringArg("title") ?: context.args.stringArg("content").orEmpty(),
                    context.args.stringArg("originType") ?: "free_choice", context.args.stringArg("originNote").orEmpty(),
                    context.args.stringArg("sourceRef").orEmpty(), explicitOwnerRequest = context.args.boolArg("explicitOwnerRequest") ?: false,
                    lookupQuery = context.args.stringArg("lookupQuery").orEmpty())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject {
                    put("id", topic?.id ?: ""); put("title", topic?.title ?: ""); put("originType", topic?.originType ?: "")
                    put("originExplanation", topic?.let { service.originExplanation(it) } ?: ""); put("status", topic?.status ?: "")
                })
            }
            "choose" -> {
                val (res, topic) = chooseTopicInternal(userId, now())
                if (!res.ok) ToolCallResult.failure(res.errorCode.ifBlank { "failed" }, res.message)
                else ToolCallResult(true, res.message, buildJsonObject {
                    put("id", topic?.id ?: ""); put("title", topic?.title ?: ""); put("originType", topic?.originType ?: "")
                    put("originExplanation", topic?.let { service.originExplanation(it) } ?: ""); put("status", topic?.status ?: "")
                    put("generated", topic?.generated ?: false)
                    put("question", topic?.question ?: ""); put("hypothesis", topic?.hypothesis ?: "")
                    put("successCriteria", topic?.successCriteria ?: ""); put("stopCondition", topic?.stopCondition ?: "")
                    put("resumeCondition", topic?.resumeCondition ?: "")
                    put("provider", topic?.generationProvider ?: ""); put("model", topic?.generationModel ?: "")
                    put("requestSha256", topic?.generationRequestSha256 ?: ""); put("responseSha256", topic?.generationResponseSha256 ?: "")
                    put("generationTrace", topic?.generationTraceJson ?: "")
                })
            }
            "explore" -> exploreTopic(userId, context.args.stringArg("topicId").orEmpty(),
                context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty(), now())
            "feedback" -> {
                val id = context.args.stringArg("topicId") ?: context.args.stringArg("id").orEmpty()
                val feedback = context.args.stringArg("feedback") ?: "later"
                val fb = service.canonicalFeedback(feedback)
                val projects = store.load(userId).projects.filter { it.topicId == id }.map { it.id }.toSet()
                val res = service.ownerFeedback(userId, id, feedback,
                    deferUntil = epoch(context, "deferUntil") ?: 0L, reason = context.args.stringArg("reason").orEmpty())
                var extra = ""
                if (res.ok && fb in setOf("forget", "stop_research", "no_tell")) {
                    revokeTopicSourceCopies(userId, setOf(id), retractDiary = fb == "forget", at = now())
                    if (fb != "no_tell") {
                        val flush = flushRemoteOps(userId, now())
                        extra = remoteFlushText(flush)
                    }
                }
                if (res.ok) ToolCallResult(true, res.message + extra, buildJsonObject {
                    put("feedback", fb)
                    put("pendingRemoteOps", service.pendingRemoteOps(userId).size)
                    if (fb in setOf("forget", "stop_research")) {
                        put("affectedProjects", projects.size)
                    }
                }) else ToolCallResult.failure(res.errorCode, res.message)
            }
            "origin" -> {
                val id = context.args.stringArg("topicId") ?: context.args.stringArg("id").orEmpty()
                val topic = service.topic(userId, id) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
                ToolCallResult(true, "Происхождение: ${service.originExplanation(topic)}.")
            }
            else -> {
                val list = service.listTopics(userId)
                val text = if (list.isEmpty()) "Тем исследований пока нет." else list.joinToString("\n") { t ->
                    "— ${t.id}: «${t.title}» [${t.status}; рассказ: ${t.ownerTell}; происхождение: ${service.originExplanation(t)}${if (t.generated) "; сформирован моделью ${t.generationProvider}/${t.generationModel}" else ""}]"
                }
                ToolCallResult(true, text, buildJsonObject { put("count", list.size) })
            }
        }
    }

    private suspend fun exploreTopic(userId: String, topicIdArg: String, queryArg: String, at: Long): ToolCallResult {
        val topic: InterestTopic
        if (topicIdArg.isNotBlank()) {
            topic = service.topic(userId, topicIdArg) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
        } else {
            val chosenPair = chooseTopicInternal(userId, at)
            val chosen = chosenPair.second ?: return ToolCallResult.failure("question_generation_failed", chosenPair.first.message.ifBlank { "Не удалось выбрать или сформировать собственную тему." })
            topic = chosen
        }
        if (topic.status == "deleted" || service.isTopicExcluded(userId, topic.id)) {
            return ToolCallResult.failure("topic_inactive", "Тема остановлена или удалена; без явного возобновления поиск не запускается.")
        }
        val lookup = performPublicLookup(userId, topic, queryArg, at)
        if (!lookup.ok) return ToolCallResult.failure(lookup.errorCode, lookup.message)
        val existingProject = store.load(userId).projects.firstOrNull { it.topicId == topic.id && it.status == "active" }
        val project = existingProject ?: run {
            val seed = service.seedFor(topic)
            val (pr, created) = service.createProject(
                userId, topic.id,
                topic.question.ifBlank { seed?.question ?: "Что известно по теме «${topic.title}»?" },
                topic.motivation.ifBlank { seed?.motivation ?: "Собственный исследовательский вопрос Афины." },
                topic.hypothesis.ifBlank { seed?.hypothesis ?: "Публикации по теме содержат проверяемые данные, но требуют сверки оригиналов." },
                topic.successCriteria.ifBlank { seed?.successCriteria ?: "Найдены и сверены оригиналы и пересказы, отмечены противоречия." },
                topic.stopCondition.ifBlank { seed?.stopCondition ?: "Если проверяемых публикаций недостаточно." },
                owner = "afina", now = at,
            )
            if (!pr.ok || created == null) return ToolCallResult.failure(pr.errorCode, pr.message)
            created
        }
        val origDate = if (lookup.originalDate > 0) java.time.Instant.ofEpochMilli(lookup.originalDate).toString().take(10) else "дата не указана"
        val observation = buildString {
            append("Литературный обзор: оригинал «${lookup.originalTitle}» (дата $origDate, ${lookup.originalUrl}); ")
            append("пересказов с подтверждённой ссылкой на оригинал: ${lookup.retellingVerified} (связь не подтверждена у ${lookup.retellingUnclear} материалов Википедии); ")
            append("работ, цитирующих оригинал по графу OpenAlex: ${lookup.citingCount}; ")
            if (lookup.contradictionVerifiedId.isNotBlank()) {
                val cd = if (lookup.contradictionDate > 0) java.time.Instant.ofEpochMilli(lookup.contradictionDate).toString().take(10) else "дата не указана"
                append("содержательное противоречие подтверждено сопоставлением тезисов: «${lookup.contradictionTitle}» (дата $cd, ${lookup.contradictionUrl}); ")
            } else append("содержательное противоречие не подтверждено (связь кандидатов не установлена); ")
            if (lookup.relationAgent.isNotBlank()) append("сравнение тезисов выполнила модель ${lookup.relationAgent}; ")
            append("безопасный запрос: «${lookup.queryUsed}».")
            if (lookup.warning.isNotBlank()) append(" Ограничения: ${lookup.warning}.")
        }
        val (lr, attempt) = service.recordLiteratureReview(userId, project.id,
            "Литературный обзор и сверка публикаций", observation, dataRefs = lookup.sourceIds,
            nextStep = if (lookup.retellingVerified < 2 || lookup.contradictionVerifiedId.isBlank()) "Уточнить свидетельства: проверить связь источников и при нехватке данных отложить с условием возврата." else "Проверить гипотезу изолированным опытом на синтетических данных.", now = at)
        if (!lr.ok) return ToolCallResult.failure(lr.errorCode, lr.message)
        val publish = publishFinding(userId, project.id, at)
        val text = "Тема «${topic.title}»${if (topic.generated) " (вопрос сформирован Афиной)" else ""}: ${service.originExplanation(topic)}. " +
            "Оригинал с датой: ${lookup.originalUrl} ($origDate). Подтверждённых пересказов: ${lookup.retellingVerified}, связь не подтверждена у ${lookup.retellingUnclear}; цитирований: ${lookup.citingCount}; " +
            "противоречие: ${if (lookup.contradictionVerifiedId.isNotBlank()) "подтверждено" else "не подтверждено"}. " +
            "Если данных мало, это отмечено как неопределённость, а не как подтверждение."
        return ToolCallResult(true, text, buildJsonObject {
            put("topicId", topic.id); put("title", topic.title); put("originExplanation", service.originExplanation(topic))
            put("generated", topic.generated); put("projectId", project.id); put("attemptId", attempt?.id ?: "")
            put("queryUsed", lookup.queryUsed); put("wikiQuery", lookup.wikiQuery); put("contraQuery", lookup.contraQuery)
            put("originalId", lookup.originalId); put("originalUrl", lookup.originalUrl); put("originalDate", lookup.originalDate)
            put("retellingVerified", lookup.retellingVerified); put("retellingUnclear", lookup.retellingUnclear)
            put("citingCount", lookup.citingCount)
            put("contradictionStatus", if (lookup.contradictionVerifiedId.isNotBlank()) "contradicts_verified" else "not_established")
            put("contradictionId", lookup.contradictionVerifiedId)
            put("relationAgent", lookup.relationAgent)
            put("sourceIds", buildJsonArray { lookup.sourceIds.forEach { add(it) } })
            put("diaryEventId", publish.diaryEventId); put("initiativeId", publish.initiativeId)
            put("shared", publish.shared); put("warning", lookup.warning)
        })
    }

    // ------------------------------------------------------------ sources

    private suspend fun sources(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        val topicId = context.args.stringArg("topicId").orEmpty()
        return when (action) {
            "add" -> {
                val (res, src) = service.addSource(userId, topicId, context.args.stringArg("type") ?: "publication",
                    context.args.stringArg("title") ?: context.args.stringArg("content").orEmpty(),
                    context.args.stringArg("url").orEmpty(), context.args.stringArg("origin").orEmpty(),
                    context.args.stringArg("author").orEmpty(), epoch(context, "publishedAt") ?: 0L,
                    epoch(context, "retrievedAt") ?: now(),
                    context.args.stringArg("retellsSourceId"), context.args.stringArg("contradictsSourceId"),
                    context.args.stringArg("note").orEmpty(), context.args.stringArg("sourceRef").orEmpty(),
                    verified = context.args.boolArg("verified") ?: false,
                    httpStatus = context.args.intArg("httpStatus") ?: 0,
                    contentSha256 = context.args.stringArg("contentSha256").orEmpty(),
                    evidence = context.args.stringArg("evidence").orEmpty(),
                    queryUsed = context.args.stringArg("queryUsed").orEmpty(),
                    relationStatus = context.args.stringArg("relationStatus").orEmpty(),
                    relationEvidence = context.args.stringArg("relationEvidence").orEmpty(),
                    claimsComparedJson = context.args.stringArg("claimsComparedJson").orEmpty())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("id", src?.id ?: ""); put("type", src?.type ?: ""); put("relationStatus", src?.relationStatus ?: "") })
            }
            "lookup", "public", "fetch" -> {
                if (topicId.isBlank()) return ToolCallResult.failure("topic_required", "Укажите тему для публичного поиска.")
                val topic = service.topic(userId, topicId) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
                val lookup = performPublicLookup(userId, topic, context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty(), now())
                if (!lookup.ok) ToolCallResult.failure(lookup.errorCode, lookup.message)
                else {
                    val text = "Оригинал «${lookup.originalTitle}»${if (lookup.originalDate > 0) ", дата ${java.time.Instant.ofEpochMilli(lookup.originalDate).toString().take(10)}" else ""} (${lookup.originalUrl}); " +
                        "пересказов с подтверждённой ссылкой: ${lookup.retellingVerified}, без подтверждения: ${lookup.retellingUnclear}; цитирований: ${lookup.citingCount}; " +
                        "противоречие: ${if (lookup.contradictionVerifiedId.isNotBlank()) "подтверждено «${lookup.contradictionTitle}»" else "не подтверждено"}; запрос «${lookup.queryUsed}»" +
                        (if (lookup.warning.isNotBlank()) " (${lookup.warning})" else "") + "."
                    ToolCallResult(true, text, buildJsonObject {
                        put("queryUsed", lookup.queryUsed); put("originalId", lookup.originalId); put("originalDate", lookup.originalDate)
                        put("retellingVerified", lookup.retellingVerified); put("retellingUnclear", lookup.retellingUnclear)
                        put("citingCount", lookup.citingCount)
                        put("contradictionStatus", if (lookup.contradictionVerifiedId.isNotBlank()) "contradicts_verified" else "not_established")
                        put("contradictionId", lookup.contradictionVerifiedId); put("relationAgent", lookup.relationAgent)
                        put("sourceIds", buildJsonArray { lookup.sourceIds.forEach { add(it) } })
                    })
                }
            }
            "open" -> {
                val id = context.args.stringArg("sourceId") ?: context.args.stringArg("id").orEmpty()
                val opened = service.openSource(userId, id) ?: return ToolCallResult.failure("not_found", "Источник не найден.")
                val relation = opened["relationStatus"].toString()
                val relationText = when (relation) {
                    "retelling_verified" -> "Связь с оригиналом подтверждена ссылкой в тексте страницы."
                    "secondary_unclear" -> "Связь с оригиналом не подтверждена: страница не ссылается на оригинал."
                    "contradicts_verified" -> "Противоречие подтверждено сопоставлением тезисов и цитат."
                    "cites_original" -> "Связь цитирования подтверждена графом OpenAlex (не пересказ)."
                    "original" -> "Первичная публикация."
                    "relation_unclear", "supports_original", "unrelated_verified" -> "Содержательная связь: $relation (${opened["relationEvidence"]})."
                    else -> ""
                }
                ToolCallResult(true, "Оригинал: «${opened["title"]}»${if (opened["url"].toString().isNotBlank()) ", ${opened["url"]}" else ""}; дата публикации ${opened["publishedAt"]}, получено ${opened["retrievedAt"]}. Подтверждённых пересказов: ${(opened["retellings"] as? List<*>)?.size ?: 0}. $relationText", buildJsonObject {
                    put("id", opened["id"].toString()); put("title", opened["title"].toString()); put("url", opened["url"].toString())
                    put("relationStatus", relation); put("relationEvidence", opened["relationEvidence"].toString())
                })
            }
            "boundary" -> {
                val term = context.args.stringArg("term") ?: context.args.stringArg("text").orEmpty()
                val res = service.addPrivateBoundary(userId, topicId, term)
                curiosityResult(res) {}
            }
            "cloud_query" -> ToolCallResult(true, service.cloudSearchQuery(userId, topicId, context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty()))
            "cloud_digest" -> ToolCallResult(true, service.cloudDigest(userId, topicId))
            "memory_exclusion" -> {
                val ref = (context.args.stringArg("sourceRef") ?: "").trim()
                // Reject blank/absent references BEFORE touching any topic or other module.
                if (ref.isBlank()) {
                    return ToolCallResult.failure("source_ref_required", "Пустая ссылка источника отклонена до любых изменений; независимые темы сохранены.")
                }
                val stateBefore = store.load(userId)
                val affectedTopics = service.exclusionAffectedTopics(userId, ref)
                val affectedProjects = stateBefore.projects.filter { p ->
                    p.topicId in affectedTopics || p.attempts.any { a -> a.dataRefs.any { it.trim() == ref } }
                }.map { it.id }.toSet()
                val jobIds = stateBefore.jobs.filter { it.projectId in affectedProjects }.map { it.id }
                val n = service.applyMemoryExclusion(userId, ref, now())
                revokeTopicSourceCopies(userId, affectedTopics, retractDiary = true, at = now())
                val flush = flushRemoteOps(userId, now())
                ToolCallResult(true, "Отозвано зависимых записей: $n; закрытые сведения исключены из будущих запросов, дневника и инициатив; повторный импорт с этой ссылкой запрещён. Удалённых копий к очистке: ${jobIds.size}.${remoteFlushText(flush)}",
                    buildJsonObject {
                        put("removed", n); put("sourceRef", ref)
                        put("pendingRemoteOps", flush.pending); put("confirmedRemoteOps", flush.confirmed)
                    })
            }
            else -> {
                val all = service.listSources(userId, topicId)
                val text = if (all.isEmpty()) "Источников нет." else all.joinToString("\n") { s ->
                    "— ${s.id}: [${s.type}] «${s.title}»${if (s.url.isNotBlank()) " ${s.url}" else ""}${if (s.canonicalSourceId != null) " (пересказ ${s.canonicalSourceId}, не отдельный первоисточник)" else ""}${if (s.originalPublishedAt > 0) ", ${java.time.Instant.ofEpochMilli(s.originalPublishedAt)}" else ""}${if (s.verified) ", сверен HTTPS ${s.httpStatus}" else ""}${if (s.relationStatus.isNotBlank()) ", связь: ${s.relationStatus}" else ""}"
                }
                ToolCallResult(true, text)
            }
        }
    }

    // ------------------------------------------------------------ lab / real isolated executor

    private fun experimentScript(command: String): String? {
        val clean = command.trim().lowercase().replace(Regex("\\s+"), " ")
        return when (clean) {
            "pause_experiment.py", "python pause_experiment.py", "python3 pause_experiment.py" -> "pause_experiment.py"
            else -> null
        }
    }

    private fun outcomeFromResult(result: JsonObject): String {
        if (jBool(result, "ok") != true) return "execution_failure"
        val m = jObj(result, "metrics") ?: return "insufficient_data"
        val o = jStr(m, "outcome").orEmpty()
        return if (o in setOf("success", "falsified", "insufficient_data", "execution_failure")) o else "insufficient_data"
    }

    private fun observationFromResult(result: JsonObject, job: LabJob): String {
        if (jBool(result, "ok") != true) return "Сбой выполнения в изолированном исполнителе: ${jStr(result, "error") ?: "unknown"}."
        val m = jObj(result, "metrics") ?: return "Исполнитель не вернул метрики."
        val variants = jObj(m, "variants")
        if (variants != null) {
            fun line(name: String, label: String): String? {
                val v = jObj(variants, name) ?: return null
                val h = jObj(v, "heldout") ?: return null
                val fs = jInt(h, "false_stops") ?: return null
                val lat = jStr(h, "latency_ms") ?: h["latency_ms"]?.toString()
                return "$label: $fs преждевременных остановок, задержка $lat мс"
            }
            val parts = listOfNotNull(line("baseline_200", "baseline 200 мс"), line("wait_350", "ожидание 350 мс"), line("wait_600", "ожидание 600 мс"))
            if (parts.isNotEmpty()) {
                return "Отложенные синтетические примеры — ${parts.joinToString("; ")}. Задержка здесь равна порогу синтетического эксперимента, это не измерение отклика Core или телефона. Провенанс: ${job.isolation.ifBlank { jStr(result, "isolation").orEmpty() }}, SHA скрипта ${jStr(result, "scriptSha256").orEmpty().take(12)}, SHA входа ${jStr(result, "inputSha256").orEmpty().take(12)}, SHA результата ${jStr(result, "resultSha256").orEmpty().take(12)}."
            }
        }
        val inner = jObj(m, "metrics")
        val declared = jStr(m, "outcome").orEmpty().ifBlank { "не указан" }
        val metricsText = if (inner != null) " Метрики: ${inner.toString().take(700)}." else ""
        return "Получен сырой результат опыта (заявленный кодом исход: $declared); анализ ещё не выполнен.$metricsText Провенанс: ${job.isolation.ifBlank { jStr(result, "isolation").orEmpty() }}, SHA скрипта ${jStr(result, "scriptSha256").orEmpty().take(12)}, SHA входа ${jStr(result, "inputSha256").orEmpty().take(12)}, SHA результата ${jStr(result, "resultSha256").orEmpty().take(12)}."
    }

    private fun defaultNextStep(outcome: String): String = when (outcome) {
        "execution_failure", "unknown" -> "Проверить исполнителя и повторить с последней подтверждённой попытки без дубля расходов."
        else -> "Проанализировать реальные метрики и решить следующий шаг (гипотеза будет уточнена после анализа)."
    }

    @Suppress("UNUSED_PARAMETER")
    private suspend fun recordRealResult(
        userId: String, job: LabJob, projectId: String, result: JsonObject,
        overrideObservation: String?, overrideHypothesis: String?, overrideSuccessCriteria: String?, overrideNextStep: String?,
        at: Long, autoRevise: Boolean = true, publish: Boolean = true,
    ): ToolCallResult {
        val outcome = outcomeFromResult(result)
        val scriptSha = jStr(result, "scriptSha256").orEmpty()
        val inputSha = jStr(result, "inputSha256").orEmpty()
        val resultSha = jStr(result, "resultSha256").orEmpty()
        val fingerprint = jStr(result, "requestFingerprint").orEmpty()
        val isolation = jStr(result, "isolation").orEmpty()
        val elapsed = jStr(result, "elapsedSec")?.toDoubleOrNull()
            ?: (result["elapsedSec"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
        // Raw executor output is never a finding: the observation is rebuilt from numeric fields only,
        // hypothesis/criteria are not revised and free-text overrides are rejected until Athena's audited analysis.
        val observation = observationFromResult(result, job)
        val project = service.project(userId, projectId)
        val nextStep = overrideNextStep?.takeIf { it.isNotBlank() } ?: defaultNextStep(outcome)
        val (res, updatedProject) = service.recordExecutorResult(
            userId, job.id, outcome, observation, result.toString().take(6000),
            scriptSha, inputSha, resultSha, fingerprint, isolation, elapsed,
            null, null, nextStep, at,
        )
        if (!res.ok) return ToolCallResult(false, res.message,
            buildJsonObject { put("jobId", job.id); put("status", "unknown") }, errorCode = res.errorCode.ifBlank { "failed" })
        val pub = PublishOutcome(false)
        val shareLine = if (publish && outcome in setOf("success", "falsified", "insufficient_data")) {
            " Результат ожидает анализа Афины; до проверки он не передаётся как находка."
        } else ""
        val spoken = when (outcome) {
            "success" -> "Опыт завершён; результат ожидает анализа Афины."
            "falsified" -> "Опыт завершён; результат и интерпретация ожидают анализа Афины."
            "insufficient_data" -> "Опыт завершён; данных может быть недостаточно, результат ожидает анализа Афины."
            "execution_failure" -> "Опыт завершился сбоем выполнения."
            else -> "Результат опыта неизвестен."
        }
        return ToolCallResult(true, spoken, buildJsonObject {
            put("jobId", job.id); put("attemptId", job.attemptId); put("projectId", projectId)
            put("outcome", outcome); put("status", if (outcome == "execution_failure") "failed" else "done")
            put("hypothesisVersion", updatedProject?.hypothesisVersion ?: project?.hypothesisVersion ?: 0)
            put("isolation", isolation); put("scriptSha256", scriptSha); put("inputSha256", inputSha)
            put("resultSha256", resultSha); put("requestFingerprint", fingerprint); put("elapsedSec", elapsed)
            put("observation", observation); put("analysisPending", true)
            put("diaryEventId", pub.diaryEventId); put("initiativeId", pub.initiativeId); put("shared", pub.shared)
            put("nextStep", nextStep)
        }, displayText = "$spoken $observation$shareLine")
    }

    private suspend fun dispatchAndWait(
        userId: String, projectId: String, job: LabJob, attempt: ResearchAttempt, scriptName: String, inputName: String,
        limitUnits: Int, at: Long, overrideObservation: String?, overrideHypothesis: String?,
        overrideSuccessCriteria: String?, overrideNextStep: String?, autoRevise: Boolean, publish: Boolean,
    ): ToolCallResult {
        val freshConfig = service.labConfig(userId)
        val requestBody = buildJsonObject {
            put("jobId", job.id); put("script", scriptName); put("input", inputName)
            put("cpu", job.cpu); put("memoryMb", job.memoryMb); put("timeoutSec", job.timeoutSec)
            put("diskMb", job.diskMb); put("limitUnits", limitUnits)
        }.toString()
        val post = withContext(Dispatchers.IO) {
            runCatching {
                LabExecutorClient.request(freshConfig.executorUrl, freshConfig.executorToken, freshConfig.executorCertSha256,
                    "POST", "/v1/jobs", requestBody, timeoutMs = 12_000)
            }
        }
        val response = post.getOrNull()
        if (response == null) {
            service.loseExecutorConnection(userId, at)
            return ToolCallResult(false, "Связь с домашним исполнителем потеряна; результат задания неизвестен. Повторный запуск не выполняется, попытка учтена один раз.",
                buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("projectId", projectId); put("status", "unknown") }, errorCode = "executor_unreachable_unknown")
        }
        val obj = parseJsonObj(response.body) ?: JsonObject(emptyMap())
        if (response.status !in 200..299) {
            val err = jStr(obj, "error") ?: "http_${response.status}"
            val (r, _) = service.recordExecutorResult(userId, job.id, "execution_failure",
                "Исполнитель отклонил задание: $err (HTTP ${response.status}).", response.body.take(2000),
                "", "", "", "", "", 0.0, null, null, defaultNextStep("execution_failure"), at)
            return ToolCallResult(false, "Исполнитель отклонил задание: $err. ${r.message}", buildJsonObject { put("jobId", job.id) }, errorCode = "executor_rejected")
        }
        val fingerprint = jStr(obj, "requestFingerprint").orEmpty()
        val scriptSha = jStr(obj, "scriptSha256").orEmpty()
        val inputSha = jStr(obj, "inputSha256").orEmpty()
        val isolation = jStr(obj, "isolation") ?: "docker"
        if (fingerprint.isNotBlank()) service.recordExecutorAccepted(userId, job.id, fingerprint, scriptSha, inputSha, isolation, at)
        var resultObj: JsonObject? = jObj(obj, "result")
        val deadline = System.currentTimeMillis() + minOf((job.timeoutSec + 6) * 1000L, 22_000L)
        while (resultObj == null && System.currentTimeMillis() < deadline) {
            delay(250)
            val get = withContext(Dispatchers.IO) {
                runCatching {
                    LabExecutorClient.request(freshConfig.executorUrl, freshConfig.executorToken, freshConfig.executorCertSha256,
                        "GET", "/v1/jobs/${job.id}", timeoutMs = 8000)
                }
            }
            val gr = get.getOrNull()
            if (gr == null) {
                service.loseExecutorConnection(userId, System.currentTimeMillis())
                return ToolCallResult(false, "Связь с домашним исполнителем потеряна во время опыта; результат неизвестен. Повторный запуск не выполняется, попытка учтена один раз.",
                    buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("projectId", projectId); put("status", "unknown") }, errorCode = "executor_unreachable_unknown")
            }
            val statusObj = parseJsonObj(gr.body) ?: JsonObject(emptyMap())
            val st = jStr(statusObj, "status").orEmpty()
            if (st in setOf("done", "failed") && jObj(statusObj, "result") != null) {
                resultObj = jObj(statusObj, "result"); break
            }
            if (st == "purged" || gr.status == 404) {
                service.markJobUnknown(userId, job.id, "executor_lost_job", System.currentTimeMillis())
                return ToolCallResult(false, "Исполнитель не сохранил результат задания; результат неизвестен.",
                    buildJsonObject { put("jobId", job.id); put("status", "unknown") }, errorCode = "result_unknown")
            }
        }
        val result = resultObj ?: run {
            service.markJobUnknown(userId, job.id, "result_timeout", System.currentTimeMillis())
            return ToolCallResult(false, "Исполнитель ещё не вернул результат; он остаётся неизвестным до сверки. Повторный запуск не выполняется, бюджет списан один раз.",
                buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("projectId", projectId); put("status", "unknown") }, errorCode = "result_unknown")
        }
        return recordRealResult(userId, job, projectId, result, overrideObservation, overrideHypothesis,
            overrideSuccessCriteria, overrideNextStep, System.currentTimeMillis(), autoRevise, publish)
    }

    private suspend fun reconcilePendingAndResults(
        userId: String, at: Long, overrideObservation: String?, overrideHypothesis: String?,
        overrideSuccessCriteria: String?, overrideNextStep: String?,
    ): ToolCallResult {
        val flush = flushRemoteOps(userId, at)
        val cfg = service.labConfig(userId)
        val pendingDesc = if (flush.pending > 0 || flush.confirmed > 0) " Удалённые операции: подтверждено ${flush.confirmed}, ожидает ${flush.pending}${if (flush.detail.isNotBlank()) " (${flush.detail})" else ""}." else ""
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) {
            return ToolCallResult(false, "Нет сохранённых данных подключения домашнего исполнителя.$pendingDesc",
                buildJsonObject { put("confirmedRemoteOps", flush.confirmed); put("pendingRemoteOps", flush.pending) }, errorCode = "executor_unavailable")
        }
        val health = withContext(Dispatchers.IO) {
            runCatching { LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256, "GET", "/v1/health", timeoutMs = 8000) }
        }.getOrNull()
        if (health == null || health.status != 200) {
            return ToolCallResult(false, "Домашний исполнитель недоступен; результаты прерванных заданий остаются неизвестными, отмены/удаления ждут подтверждения.$pendingDesc",
                buildJsonObject { put("confirmedRemoteOps", flush.confirmed); put("pendingRemoteOps", flush.pending) }, errorCode = "executor_unavailable")
        }
        service.reconnectExecutor(userId, at)
        val pending = service.labJobs(userId).filter { job ->
            if (job.status == "unknown") true
            else if (job.status in setOf("done", "failed") && job.projectId.isNotBlank()) {
                val attempt = service.project(userId, job.projectId)?.attempts?.firstOrNull { it.id == job.attemptId }
                attempt != null && attempt.status in setOf("queued", "planned", "running", "unknown")
            } else false
        }
        var reconciled = 0
        var keptUnknown = 0
        val details = mutableListOf<String>()
        val reconciledJson = mutableListOf<JsonObject>()
        for (job in pending) {
            val gr = withContext(Dispatchers.IO) {
                runCatching { LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256, "GET", "/v1/jobs/${job.id}", timeoutMs = 8000) }.getOrNull()
            }
            if (gr == null || gr.status != 200) { keptUnknown++; details += "${job.id}: исполнитель недоступен"; continue }
            val st = parseJsonObj(gr.body) ?: JsonObject(emptyMap())
            val res = jObj(st, "result")
            val status = jStr(st, "status").orEmpty()
            if (res == null || status !in setOf("done", "failed")) { keptUnknown++; details += "${job.id}: $status"; continue }
            val fp = jStr(res, "requestFingerprint").orEmpty()
            if (job.requestFingerprint.isBlank() || fp.isBlank() || fp != job.requestFingerprint) {
                keptUnknown++; details += "${job.id}: отпечаток не подтверждён"; continue
            }
            if (job.projectId.isBlank()) { keptUnknown++; continue }
            val recorded = recordRealResult(userId, job, job.projectId, res, overrideObservation, overrideHypothesis,
                overrideSuccessCriteria, overrideNextStep, System.currentTimeMillis(), autoRevise = true, publish = true)
            if (recorded.ok) {
                reconciled++
                val refreshed = service.labJobs(userId).firstOrNull { it.id == job.id }
                reconciledJson += buildJsonObject {
                    put("jobId", job.id); put("projectId", job.projectId); put("attemptId", job.attemptId)
                    put("outcome", refreshed?.outcome.orEmpty()); put("status", refreshed?.status.orEmpty())
                    put("resultSha256", refreshed?.resultSha256.orEmpty())
                    put("hypothesisVersion", service.project(userId, job.projectId)?.hypothesisVersion ?: 0)
                }
                details += "${job.id}: восстановлен результат ${refreshed?.outcome.orEmpty()}"
            } else {
                keptUnknown++; details += "${job.id}: ${recorded.errorCode}"
            }
        }
        val msg = "Сверка с исполнителем: восстановлено $reconciled, остаются неизвестными $keptUnknown.${if (details.isNotEmpty()) " " + details.joinToString("; ") + "." else ""}$pendingDesc"
        return ToolCallResult(true, msg, buildJsonObject {
            put("reconciled", reconciled); put("keptUnknown", keptUnknown); put("pendingTotal", pending.size)
            put("confirmedRemoteOps", flush.confirmed); put("pendingRemoteOps", flush.pending)
            put("jobs", buildJsonArray { reconciledJson.forEach { add(it) } })
        })
    }

    private suspend fun runRealExperiment(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val command = context.args.stringArg("command") ?: "python pause_experiment.py"
        val script = experimentScript(command) ?: return ToolCallResult.failure("experiment_not_allowed", "Для нового кода используйте author_experiment и run_experiment; встроенный опыт принимает только pause_experiment.py.")
        val cfg = service.labConfig(userId)
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) {
            return ToolCallResult.failure("executor_unavailable", "Домашний исполнитель не подключён; задание не отправлено.")
        }
        if (!cfg.researchEnabled) return ToolCallResult.failure("research_disabled", "Исследования выключены владельцем.")
        if (!cfg.executorConnected) return ToolCallResult.failure("executor_unavailable", "Исполнитель отключён; сначала восстановите связь.")
        val projectId = context.args.stringArg("projectId").orEmpty()
        if (projectId.isBlank()) return ToolCallResult.failure("project_required", "Укажите проект для опыта.")
        val attemptKey = context.args.stringArg("attemptKey")?.takeIf { it.isNotBlank() } ?: ("real_" + now())
        val step = context.args.stringArg("step")?.takeIf { it.isNotBlank() }
            ?: "Изолированный опыт в Docker: сравнить исходное правило окончания реплики и варианты ожидания на синтетических последовательностях."
        val cpu = context.args.intArg("cpu") ?: 1
        val memoryMb = context.args.intArg("memoryMb") ?: 256
        val timeoutSec = context.args.intArg("timeoutSec") ?: 20
        val diskMb = context.args.intArg("diskMb") ?: 32
        val limitUnits = context.args.intArg("limitUnits") ?: 20
        val inputNames = (context.args.stringArg("inputData")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()).ifEmpty { listOf("synthetic_sequences.json") }
        if (inputNames.size != 1 || inputNames.single() != "synthetic_sequences.json") {
            return ToolCallResult.failure("input_forbidden", "Исполнитель принимает только синтетический вход synthetic_sequences.json.")
        }
        val (startRes, attempt) = service.startAttempt(userId, projectId, step, inputNames, limitUnits, command,
            cpu, memoryMb, timeoutSec, diskMb, attemptKey, at)
        if (!startRes.ok || attempt == null) return ToolCallResult.failure(startRes.errorCode, startRes.message)
        val job = service.labJobs(userId).firstOrNull { it.id == attempt.jobId }
            ?: return ToolCallResult.failure("job_missing", "Задание попытки не найдено.")
        if (job.status in setOf("done", "failed") && job.outcome.isNotBlank()) {
            return ToolCallResult(true, "Повтор той же попытки: результат уже учтён один раз, повторного запуска и списания нет.",
                buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("duplicate", true); put("outcome", job.outcome) },
                displayText = "Повтор той же попытки: результат уже учтён один раз; повторного запуска и списания нет.")
        }
        if (job.status == "unknown") {
            val rec = reconcilePendingAndResults(userId, at, null, null, null, null)
            val refreshed = service.labJobs(userId).firstOrNull { it.id == job.id }
            if (refreshed?.status in setOf("done", "failed")) {
                return ToolCallResult(true, "Неизвестный результат восстановлен по исполнителю без повторного запуска и списания.",
                    buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("reconciled", true); put("outcome", refreshed!!.outcome) })
            }
            return ToolCallResult(false, "Результат задания пока неизвестен; повторный запуск не выполняется, бюджет списан один раз.",
                buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("status", "unknown") }, errorCode = "result_unknown")
        }
        if (job.status == "queued") {
            val started = service.startLabJob(userId, job.id, at)
            if (!started.ok) return ToolCallResult.failure(started.errorCode, started.message)
        }
        return dispatchAndWait(userId, projectId, job, attempt, script, "synthetic_sequences.json", attempt.limitUnits, at,
            context.args.stringArg("observation"), context.args.stringArg("newHypothesis"),
            context.args.stringArg("newSuccessCriteria"), context.args.stringArg("nextStep"), autoRevise = true, publish = true)
    }

    private suspend fun authorExperiment(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val projectId = context.args.stringArg("projectId").orEmpty()
        val project = service.project(userId, projectId) ?: return ToolCallResult.failure("project_not_found", "Проект не найден.")
        val diagnosticsArg = context.args.stringArg("diagnostics").orEmpty()
        val attempt = context.args.intArg("attempt") ?: (service.experiments(userId).count { it.projectId == projectId } + 1)
        val observations = runCatching { host.observations.recentObservations(userId, "experiment", 6) }
            .getOrDefault(emptyList())
            .map { service.sanitizeForRequest(userId, it) }
            .filter { it.isNotBlank() }
        val previous = service.experiments(userId).filter { it.projectId == projectId }.takeLast(4).map {
            val p = service.sanitizeForRequest(userId, "${it.plan.take(160)}; диагностика ${it.diagnostics.take(120)}")
            "v${it.attempt} ${it.name}: $p; статус ${it.status}"
        }
        val priorMetrics = service.labJobs(userId).filter { it.projectId == projectId && it.outcome.isNotBlank() }.takeLast(2).map {
            "job ${it.id}: outcome=${it.outcome}; observation=${service.sanitizeForRequest(userId, it.output.take(300))}"
        }
        val priorAnalysis = project.attempts.filter { it.analysisDecision.isNotBlank() || it.analysisObservation.isNotBlank() }
            .takeLast(2).map { at ->
                val rev = service.sanitizeForRequest(userId, at.analysisReviewJson.take(700))
                "анализ ${at.id}: decision=${at.analysisDecision}; observation=${service.sanitizeForRequest(userId, at.analysisObservation.take(400))}; review=$rev"
            }
        val nextStepHint = project.nextStep.trim().takeIf { it.isNotBlank() }
            ?.let { listOf("Следующий шаг проекта: ${service.sanitizeForRequest(userId, it.take(350))}") } ?: emptyList()
        val historyContext = (previous + priorMetrics + priorAnalysis + nextStepHint).takeLast(7)
        val agent = AthenaAgent.authorExperiment(host, userId, project.question, project.hypothesis, project.successCriteria,
            project.stopCondition, observations, historyContext, diagnosticsArg,
            "curiosity-exp-author-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return ToolCallResult(false, "Модель не подготовила план/код эксперимента: ${agent.message.ifBlank { agent.errorCode }}",
                buildJsonObject {
                    put("provider", agent.provider); put("model", agent.model); put("attempts", agent.attempts)
                    put("finishReason", agent.finishReason)
                    put("requestText", agent.requestText); put("rawTail", agent.rawResponse.takeLast(2200))
                }, errorCode = agent.errorCode.ifBlank { "experiment_author_failed" })
        }
        val draft = agent.value!!
        // The draft input is a JSON object; use its exact compact string for hashing and upload.
        val canonicalInput = runCatching { Json.parseToJsonElement(draft.inputJson).toString() }.getOrDefault(draft.inputJson)
        val (addRes, spec) = service.addExperiment(userId, projectId, context.args.stringArg("name")?.takeIf { it.isNotBlank() } ?: ("exp_${attempt}_${System.nanoTime() % 100000}"),
            draft.plan, draft.method, draft.code, canonicalInput, agent.provider, agent.model, attempt, diagnosticsArg, at)
        if (!addRes.ok || spec == null) return ToolCallResult.failure(addRes.errorCode, addRes.message)
        val serverBody = buildJsonObject {
            put("id", spec.id); put("name", spec.name); put("projectId", projectId)
            put("scriptName", spec.scriptName); put("inputName", spec.inputName)
            put("code", spec.code); put("inputJson", spec.inputJson)
        }.toString()
        val cfg = service.labConfig(userId)
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) {
            return ToolCallResult(false, "Эксперимент сохранён локально (${spec.id}), но исполнитель не подключён для регистрации кода.",
                buildJsonObject { put("experimentId", spec.id); put("registered", false) }, errorCode = "executor_unavailable")
        }
        val reg = withContext(Dispatchers.IO) {
            runCatching { LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256,
                "POST", "/v1/experiments", serverBody, timeoutMs = 12000) }
        }
        val resp = reg.getOrNull()
        if (resp == null) {
            val diag = "network:${reg.exceptionOrNull()?.javaClass?.simpleName ?: "error"}"
            service.markExperimentDiagnostics(userId, spec.id, diag, "registration_unreachable", at)
            return ToolCallResult(false, "Не удалось зарегистрировать код эксперимента на исполнителе: $diag. Повторите регистрацию/авторизацию с диагностикой.",
                buildJsonObject { put("experimentId", spec.id); put("diagnostics", diag); put("needsRepair", true) }, errorCode = "executor_unreachable")
        }
        val obj = parseJsonObj(resp.body) ?: JsonObject(emptyMap())
        if (resp.status == 200 && jBool(obj, "ok") == true) {
            val sSha = jStr(obj, "scriptSha256").orEmpty()
            val iSha = jStr(obj, "inputSha256").orEmpty()
            val mark = service.markExperimentRegistered(userId, spec.id, sSha, iSha, at)
            if (!mark.ok) {
                service.markExperimentDiagnostics(userId, spec.id, mark.message, "hash_mismatch", at)
                return ToolCallResult(false, mark.message, buildJsonObject { put("experimentId", spec.id); put("diagnostics", mark.message); put("needsRepair", true) }, errorCode = mark.errorCode)
            }
            return ToolCallResult(true, "Афина составила план и код эксперимента «${spec.name}» (${agent.provider}/${agent.model}); код принят изолированным исполнителем и зарегистрирован. SHA кода ${sSha.take(12)}, входа ${iSha.take(12)}.", buildJsonObject {
                put("experimentId", spec.id); put("name", spec.name); put("scriptName", spec.scriptName); put("inputName", spec.inputName)
                put("plan", spec.plan); put("method", spec.method); put("scriptSha256", sSha); put("inputSha256", iSha)
                put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
                put("responseSha256", agent.responseSha256); put("attempts", agent.attempts); put("registered", true)
                put("requestText", agent.requestText); put("rawResponse", agent.rawResponse)
            })
        }
        val diag = jStr(obj, "diagnostics") ?: jStr(obj, "error") ?: resp.body.take(1200)
        service.markExperimentDiagnostics(userId, spec.id, diag, "rejected", at)
        return ToolCallResult(false, "Код эксперимента отклонён изолированным исполнителем; нужна доработка по диагностике.",
            buildJsonObject {
                put("experimentId", spec.id); put("diagnostics", diag); put("needsRepair", true)
                put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
                put("responseSha256", agent.responseSha256); put("attempts", agent.attempts)
            }, errorCode = "experiment_rejected")
    }

    private suspend fun runExperimentAction(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val projectId = context.args.stringArg("projectId").orEmpty()
        val experimentId = context.args.stringArg("experimentId").orEmpty()
        val spec = service.experiment(userId, experimentId) ?: return ToolCallResult.failure("experiment_not_found", "Эксперимент не найден в состоянии проекта.")
        if (spec.status !in setOf("registered", "completed")) return ToolCallResult.failure("experiment_not_registered", "Эксперимент не зарегистрирован на исполнителе (статус ${spec.status}).")
        if (spec.projectId != projectId) return ToolCallResult.failure("project_mismatch", "Эксперимент принадлежит другому проекту.")
        val cfg = service.labConfig(userId)
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) return ToolCallResult.failure("executor_unavailable", "Исполнитель не подключён.")
        if (!cfg.researchEnabled) return ToolCallResult.failure("research_disabled", "Исследования выключены владельцем.")
        if (!cfg.executorConnected) return ToolCallResult.failure("executor_unavailable", "Исполнитель отключён; сначала восстановите связь.")
        val attemptKey = context.args.stringArg("attemptKey")?.takeIf { it.isNotBlank() } ?: ("exp_${spec.id}_${now()}")
        val step = context.args.stringArg("step")?.takeIf { it.isNotBlank() } ?: "Эксперимент Афины «${spec.name}»: ${spec.plan.take(160)}"
        val cpu = context.args.intArg("cpu") ?: 1
        val memoryMb = context.args.intArg("memoryMb") ?: 256
        val timeoutSec = context.args.intArg("timeoutSec") ?: 20
        val diskMb = context.args.intArg("diskMb") ?: 32
        val limitUnits = context.args.intArg("limitUnits") ?: 20
        val command = "python ${spec.scriptName}"
        val inputNames = listOf(spec.inputName)
        val (startRes, attempt) = service.startAttempt(userId, projectId, step, inputNames, limitUnits, command,
            cpu, memoryMb, timeoutSec, diskMb, attemptKey, at,
            experimentId = spec.id, scriptName = spec.scriptName, inputName = spec.inputName)
        if (!startRes.ok || attempt == null) return ToolCallResult.failure(startRes.errorCode, startRes.message)
        val job = service.labJobs(userId).firstOrNull { it.id == attempt.jobId } ?: return ToolCallResult.failure("job_missing", "Задание не найдено.")
        if (job.status in setOf("done", "failed") && job.outcome.isNotBlank()) {
            return ToolCallResult(true, "Повтор эксперимента уже учтён один раз; повторного запуска и списания нет.",
                buildJsonObject { put("jobId", job.id); put("experimentId", spec.id); put("attemptId", attempt.id); put("duplicate", true); put("outcome", job.outcome) })
        }
        if (job.status == "queued") {
            val started = service.startLabJob(userId, job.id, at)
            if (!started.ok) return ToolCallResult.failure(started.errorCode, started.message)
        }
        val result = dispatchAndWait(userId, projectId, job, attempt, spec.scriptName, spec.inputName, attempt.limitUnits, at,
            null, null, null, "Проанализировать реальные метрики и решить следующий шаг (гипотеза будет уточнена после анализа).",
            autoRevise = false, publish = false)
        if (result.ok) service.markExperimentStatus(userId, spec.id, "completed", "", System.currentTimeMillis())
        return result
    }

    private suspend fun analyzeExperiment(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val projectId = context.args.stringArg("projectId").orEmpty()
        val project = service.project(userId, projectId) ?: return ToolCallResult.failure("project_not_found", "Проект не найден.")
        val jobId = context.args.stringArg("jobId").orEmpty()
        val job = service.labJobs(userId).firstOrNull { it.id == jobId } ?: return ToolCallResult.failure("job_not_found", "Задание не найдено.")
        if (job.projectId != projectId) return ToolCallResult.failure("project_mismatch", "Задание относится к другому проекту.")
        val priorAttempt = project.attempts.firstOrNull { it.id == job.attemptId }
        val priorPublished = priorAttempt != null && (
            priorAttempt.publishedDiarySignature.isNotBlank() ||
                priorAttempt.publishedInitiativeSignature.isNotBlank() ||
                priorAttempt.analysisDecision.isNotBlank())
        val spec = service.experiment(userId, job.experimentId) ?: return ToolCallResult.failure("experiment_not_found", "Эксперимент задания не найден.")
        if (job.outcome.isBlank() || job.outcome == "unknown") return ToolCallResult.failure("result_unknown", "Результат ещё неизвестен; анализировать нечего.")
        val resultObj = parseJsonObj(job.output) ?: JsonObject(emptyMap())
        val audit = ExperimentEvaluator.audit(resultObj, spec.code, spec.inputJson)
        val safeCode = service.sanitizeForRequest(userId, spec.code)
        val safeInput = service.sanitizeForRequest(userId, spec.inputJson)
        val safeResult = service.sanitizeForRequest(userId, job.output)
        val agent = AthenaAgent.analyzeExperiment(host, userId, project.question, project.hypothesis, project.successCriteria,
            spec.plan, spec.method, safeCode, safeInput, safeResult, audit, "curiosity-exp-analyze-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return ToolCallResult(false, "Анализ метрик недоступен: ${agent.message.ifBlank { agent.errorCode }}",
                buildJsonObject {
                    put("provider", agent.provider); put("model", agent.model)
                    put("finishReason", agent.finishReason); put("rawTail", agent.rawResponse.takeLast(1800))
                    put("requestText", agent.requestText); put("audit", audit.toJson())
                }, errorCode = agent.errorCode.ifBlank { "analysis_failed" })
        }
        val a = agent.value!!
        val reviewJson = buildJsonObject {
            put("decision", a.decision); put("outcomeReview", a.outcomeReview); put("observation", a.observation)
            put("newHypothesis", a.newHypothesis); put("nextStep", a.nextStep); put("nextExperimentIdea", a.nextExperimentIdea)
            put("hypothesisVerdict", a.hypothesisVerdict); put("missedEvents", a.missedEvents)
            put("latencyAccounting", a.latencyAccounting); put("independence", a.independence)
            put("methodFit", a.methodFit); put("measurementSource", a.measurementSource)
            put("flaws", buildJsonArray { a.flaws.forEach { add(it) } })
            put("counterexamples", buildJsonArray { a.counterexamples.forEach { add(it) } })
            put("tradeoffs", buildJsonArray { a.tradeoffs.forEach { add(it) } })
            put("timeOrigin", a.timeOrigin); put("labelDependency", a.labelDependency)
            put("codeEvidence", buildJsonArray { a.codeEvidence.forEach { add(it) } })
            put("verifiedPart", a.verifiedPart)
        }.toString()
        val (res, updated) = service.recordAnalysis(userId, projectId, job.attemptId, a.outcomeReview, a.observation,
            a.decision, a.newHypothesis.takeIf { it.isNotBlank() }, a.nextStep.takeIf { it.isNotBlank() }, at,
            audit = audit, reviewJson = reviewJson)
        if (!res.ok) {
            return ToolCallResult(false, res.message, buildJsonObject {
                put("projectId", projectId); put("jobId", job.id); put("experimentId", spec.id); put("attemptId", job.attemptId)
                put("rejectedDecision", a.decision); put("decision", audit.recommendedDecision)
                put("audit", audit.toJson()); put("blockers", buildJsonArray { audit.blockers.forEach { add(it) } })
                put("provider", agent.provider); put("model", agent.model)
                put("requestSha256", agent.requestSha256); put("responseSha256", agent.responseSha256)
            }, errorCode = res.errorCode)
        }
        val willPublish = job.outcome in setOf("success", "falsified", "insufficient_data") &&
            updated?.status != "paused" && audit.publishable
        val pub = if (willPublish) publishFinding(userId, projectId, at, priorPublished = priorPublished) else PublishOutcome(false)
        if (!willPublish && priorPublished) retractAttemptPublication(userId, projectId, job.attemptId, at)
        val gateNote = if (!audit.publishable) " Находка не передана в дневник и инициативу: детерминированный аудит выявил неполные или противоречивые доказательства." else ""
        val limitations = if (a.flaws.isNotEmpty()) " Ограничения: ${a.flaws.joinToString("; ")}." else ""
        val verifiedNote = if (a.verifiedPart.isNotBlank()) " Проверено: ${a.verifiedPart}." else ""
        val methodNote = " Методика: time_origin=${a.timeOrigin}, label_dependency=${a.labelDependency}, method_fit=${a.methodFit}, meas_source=${a.measurementSource}."
        val openNote = if (a.decision == "needs_more_data") " Вопрос остаётся открытым." else ""
        val text = "Анализ Афины (${agent.provider}/${agent.model}): ${a.observation}. Решение: ${a.decision}.$openNote " +
            "Гипотеза v${updated?.hypothesisVersion ?: 0}. Следующий шаг: ${a.nextStep.ifBlank { updated?.nextStep.orEmpty() }}.$verifiedNote$limitations$methodNote" +
            (if (pub.shared) " Результат проверки передан в дневник и инициативу." else gateNote)
        return ToolCallResult(true, text, buildJsonObject {
            put("projectId", projectId); put("jobId", job.id); put("experimentId", spec.id); put("attemptId", job.attemptId)
            put("decision", a.decision); put("outcomeReview", a.outcomeReview); put("observation", a.observation)
            put("newHypothesis", a.newHypothesis); put("nextStep", a.nextStep); put("nextExperimentIdea", a.nextExperimentIdea)
            put("hypothesisVerdict", a.hypothesisVerdict); put("methodFit", a.methodFit); put("measurementSource", a.measurementSource)
            put("flaws", buildJsonArray { a.flaws.forEach { add(it) } })
            put("missedEvents", a.missedEvents); put("latencyAccounting", a.latencyAccounting); put("independence", a.independence)
            put("counterexamples", buildJsonArray { a.counterexamples.forEach { add(it) } })
            put("tradeoffs", buildJsonArray { a.tradeoffs.forEach { add(it) } })
            put("timeOrigin", a.timeOrigin); put("labelDependency", a.labelDependency)
            put("codeEvidence", buildJsonArray { a.codeEvidence.forEach { add(it) } })
            put("verifiedPart", a.verifiedPart)
            put("audit", audit.toJson()); put("auditSummary", audit.summary())
            put("publishable", audit.publishable); put("dataBlockers", buildJsonArray { audit.dataBlockers.forEach { add(it) } })
            put("blockers", buildJsonArray { audit.blockers.forEach { add(it) } })
            put("hypothesisVersion", updated?.hypothesisVersion ?: 0); put("status", updated?.status ?: "")
            put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
            put("responseSha256", agent.responseSha256); put("attempts", agent.attempts)
            put("requestText", agent.requestText); put("rawResponse", agent.rawResponse)
            put("diaryEventId", pub.diaryEventId); put("initiativeId", pub.initiativeId); put("shared", pub.shared)
        })
    }

    private suspend fun authorModuleAction(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val need = context.args.stringArg("need").orEmpty()
        if (need.isBlank()) return ToolCallResult.failure("need_required", "Опишите новую потребность для модуля.")
        val diagnostics = context.args.stringArg("diagnostics").orEmpty()
        val previous = context.args.stringArg("previousJson").orEmpty()
        val attempt = context.args.intArg("attempt") ?: 1
        val agent = AthenaAgent.authorModule(host, userId, need, diagnostics, previous, "curiosity-module-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return ToolCallResult(false, "Модель не подготовила модуль: ${agent.message.ifBlank { agent.errorCode }}",
                buildJsonObject {
                    put("provider", agent.provider); put("model", agent.model); put("attempt", attempt)
                    put("finishReason", agent.finishReason); put("rawTail", agent.rawResponse.takeLast(600))
                }, errorCode = agent.errorCode.ifBlank { "module_author_failed" })
        }
        val d = agent.value!!
        return ToolCallResult(true, "Афина подготовила ТЗ, манифест, код и тесты модуля ${d.id} (${agent.provider}/${agent.model}); требуется сборка в изолированном стенде.", buildJsonObject {
            put("id", d.id); put("name", d.name); put("version", d.version); put("description", d.description)
            put("package", d.packageName); put("testClass", d.testClass); put("spec", d.spec)
            put("manifestJson", d.manifestJson); put("code", d.code); put("tests", d.tests)
            put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
            put("responseSha256", agent.responseSha256); put("attempts", agent.attempts); put("attempt", attempt)
        })
    }

    private suspend fun authorPatchAction(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val problem = context.args.stringArg("problem").orEmpty()
        val criteria = context.args.stringArg("criteria").orEmpty()
        val filePath = context.args.stringArg("filePath").orEmpty()
        val source = context.args.stringArg("source").orEmpty()
        val diagnostics = context.args.stringArg("diagnostics").orEmpty()
        if (problem.isBlank() || filePath.isBlank() || source.isBlank()) return ToolCallResult.failure("args_required", "Нужны проблема, путь файла и исходник.")
        val agent = AthenaAgent.proposeCorePatch(host, userId, problem, criteria, filePath, source, diagnostics, "curiosity-patch-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return ToolCallResult(false, "Модель не предложила патч: ${agent.message.ifBlank { agent.errorCode }}",
                buildJsonObject {
                    put("provider", agent.provider); put("model", agent.model)
                    put("finishReason", agent.finishReason); put("rawTail", agent.rawResponse.takeLast(600))
                }, errorCode = agent.errorCode.ifBlank { "patch_author_failed" })
        }
        val d = agent.value!!
        return ToolCallResult(true, "Афина предложила изменение ${d.file}: ${d.rationale.take(200)}", buildJsonObject {
            put("file", d.file); put("oldSnippet", d.oldSnippet); put("newSnippet", d.newSnippet)
            put("rationale", d.rationale); put("predictedTests", d.predictedTests)
            put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
            put("responseSha256", agent.responseSha256); put("attempts", agent.attempts)
        })
    }

    private suspend fun revisePatchAction(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val problem = context.args.stringArg("problem").orEmpty()
        val criteria = context.args.stringArg("criteria").orEmpty()
        val filePath = context.args.stringArg("filePath").orEmpty()
        val source = context.args.stringArg("source").orEmpty()
        val previousPatchJson = context.args.stringArg("previousPatchJson").orEmpty()
        val diagnostics = context.args.stringArg("diagnostics").orEmpty()
        if (problem.isBlank() || filePath.isBlank() || source.isBlank()) {
            return ToolCallResult.failure("args_required", "Нужны проблема, путь файла и исходник базовой версии.")
        }
        val agent = AthenaAgent.reviseCorePatch(host, userId, problem, criteria, filePath, source, previousPatchJson, diagnostics,
            "curiosity-patch-revise-${System.nanoTime()}")
        if (!agent.ok || agent.value == null) {
            return ToolCallResult(false, "Модель не предложила пересмотренный патч: ${agent.message.ifBlank { agent.errorCode }}",
                buildJsonObject {
                    put("provider", agent.provider); put("model", agent.model)
                    put("finishReason", agent.finishReason); put("rawLength", agent.rawResponse.length)
                    put("rawHead", agent.rawResponse.take(600)); put("rawTail", agent.rawResponse.takeLast(3500))
                }, errorCode = agent.errorCode.ifBlank { "patch_revision_failed" })
        }
        val d = agent.value!!
        return ToolCallResult(true, "Афина пересмотрела патч ${d.file} и предложила ${d.counterexamples.size} близких контрпримеров для самопроверки.", buildJsonObject {
            put("file", d.file); put("oldSnippet", d.oldSnippet); put("newSnippet", d.newSnippet)
            put("rationale", d.rationale); put("predictedTests", d.predictedTests)
            put("verificationPlan", d.verificationPlan)
            put("counterexamples", buildJsonArray {
                d.counterexamples.forEach { c ->
                    add(buildJsonObject {
                        put("transcript", c.transcript); put("answer", c.answer)
                        put("expected", c.expected); put("why", c.why)
                    })
                }
            })
            put("provider", agent.provider); put("model", agent.model); put("requestSha256", agent.requestSha256)
            put("responseSha256", agent.responseSha256); put("attempts", agent.attempts)
        })
    }

    private suspend fun lab(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "status"
        return when (action) {
            "configure" -> {
                val res = service.configureLab(
                    userId,
                    researchEnabled = context.args.boolArg("researchEnabled"),
                    executorConnected = context.args.boolArg("executorConnected"),
                    allowedCpu = context.args.intArg("allowedCpu"),
                    allowedMemoryMb = context.args.intArg("allowedMemoryMb"),
                    allowedTimeoutSec = context.args.intArg("allowedTimeoutSec"),
                    allowedDiskMb = context.args.intArg("allowedDiskMb"),
                    budgetUnits = context.args.intArg("budgetUnits"),
                )
                curiosityResult(res) {}
            }
            "connect_executor" -> {
                val url = context.args.stringArg("executorUrl").orEmpty()
                val token = context.args.stringArg("executorToken").orEmpty()
                val pin = context.args.stringArg("executorCertSha256").orEmpty()
                if (url.isBlank() || token.isBlank() || pin.isBlank()) {
                    return ToolCallResult.failure("bad_executor_config", "Нужны executorUrl (https), executorToken и SHA-256 сертификата.")
                }
                val health = withContext(Dispatchers.IO) {
                    runCatching { LabExecutorClient.request(url, token, pin, "GET", "/v1/health", timeoutMs = 9000) }
                }
                val resp = health.getOrNull()
                if (resp == null) return ToolCallResult.failure("executor_unreachable", "Не удалось подключиться к домашнему исполнителю по HTTPS с указанным отпечатком сертификата.")
                if (resp.status != 200) return ToolCallResult.failure("executor_auth_failed", "Исполнитель отклонил подключение (HTTP ${resp.status}).")
                val obj = parseJsonObj(resp.body) ?: JsonObject(emptyMap())
                if (jBool(obj, "ok") != true) return ToolCallResult.failure("executor_bad_health", "Исполнитель не подтвердил готовность.")
                val backend = jStr(obj, "backend") ?: "docker"
                val res = service.saveExecutorConnection(userId, url, token.trim(), pin, backend, now())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message + " Проверен HTTPS-пин сертификата, сеть внутри задания выключена.", buildJsonObject {
                    put("backend", backend); put("isolation", jStr(obj, "isolation") ?: "docker")
                })
            }
            "disconnect_executor" -> curiosityResult(service.clearExecutorConnection(userId)) {}
            "submit" -> {
                val (res, job) = service.submitLabJob(userId,
                    context.args.stringArg("projectId").orEmpty(), context.args.stringArg("attemptId").orEmpty(),
                    context.args.stringArg("attemptKey") ?: ("k_" + System.nanoTime()),
                    context.args.stringArg("command").orEmpty(),
                    context.args.intArg("cpu") ?: 1, context.args.intArg("memoryMb") ?: 256,
                    context.args.intArg("timeoutSec") ?: 60, context.args.intArg("diskMb") ?: 64,
                    context.args.stringArg("inputData")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    networkAccess = context.args.boolArg("networkAccess") ?: false,
                    hostPathAccess = context.args.boolArg("hostPathAccess") ?: false,
                )
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("jobId", job?.id ?: ""); put("workspace", job?.workspace ?: "") })
            }
            "run" -> runRealExperiment(context, userId, now())
            "author_experiment" -> authorExperiment(context, userId, now())
            "run_experiment" -> runExperimentAction(context, userId, now())
            "analyze_experiment" -> analyzeExperiment(context, userId, now())
            "author_module" -> authorModuleAction(context, userId, now())
            "author_patch" -> authorPatchAction(context, userId, now())
            "revise_patch" -> revisePatchAction(context, userId, now())
            "start" -> {
                val id = context.args.stringArg("jobId") ?: context.args.stringArg("id").orEmpty()
                curiosityResult(service.startLabJob(userId, id)) {}
            }
            "complete" -> {
                val id = context.args.stringArg("jobId") ?: context.args.stringArg("id").orEmpty()
                curiosityResult(service.completeLabJob(userId, id, context.args.stringArg("outcome") ?: "success", context.args.stringArg("output").orEmpty())) {}
            }
            "cancel" -> {
                val id = context.args.stringArg("jobId") ?: context.args.stringArg("id").orEmpty()
                val res = service.cancelLabJob(userId, id)
                val flush = flushRemoteOps(userId, now())
                if (res.ok) ToolCallResult(true, res.message + remoteFlushText(flush), buildJsonObject {
                    put("pendingRemoteOps", flush.pending); put("confirmedRemoteOps", flush.confirmed)
                }) else ToolCallResult.failure(res.errorCode, res.message)
            }
            "lose_connection" -> ToolCallResult(true, "Потеряна связь с исполнителем; прерванных заданий: ${service.loseExecutorConnection(userId)}. Их результат неизвестен.")
            "reconnect" -> {
                val res = service.reconnectExecutor(userId)
                val flush = flushRemoteOps(userId, now())
                ToolCallResult(res.ok, res.message + remoteFlushText(flush))
            }
            "reconcile" -> reconcilePendingAndResults(userId, now(), context.args.stringArg("observation"),
                context.args.stringArg("newHypothesis"), context.args.stringArg("newSuccessCriteria"), context.args.stringArg("nextStep"))
            "stop_all" -> {
                val n = service.stopAllResearch(userId)
                val flush = flushRemoteOps(userId, now())
                ToolCallResult(true, "Остановлена вся исследовательская работа; локально отменено заданий: $n.${remoteFlushText(flush)}",
                    buildJsonObject { put("cancelled", n); put("pendingRemoteOps", flush.pending); put("confirmedRemoteOps", flush.confirmed) })
            }
            else -> {
                val jobs = service.labJobs(userId)
                val cfg = service.labConfig(userId)
                val text = if (jobs.isEmpty()) "Заданий в лаборатории нет." else jobs.joinToString("\n") { j ->
                    "— ${j.id}: ${j.status}${if (j.outcome.isNotBlank()) " / ${j.outcome}" else ""}, ${j.workspace}, бюджет ${j.reservedUnits} ед.${if (j.isolation.isNotBlank()) ", ${j.isolation}" else ""}${if (j.resultSha256.isNotBlank()) ", результат ${j.resultSha256.take(12)}" else ""}${remoteLabel(j)}"
                }
                val pending = service.pendingRemoteOps(userId)
                val pendingLine = if (pending.isNotEmpty()) "\nОжидают ответа исполнителя: " + pending.joinToString("; ") { "${it.jobId}: ${if (it.action == "purge") "удаление" else "остановка"} (попыток ${it.attempts}${if (it.detail.isNotBlank()) ", ${it.detail}" else ""})" } else ""
                ToolCallResult(true, text + "\nИсполнитель: ${if (cfg.executorConnected) "подключён (${cfg.executorBackend.ifBlank { "docker" }})" else "недоступен"}." + pendingLine + "\n" + service.activeReport(userId))
            }
        }
    }

    // ------------------------------------------------------------ projects

    private suspend fun project(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        return when (action) {
            "create" -> {
                val (res, p) = service.createProject(userId, context.args.stringArg("topicId").orEmpty(),
                    context.args.stringArg("question").orEmpty(), context.args.stringArg("motivation").orEmpty(),
                    context.args.stringArg("hypothesis").orEmpty(), context.args.stringArg("successCriteria").orEmpty(),
                    context.args.stringArg("stopCondition").orEmpty(), context.args.stringArg("owner") ?: "afina")
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("projectId", p?.id ?: "") })
            }
            "explore" -> exploreTopic(userId, context.args.stringArg("topicId").orEmpty(),
                context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty(), now())
            "start_attempt" -> {
                val (res, a) = service.startAttempt(userId, context.args.stringArg("projectId").orEmpty(),
                    context.args.stringArg("step") ?: context.args.stringArg("nextStep").orEmpty(),
                    context.args.stringArg("dataRefs")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.intArg("limitUnits") ?: 10,
                    context.args.stringArg("command").orEmpty(),
                    context.args.intArg("cpu") ?: 1, context.args.intArg("memoryMb") ?: 256,
                    context.args.intArg("timeoutSec") ?: 60, context.args.intArg("diskMb") ?: 64,
                    context.args.stringArg("attemptKey") ?: ("att_" + System.nanoTime()))
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("attemptId", a?.id ?: ""); put("jobId", a?.jobId ?: "") })
            }
            "record" -> {
                val outcome = context.args.stringArg("outcome") ?: "insufficient_data"
                val requestedChange = context.args.stringArg("newHypothesis")?.isNotBlank() == true ||
                    context.args.stringArg("newSuccessCriteria")?.isNotBlank() == true
                // Raw model/executor claims are not findings: keep the attempt neutral and defer
                // hypothesis/criteria changes to Athena's audited analysis (recordAnalysis).
                val neutralObservation = "Сырой результат попытки (заявленный исход: $outcome); ожидает научного анализа и проверки методики."
                val res = service.recordAttemptOutcome(userId, context.args.stringArg("projectId").orEmpty(),
                    context.args.stringArg("attemptId").orEmpty(), outcome, neutralObservation, "",
                    newHypothesis = null, newSuccessCriteria = null)
                if (!res.ok) ToolCallResult.failure(res.errorCode.ifBlank { "failed" }, res.message)
                else ToolCallResult(true, res.message + if (requestedChange) " Гипотеза и критерии не изменяются до проверенного анализа." else "", buildJsonObject {
                    put("analysisPending", true); put("outcome", outcome)
                })
            }
            "pause" -> {
                val res = service.pauseProject(userId, context.args.stringArg("projectId").orEmpty(),
                    context.args.stringArg("reason").orEmpty(), context.args.stringArg("resumeCondition").orEmpty(),
                    now(), epoch(context, "resumeAt") ?: 0L)
                val flush = flushRemoteOps(userId, now())
                if (res.ok) ToolCallResult(true, res.message + remoteFlushText(flush), buildJsonObject { put("pendingRemoteOps", flush.pending); put("confirmedRemoteOps", flush.confirmed) })
                else ToolCallResult.failure(res.errorCode, res.message)
            }
            "resume" -> {
                val r = service.resumeProject(userId, context.args.stringArg("projectId").orEmpty())
                if (r.ok) ToolCallResult(true, r.message) else ToolCallResult.failure("resume_failed", r.message)
            }
            "tick" -> {
                val resumed = service.processDueResumes(userId, now())
                val text = if (resumed.isEmpty()) "Условия возврата пока не наступили; активные проекты без изменений."
                else resumed.joinToString("\n") { it.message }
                ToolCallResult(true, text, buildJsonObject {
                    put("resumed", resumeJson(resumed))
                })
            }
            "stop" -> {
                val pid = context.args.stringArg("projectId").orEmpty()
                val proj = service.project(userId, pid)
                val res = service.stopProject(userId, pid)
                if (res.ok && proj != null) runCatching { host.initiatives.closeInitiativesBySource(userId, "curiosity:${proj.topicId}") }
                val flush = flushRemoteOps(userId, now())
                if (res.ok) ToolCallResult(true, res.message + remoteFlushText(flush), buildJsonObject { put("pendingRemoteOps", flush.pending); put("confirmedRemoteOps", flush.confirmed) })
                else ToolCallResult.failure(res.errorCode, res.message)
            }
            "complete" -> curiosityResult(service.completeProject(userId, context.args.stringArg("projectId").orEmpty(),
                context.args.stringArg("conclusion").orEmpty(), context.args.stringArg("status") ?: "completed")) {}
            "explain" -> {
                val p = service.explainPosition(userId, context.args.stringArg("projectId").orEmpty()) ?: return ToolCallResult.failure("not_found", "Проект не найден.")
                val lastDecision = p["lastAnalysisDecision"]?.toString().orEmpty()
                val lastObs = p["lastAnalysisObservation"]?.toString().orEmpty()
                val lastFlaws = (p["lastAnalysisFlaws"] as? List<*>)?.map { it.toString() }.orEmpty()
                val lastVerified = p["lastAnalysisVerifiedPart"]?.toString().orEmpty()
                val lastTimeOrigin = p["lastAnalysisTimeOrigin"]?.toString().orEmpty()
                val lastLabelDependency = p["lastAnalysisLabelDependency"]?.toString().orEmpty()
                val lastMethodFit = p["lastAnalysisMethodFit"]?.toString().orEmpty()
                val lastMeasSource = p["lastAnalysisMeasurementSource"]?.toString().orEmpty()
                val lastUnverified = p["lastAnalysisUnverified"] == true
                val methodParts = buildList {
                    if (lastTimeOrigin.isNotBlank()) add("время=$lastTimeOrigin")
                    if (lastLabelDependency.isNotBlank()) add("метки=$lastLabelDependency")
                    if (lastMethodFit.isNotBlank()) add("метод=$lastMethodFit")
                    if (lastMeasSource.isNotBlank()) add("источник=$lastMeasSource")
                }
                val methodText = if (methodParts.isEmpty()) "" else " Методика: ${methodParts.joinToString(", ")}."
                val analysisText = when {
                    lastUnverified -> " Последний анализ не прошёл проверку достоверности и не считается выводом."
                    lastDecision.isNotBlank() -> {
                        " Последний анализ: $lastDecision — $lastObs." +
                            (if (lastVerified.isNotBlank()) " Проверено: $lastVerified." else "") +
                            (if (lastFlaws.isNotEmpty()) " Ограничения: ${lastFlaws.joinToString("; ")}." else "") +
                            methodText +
                            (if (lastDecision == "needs_more_data") " Вопрос остаётся открытым." else "")
                    }
                    else -> ""
                }
                ToolCallResult(true, "Проект «${p["question"]}»: было v${p["oldVersion"]} «${p["oldHypothesis"]}», сейчас v${p["version"]} «${p["currentHypothesis"]}». Причина: ${p["changedByObservation"]}. Следующий шаг: ${p["nextStep"]}. Проверка на телефоне ещё предстоит.$analysisText", buildJsonObject {
                    put("projectId", p["projectId"].toString()); put("oldHypothesis", p["oldHypothesis"].toString())
                    put("oldVersion", p["oldVersion"]?.toString() ?: "1"); put("hypothesis", p["currentHypothesis"].toString())
                    put("version", p["version"]?.toString() ?: "1"); put("changedByObservation", p["changedByObservation"].toString())
                    put("nextStep", p["nextStep"].toString()); put("phoneChecksPending", true)
                    put("status", p["status"]?.toString() ?: "")
                    put("lastAnalysisDecision", lastDecision); put("lastAnalysisObservation", lastObs)
                    put("lastAnalysisPublishable", p["lastAnalysisPublishable"] == true)
                    put("lastAnalysisUnverified", lastUnverified)
                    put("lastAnalysisFlaws", buildJsonArray { lastFlaws.forEach { add(it) } })
                    put("lastAnalysisVerifiedPart", lastVerified)
                    put("lastAnalysisTimeOrigin", lastTimeOrigin)
                    put("lastAnalysisLabelDependency", lastLabelDependency)
                    put("lastAnalysisMethodFit", lastMethodFit)
                    put("lastAnalysisMeasurementSource", lastMeasSource)
                })
            }
            "share" -> {
                val id = context.args.stringArg("projectId").orEmpty()
                val out = publishFinding(userId, id, now())
                if (!out.shared) {
                    if (out.text.isBlank()) ToolCallResult(true, "Новых подтверждённых результатов нет или рассказ запрещён — сохраняю тишину.")
                    else ToolCallResult.failure("share_not_delivered", "Не удалось передать находку в дневник или инициативы; текст остаётся неотправленным.")
                } else ToolCallResult(true, out.text, buildJsonObject {
                    put("diaryEventId", out.diaryEventId); put("initiativeId", out.initiativeId); put("sourceRef", out.sourceRef)
                }, displayText = out.text)
            }
            else -> {
                val resumed = service.processDueResumes(userId, now())
                val extra = if (resumed.isNotEmpty()) "\n" + resumed.joinToString("\n") { it.message } else ""
                ToolCallResult(true, service.activeReport(userId) + extra, buildJsonObject { put("resumed", resumeJson(resumed)) })
            }
        }
    }

    private fun resumeJson(resumed: List<ProjectResume>) = buildJsonArray {
        for (r in resumed) add(buildJsonObject {
            put("attemptId", r.attemptId); put("message", r.message); put("attemptNumber", r.attemptNumber)
        })
    }

    private fun journal(context: ToolCallContext, userId: String): ToolCallResult {
        val topicId = context.args.stringArg("topicId").orEmpty()
        val projectId = context.args.stringArg("projectId").orEmpty()
        return when {
            topicId.isNotBlank() -> {
                val digest = service.journalDigest(userId, topicId)
                if (digest == null) ToolCallResult(true, "Новых значимых записей для рассказа нет.")
                else ToolCallResult(true, digest)
            }
            projectId.isNotBlank() -> {
                val entries = service.projectJournal(userId, projectId)
                ToolCallResult(true, if (entries.isEmpty()) "Записей проекта нет." else entries.joinToString("\n") { "— [${it.kind}] ${it.text}" })
            }
            else -> ToolCallResult(true, "Укажите topicId или projectId.")
        }
    }

    private fun update(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        return when (action) {
            "compare" -> {
                fun parseMetrics(raw: String?): Map<String, Double> = raw.orEmpty().split(',', ';').mapNotNull { part ->
                    val bits = part.trim().split('='); val k = bits.getOrNull(0)?.trim(); val v = bits.getOrNull(1)?.trim()?.toDoubleOrNull()
                    if (k.isNullOrBlank() || v == null) null else k to v
                }.toMap()
                val cmp = service.compareBuilds(context.args.stringArg("baselineLabel") ?: "baseline",
                    context.args.stringArg("candidateLabel") ?: "candidate",
                    parseMetrics(context.args.stringArg("baselineMetrics")),
                    parseMetrics(context.args.stringArg("candidateMetrics")))
                ToolCallResult(true, cmp.tradeoff, buildJsonObject { put("tradeoff", cmp.tradeoff); put("phoneChecksPending", true) })
            }
            "propose" -> {
                val (res, p) = service.createProposal(userId, context.args.stringArg("kind") ?: "module",
                    context.args.stringArg("title") ?: context.args.stringArg("content").orEmpty(),
                    context.args.stringArg("targetVersion").orEmpty(), context.args.stringArg("baselineVersion").orEmpty(),
                    context.args.stringArg("changeSummary").orEmpty(),
                    context.args.stringArg("tests")?.split(';')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.stringArg("improvements")?.split(';')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.stringArg("regressions")?.split(';')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.stringArg("limitations")?.split(';')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.stringArg("permissions")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
                    context.args.stringArg("rollbackPlan").orEmpty(), context.args.stringArg("artifactRef").orEmpty(),
                    context.args.stringArg("sourceRef").orEmpty(), testReportPath = context.args.stringArg("testReportPath").orEmpty())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("proposalId", p?.id ?: ""); put("contentHash", p?.contentHash ?: ""); put("status", p?.status ?: "") })
            }
            "decision" -> {
                val res = service.ownerDecision(userId, context.args.stringArg("proposalId").orEmpty(),
                    context.args.stringArg("decision") ?: "view", context.args.stringArg("expectedContentHash").orEmpty(),
                    ownerConfirmed = context.confirmed)
                curiosityResult(res) {}
            }
            "modify" -> {
                val res = service.modifyProposal(userId, context.args.stringArg("proposalId").orEmpty(),
                    context.args.stringArg("changeSummary"), testReportPath = context.args.stringArg("testReportPath"))
                curiosityResult(res) {}
            }
            "verify" -> {
                val res = service.verifyProposal(userId, context.args.stringArg("proposalId").orEmpty())
                curiosityResult(res) {}
            }
            "install" -> {
                val res = service.installByLab(userId, context.args.stringArg("proposalId").orEmpty())
                ToolCallResult.failure("owner_manual_install_required", res.message)
            }
            else -> {
                val list = service.proposals(userId)
                val text = if (list.isEmpty()) "Предложений обновления нет." else list.joinToString("\n") { p ->
                    "— ${p.id}: «${p.title}» [${p.kind} ${p.baselineVersion}→${p.targetVersion}; ${p.status}; ревизия ${p.revision}; ${p.contentHash.take(12)}]"
                }
                ToolCallResult(true, text + "\nРабочие версии: ${service.workingVersions(userId)}")
            }
        }
    }
}
