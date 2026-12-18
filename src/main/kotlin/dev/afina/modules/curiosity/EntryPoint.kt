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
import kotlinx.serialization.json.jsonPrimitive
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

private data class LookupOutcome(
    val ok: Boolean, val errorCode: String = "", val message: String = "",
    val sourceIds: List<String> = emptyList(), val originalId: String = "", val originalTitle: String = "",
    val originalUrl: String = "", val originalDate: Long = 0L,
    val queryUsed: String = "", val wikiQuery: String = "", val contraQuery: String = "",
    val summaryCount: Int = 0, val contradictionId: String = "", val contradictionTitle: String = "",
    val contradictionUrl: String = "", val contradictionDate: Long = 0L, val warning: String = "",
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

    // ------------------------------------------------------------ diary / initiative / revocation bridges

    private suspend fun publishFinding(userId: String, projectId: String, at: Long): PublishOutcome {
        val payload = service.sharePayload(userId, projectId, at) ?: return PublishOutcome(false)
        val sourceRef = payload.getValue("sourceRef")
        val diaryId = runCatching {
            // "result" is one of the memory module's diary-composed assistant kinds.
            host.diary.recordEvent(userId, payload.getValue("diaryTitle"), payload.getValue("diaryContent"),
                sourceRef, "result", at, payload.getValue("dedupKey"))
        }.getOrNull()
        val initiativeId = runCatching {
            host.initiatives.queueInitiative(userId, payload.getValue("initiativeTopic"),
                payload.getValue("initiativeReason"), sourceRef, payload.getValue("priority").toIntOrNull() ?: 3)
        }.getOrNull()
        if (diaryId != null || initiativeId != null) {
            runCatching { service.markUpdateShared(userId, projectId, at) }
        }
        return PublishOutcome(diaryId != null || initiativeId != null, payload.getValue("text"),
            diaryId.orEmpty(), initiativeId.orEmpty(), sourceRef)
    }

    private suspend fun purgeExecutorJobs(userId: String, jobIds: List<String>) {
        if (jobIds.isEmpty()) return
        val cfg = store.load(userId).config
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) return
        withContext(Dispatchers.IO) {
            for (id in jobIds.distinct()) {
                runCatching {
                    LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256,
                        "DELETE", "/v1/jobs/$id", timeoutMs = 8000)
                }
            }
        }
    }

    private suspend fun revokeTopicSourceCopies(
        userId: String, topicIds: Set<String>, retractDiary: Boolean, jobIds: List<String>, at: Long,
    ) {
        for (topicId in topicIds) {
            val sourceRef = "curiosity:$topicId"
            runCatching { host.initiatives.closeInitiativesBySource(userId, sourceRef) }
            if (retractDiary) runCatching { host.diary.retractSource(userId, sourceRef) }
        }
        purgeExecutorJobs(userId, jobIds)
    }

    private fun jobIdsForProjects(userId: String, projectIds: Set<String>): List<String> =
        if (projectIds.isEmpty()) emptyList()
        else store.load(userId).jobs.filter { it.projectId in projectIds }.map { it.id }

    private fun projectIdsForTopics(userId: String, topicIds: Set<String>): Set<String> =
        store.load(userId).projects.filter { it.topicId in topicIds }.map { it.id }.toSet()

    // ------------------------------------------------------------ public sources lookup (separate from sandbox)

    private suspend fun performPublicLookup(userId: String, topic: InterestTopic, queryOverride: String, at: Long): LookupOutcome {
        val query = service.cloudSearchQuery(userId, topic.id, queryOverride, at)
        if (query.isBlank()) return LookupOutcome(false, "unsafe_or_empty_query", "Не удалось составить безопасный публичный запрос: закрытая деталь не отправляется в сеть.")
        val (fetch, works) = withContext(Dispatchers.IO) { PublicWeb.openAlexSearch(query, 5) }
        if (fetch.status != 200) {
            return LookupOutcome(false, "public_lookup_failed", "Публичный поиск OpenAlex недоступен (HTTP ${fetch.status}); запрос без закрытых деталей: «$query».")
        }
        val original = works.firstOrNull { it.doi.isNotBlank() && it.publishedAt > 0 } ?: works.firstOrNull()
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
            contentSha256 = original.recordSha256, evidence = originalEvidence, queryUsed = query, now = at,
        )
        if (!origRes.ok || originalSource == null) return LookupOutcome(false, origRes.errorCode, origRes.message)
        val sourceIds = mutableListOf(originalSource.id)
        val safeTitleQuery = service.cloudSearchQuery(userId, topic.id, topic.title, at)
        val wikiQueries = listOf(safeTitleQuery, query).filter { it.isNotBlank() }.distinct()
        val summaries = mutableListOf<Triple<WikiHit, WikiSummary, String>>()
        withContext(Dispatchers.IO) {
            outer@ for (wikiQuery in wikiQueries) {
                for (lang in listOf("ru", "en")) {
                    if (summaries.size >= 2) break@outer
                    val (wf, hits) = runCatching { PublicWeb.wikiSearch(wikiQuery, lang, 4) }.getOrNull() ?: continue
                    if (wf.status != 200) continue
                    for (hit in hits) {
                        if (summaries.size >= 2) break
                        if (summaries.any { it.first.title.equals(hit.title, ignoreCase = true) }) continue
                        val (sf, sum) = runCatching { PublicWeb.wikiSummary(hit, lang) }.getOrNull() ?: continue
                        if (sf.status == 200 && sum != null && sum.extract.isNotBlank()) {
                            summaries += Triple(hit, sum, "$lang|${sf.sha256}")
                        }
                    }
                }
            }
        }
        for ((hit, sum, meta) in summaries) {
            val lang = meta.substringBefore('|')
            val (sr, src) = service.addSource(
                userId, topic.id, "summary", "Википедия: ${sum.title}", hit.url, origin = "Wikipedia ($lang)",
                author = "Wikipedia", originalPublishedAt = sum.timestampMs, retrievedAt = at,
                retellsSourceId = originalSource.id, note = sum.extract.take(700), verified = true,
                httpStatus = 200, contentSha256 = sum.contentSha256,
                evidence = "Wikipedia REST summary HTTPS 200; язык $lang; статья «${hit.title}»",
                queryUsed = safeTitleQuery.ifBlank { query }, now = at,
            )
            if (sr.ok && src != null) sourceIds += src.id
        }
        val contraQuery = service.cloudSearchQuery(userId, topic.id,
            "$query critique OR rebuttal OR \"failure to replicate\" OR contradiction", at)
        var contraId = ""
        var contraTitle = ""
        var contraUrl = ""
        var contraDate = 0L
        if (contraQuery.isNotBlank()) {
            val (cf, cworks) = withContext(Dispatchers.IO) { runCatching { PublicWeb.openAlexSearch(contraQuery, 5) }.getOrNull() }
                ?: (HttpFetch(0, "", "", "") to emptyList())
            val contra = if (cf.status == 200) cworks.firstOrNull {
                it.openAlexId != original.openAlexId &&
                    !it.title.equals(original.title, ignoreCase = true)
            } else null
            if (contra != null) {
                val (cr, csrc) = service.addSource(
                    userId, topic.id, "contradicting_publication", contra.title, contra.url,
                    origin = "OpenAlex", author = contra.authors, originalPublishedAt = contra.publishedAt,
                    retrievedAt = at, contradictsSourceId = originalSource.id,
                    note = (contra.abstractText.take(500) + " [найдено поиском по запросу противоречащих публикаций]").trim(),
                    verified = true, httpStatus = cf.status, contentSha256 = contra.recordSha256,
                    evidence = "OpenAlex API HTTPS 200; дата ${contra.publishedLabel}; DOI ${contra.doi.ifBlank { "нет" }}",
                    queryUsed = contraQuery, now = at,
                )
                if (cr.ok && csrc != null) {
                    sourceIds += csrc.id; contraId = csrc.id; contraTitle = contra.title
                    contraUrl = contra.url; contraDate = contra.publishedAt
                }
            }
        }
        val warnings = mutableListOf<String>()
        val summaryCount = sourceIds.count { id -> store.load(userId).sources.any { it.id == id && it.canonicalSourceId != null } }
        if (summaryCount < 2) warnings += "найдено пересказов: $summaryCount"
        if (contraId.isBlank()) warnings += "противоречащая публикация не найдена"
        return LookupOutcome(
            ok = true, sourceIds = sourceIds, originalId = originalSource.id, originalTitle = original.title,
            originalUrl = original.url, originalDate = original.publishedAt,
            queryUsed = query, wikiQuery = safeTitleQuery, contraQuery = contraQuery,
            summaryCount = summaryCount, contradictionId = contraId, contradictionTitle = contraTitle,
            contradictionUrl = contraUrl, contradictionDate = contraDate,
            warning = warnings.joinToString("; "),
        )
    }

    // ------------------------------------------------------------ topics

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
                val (res, topic) = service.selfChooseTopic(userId, now())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject {
                    put("id", topic?.id ?: ""); put("title", topic?.title ?: ""); put("originType", topic?.originType ?: "")
                    put("originExplanation", topic?.let { service.originExplanation(it) } ?: ""); put("status", topic?.status ?: "")
                })
            }
            "explore" -> {
                val result = exploreTopic(userId, context.args.stringArg("topicId").orEmpty(),
                    context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty(), now())
                result
            }
            "feedback" -> {
                val id = context.args.stringArg("topicId") ?: context.args.stringArg("id").orEmpty()
                val feedback = context.args.stringArg("feedback") ?: "later"
                val fb = service.canonicalFeedback(feedback)
                val projects = projectIdsForTopics(userId, setOf(id))
                val jobIds = jobIdsForProjects(userId, projects)
                val res = service.ownerFeedback(userId, id, feedback,
                    deferUntil = epoch(context, "deferUntil") ?: 0L, reason = context.args.stringArg("reason").orEmpty())
                if (res.ok && fb in setOf("forget", "stop_research", "no_tell")) {
                    revokeTopicSourceCopies(userId, setOf(id), retractDiary = fb == "forget",
                        jobIds = if (fb == "forget") jobIds else emptyList(), at = now())
                }
                curiosityResult(res) {}
            }
            "origin" -> {
                val id = context.args.stringArg("topicId") ?: context.args.stringArg("id").orEmpty()
                val topic = service.topic(userId, id) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
                ToolCallResult(true, "Происхождение: ${service.originExplanation(topic)}.")
            }
            else -> {
                val list = service.listTopics(userId)
                val text = if (list.isEmpty()) "Тем исследований пока нет." else list.joinToString("\n") { t ->
                    "— ${t.id}: «${t.title}» [${t.status}; рассказ: ${t.ownerTell}; происхождение: ${service.originExplanation(t)}]"
                }
                ToolCallResult(true, text, buildJsonObject { put("count", list.size) })
            }
        }
    }

    private suspend fun exploreTopic(userId: String, topicIdArg: String, queryArg: String, at: Long): ToolCallResult {
        val topic: InterestTopic = if (topicIdArg.isNotBlank()) {
            service.topic(userId, topicIdArg) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
        } else {
            val (_, chosen) = service.selfChooseTopic(userId, at)
                ?: return ToolCallResult.failure("no_available_interest", "Не удалось выбрать собственную тему.")
            chosen ?: return ToolCallResult.failure("no_available_interest", "Не удалось выбрать собственную тему.")
        }
        if (topic.status == "stopped" || topic.status == "deleted") {
            return ToolCallResult.failure("topic_inactive", "Тема остановлена или удалена; без явного возобновления поиск не запускается.")
        }
        val lookup = performPublicLookup(userId, topic, queryArg, at)
        if (!lookup.ok) return ToolCallResult.failure(lookup.errorCode, lookup.message)
        val existingProject = store.load(userId).projects.firstOrNull { it.topicId == topic.id && it.status == "active" }
        val project = existingProject ?: run {
            val seed = service.seedFor(topic)
            val (pr, created) = service.createProject(
                userId, topic.id,
                seed?.question ?: "Что известно по теме «${topic.title}»?",
                seed?.motivation ?: "Собственный исследовательский вопрос Афины.",
                seed?.hypothesis ?: "Публикации по теме содержат проверяемые данные, но требуют сверки оригиналов.",
                seed?.successCriteria ?: "Найдены и сверены оригиналы и пересказы, отмечены противоречия.",
                seed?.stopCondition ?: "Если проверяемых публикаций недостаточно.",
                owner = "afina", now = at,
            )
            if (!pr.ok || created == null) return ToolCallResult.failure(pr.errorCode, pr.message)
            created
        }
        val date = java.time.Instant.ofEpochMilli(lookup.originalDate).toString().take(10)
        val observation = buildString {
            append("Литературный обзор: оригинал «${lookup.originalTitle}» (дата $date, ${lookup.originalUrl}); ")
            append("пересказов Википедии: ${lookup.summaryCount} (не считаются первоисточниками); ")
            if (lookup.contradictionId.isNotBlank()) {
                val cd = if (lookup.contradictionDate > 0) java.time.Instant.ofEpochMilli(lookup.contradictionDate).toString().take(10) else "дата не указана"
                append("противоречащая публикация «${lookup.contradictionTitle}» (дата $cd, ${lookup.contradictionUrl}); ")
            } else append("противоречащая публикация не найдена; ")
            append("запрос без закрытых деталей: «${lookup.queryUsed}».")
        }
        val (lr, attempt) = service.recordLiteratureReview(userId, project.id,
            "Литературный обзор и сверка публикаций", observation, dataRefs = lookup.sourceIds,
            nextStep = "Проверить гипотезу изолированным опытом на синтетических данных.", now = at)
        if (!lr.ok) return ToolCallResult.failure(lr.errorCode, lr.message)
        val publish = publishFinding(userId, project.id, at)
        val text = "Тема «${topic.title}»: ${service.originExplanation(topic)}. Сверено источников: ${lookup.sourceIds.size}; пересказов: ${lookup.summaryCount}; противоречие: ${if (lookup.contradictionId.isNotBlank()) "да" else "нет"}. Литературный шаг записан; гипотеза ждёт проверки."
        return ToolCallResult(true, text, buildJsonObject {
            put("topicId", topic.id); put("title", topic.title); put("originExplanation", service.originExplanation(topic))
            put("projectId", project.id); put("attemptId", attempt?.id ?: "")
            put("queryUsed", lookup.queryUsed); put("wikiQuery", lookup.wikiQuery); put("contraQuery", lookup.contraQuery)
            put("originalId", lookup.originalId); put("originalUrl", lookup.originalUrl); put("originalDate", lookup.originalDate)
            put("summaryCount", lookup.summaryCount); put("contradictionId", lookup.contradictionId)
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
                    queryUsed = context.args.stringArg("queryUsed").orEmpty())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("id", src?.id ?: ""); put("type", src?.type ?: "") })
            }
            "lookup", "public", "fetch" -> {
                if (topicId.isBlank()) return ToolCallResult.failure("topic_required", "Укажите тему для публичного поиска.")
                val topic = service.topic(userId, topicId) ?: return ToolCallResult.failure("not_found", "Тема не найдена.")
                val lookup = performPublicLookup(userId, topic, context.args.stringArg("query") ?: context.args.stringArg("intent").orEmpty(), now())
                if (!lookup.ok) ToolCallResult.failure(lookup.errorCode, lookup.message)
                else {
                    val text = "Публичные источники сверены: оригинал «${lookup.originalTitle}»${if (lookup.originalDate > 0) ", дата ${java.time.Instant.ofEpochMilli(lookup.originalDate).toString().take(10)}" else ""}; пересказов: ${lookup.summaryCount}; противоречащая публикация: ${if (lookup.contradictionId.isNotBlank()) "«${lookup.contradictionTitle}»" else "не найдена"}; запрос: «${lookup.queryUsed}»${if (lookup.warning.isNotBlank()) " (${lookup.warning})" else ""}."
                    ToolCallResult(true, text, buildJsonObject {
                        put("queryUsed", lookup.queryUsed); put("originalId", lookup.originalId); put("originalDate", lookup.originalDate)
                        put("summaryCount", lookup.summaryCount); put("contradictionId", lookup.contradictionId)
                        put("sourceIds", buildJsonArray { lookup.sourceIds.forEach { add(it) } })
                    })
                }
            }
            "open" -> {
                val id = context.args.stringArg("sourceId") ?: context.args.stringArg("id").orEmpty()
                val opened = service.openSource(userId, id) ?: return ToolCallResult.failure("not_found", "Источник не найден.")
                ToolCallResult(true, "Оригинал: «${opened["title"]}»${if (opened["url"].toString().isNotBlank()) ", ${opened["url"]}" else ""}; дата публикации ${opened["publishedAt"]}, получено ${opened["retrievedAt"]}. Пересказов: ${(opened["retellings"] as? List<*>)?.size ?: 0}.", buildJsonObject {
                    put("id", opened["id"].toString()); put("title", opened["title"].toString()); put("url", opened["url"].toString())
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
                val ref = context.args.stringArg("sourceRef").orEmpty()
                val stateBefore = store.load(userId)
                val affectedTopics = stateBefore.topics.filter { it.originSourceRef == ref }.map { it.id }.toSet()
                val affectedProjects = stateBefore.projects.filter { p ->
                    p.topicId in affectedTopics || p.attempts.any { ref in it.dataRefs }
                }.map { it.id }.toSet()
                val jobIds = jobIdsForProjects(userId, affectedProjects)
                val n = service.applyMemoryExclusion(userId, ref)
                revokeTopicSourceCopies(userId, affectedTopics, retractDiary = true, jobIds = jobIds, at = now())
                ToolCallResult(true, "Отозвано зависимых записей: $n; закрытые сведения исключены из будущих запросов, дневника и инициатив.")
            }
            else -> {
                val all = store.load(userId).sources.filter { topicId.isBlank() || it.topicId == topicId }
                val text = if (all.isEmpty()) "Источников нет." else all.joinToString("\n") { s ->
                    "— ${s.id}: [${s.type}] «${s.title}»${if (s.url.isNotBlank()) " ${s.url}" else ""}${if (s.canonicalSourceId != null) " (пересказ ${s.canonicalSourceId}, не отдельный первоисточник)" else ""}${if (s.originalPublishedAt > 0) ", ${java.time.Instant.ofEpochMilli(s.originalPublishedAt)}" else ""}${if (s.verified) ", сверен HTTPS ${s.httpStatus}" else ""}"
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
                val base = jObj(jObj(variants, "baseline_200") ?: JsonObject(emptyMap()), "heldout")
                val w350 = jObj(jObj(variants, "wait_350") ?: JsonObject(emptyMap()), "heldout")
                val tradeoff = base != null && w350 != null &&
                    (jInt(w350, "false_stops") ?: 0) < (jInt(base, "false_stops") ?: 0) &&
                    ((jStr(w350, "latency_ms")?.toDoubleOrNull() ?: 0.0) > (jStr(base, "latency_ms")?.toDoubleOrNull() ?: 0.0))
                val summary = if (tradeoff) "Исходная гипотеза о бесплатном улучшении опровергнута: обрывов меньше ценой большей задержки."
                else jStr(m, "observation").orEmpty()
                return "Отложенные синтетические примеры — ${parts.joinToString("; ")}. $summary Задержка здесь равна порогу синтетического эксперимента, это не измерение отклика Core или телефона. Провенанс: ${job.isolation.ifBlank { jStr(result, "isolation").orEmpty() }}, SHA скрипта ${jStr(result, "scriptSha256").orEmpty().take(12)}, SHA входа ${jStr(result, "inputSha256").orEmpty().take(12)}, SHA результата ${jStr(result, "resultSha256").orEmpty().take(12)}."
            }
        }
        return jStr(m, "observation").orEmpty().ifBlank { "Результат опыта: ${jStr(m, "outcome").orEmpty()}." }
    }

    private fun defaultHypothesisRevision(project: ResearchProject?, outcome: String): String? {
        if (outcome != "falsified" || project == null) return null
        return if (project.hypothesisVersion <= 1) {
            "Компромисс: увеличение ожидания уменьшает преждевременные остановки, но повышает задержку; исходная гипотеза о бесплатном улучшении опровергнута на синтетических примерах. Нужна отдельная проверка на телефоне."
        } else null
    }

    private fun defaultNextStep(outcome: String): String = when (outcome) {
        "falsified" -> "Сравнить компромиссный вариант на телефоне и измерить реальную задержку; синтетический порог не заменяет проверку на устройстве."
        "success" -> "Подготовить перенос варианта в изолированную копию Core и проверить на телефоне."
        "execution_failure", "unknown" -> "Проверить исполнителя и повторить с последней подтверждённой попытки без дубля расходов."
        else -> "Уточнить данные и следующий шаг."
    }

    private suspend fun recordRealResult(
        userId: String, job: LabJob, projectId: String, result: JsonObject,
        overrideObservation: String?, overrideHypothesis: String?, overrideSuccessCriteria: String?, overrideNextStep: String?,
        at: Long,
    ): ToolCallResult {
        val outcome = outcomeFromResult(result)
        val scriptSha = jStr(result, "scriptSha256").orEmpty()
        val inputSha = jStr(result, "inputSha256").orEmpty()
        val resultSha = jStr(result, "resultSha256").orEmpty()
        val fingerprint = jStr(result, "requestFingerprint").orEmpty()
        val isolation = jStr(result, "isolation").orEmpty()
        val elapsed = jStr(result, "elapsedSec")?.toDoubleOrNull()
            ?: (result["elapsedSec"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
        val observation = overrideObservation?.takeIf { it.isNotBlank() } ?: observationFromResult(result, job)
        val project = service.project(userId, projectId)
        val newHypothesis = overrideHypothesis?.takeIf { it.isNotBlank() } ?: defaultHypothesisRevision(project, outcome)
        val nextStep = overrideNextStep?.takeIf { it.isNotBlank() } ?: defaultNextStep(outcome)
        val (res, updatedProject) = service.recordExecutorResult(
            userId, job.id, outcome, observation, result.toString().take(4000),
            scriptSha, inputSha, resultSha, fingerprint, isolation, elapsed,
            newHypothesis, overrideSuccessCriteria, nextStep, at,
        )
        if (!res.ok) return ToolCallResult(false, res.message,
            buildJsonObject { put("jobId", job.id); put("status", "unknown") }, errorCode = res.errorCode.ifBlank { "failed" })
        val publish = if (outcome in setOf("success", "falsified", "insufficient_data")) {
            publishFinding(userId, projectId, at)
        } else PublishOutcome(false)
        val hypothesisLine = if (newHypothesis != null) " Гипотеза пересмотрена до версии ${updatedProject?.hypothesisVersion ?: "?"}." else ""
        val shareLine = if (publish.shared) " Результат записан в дневник и поставлен в инициативы." else if (outcome in setOf("success", "falsified", "insufficient_data")) " Публикация тихая: рассказ владельцу запрещён или новых данных нет." else ""
        val spoken = when (outcome) {
            "success" -> "Опыт подтверждён."
            "falsified" -> "Опыт показал компромисс; исходная гипотеза опровергнута."
            "insufficient_data" -> "Данных недостаточно."
            "execution_failure" -> "Опыт завершился сбоем выполнения."
            else -> "Результат опыта неизвестен."
        }
        return ToolCallResult(true, spoken, buildJsonObject {
            put("jobId", job.id); put("attemptId", job.attemptId); put("projectId", projectId)
            put("outcome", outcome); put("status", if (outcome == "execution_failure") "failed" else "done")
            put("hypothesisVersion", updatedProject?.hypothesisVersion ?: project?.hypothesisVersion ?: 0)
            put("isolation", isolation); put("scriptSha256", scriptSha); put("inputSha256", inputSha)
            put("resultSha256", resultSha); put("requestFingerprint", fingerprint); put("elapsedSec", elapsed)
            put("observation", observation)
            put("diaryEventId", publish.diaryEventId); put("initiativeId", publish.initiativeId); put("shared", publish.shared)
            put("nextStep", nextStep)
        }, displayText = "$spoken $observation$hypothesisLine$shareLine")
    }

    private suspend fun runRealExperiment(context: ToolCallContext, userId: String, at: Long): ToolCallResult {
        val command = context.args.stringArg("command") ?: "python pause_experiment.py"
        val script = experimentScript(command) ?: return ToolCallResult.failure("experiment_not_allowed", "Домашний исполнитель принимает только синтетический эксперимент pause_experiment.py.")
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
            val rec = reconcileUnknownJobs(userId, at, null, null, null, null)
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
        } else if (job.status == "running" && job.requestFingerprint.isNotBlank()) {
            // Already dispatched by this process earlier; continue to reconcile/poll its result below.
        }
        val freshConfig = service.labConfig(userId)
        val requestBody = buildJsonObject {
            put("jobId", job.id); put("script", script); put("input", inputNames.single())
            put("cpu", job.cpu); put("memoryMb", job.memoryMb); put("timeoutSec", job.timeoutSec)
            put("diskMb", job.diskMb); put("limitUnits", attempt.limitUnits)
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
            return ToolCallResult.failure("executor_rejected", "Исполнитель отклонил задание: $err. ${r.message}")
        }
        val fingerprint = jStr(obj, "requestFingerprint").orEmpty()
        val scriptSha = jStr(obj, "scriptSha256").orEmpty()
        val inputSha = jStr(obj, "inputSha256").orEmpty()
        val isolation = jStr(obj, "isolation") ?: "docker"
        if (fingerprint.isNotBlank()) {
            service.recordExecutorAccepted(userId, job.id, fingerprint, scriptSha, inputSha, isolation, at)
        }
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
                resultObj = jObj(statusObj, "result")
                break
            }
            if (st == "purged" || gr.status == 404) {
                service.markJobUnknown(userId, job.id, "executor_lost_job", System.currentTimeMillis())
                return ToolCallResult(false, "Исполнитель не сохранил результат задания; результат неизвестен.",
                    buildJsonObject { put("jobId", job.id); put("status", "unknown") }, errorCode = "result_unknown")
            }
        }
        val result = resultObj
        if (result == null) {
            service.markJobUnknown(userId, job.id, "result_timeout", System.currentTimeMillis())
            return ToolCallResult(false, "Исполнитель ещё не вернул результат; он остаётся неизвестным до сверки. Повторный запуск не выполняется, бюджет списан один раз.",
                buildJsonObject { put("jobId", job.id); put("attemptId", attempt.id); put("projectId", projectId); put("status", "unknown") }, errorCode = "result_unknown")
        }
        return recordRealResult(userId, job, projectId, result,
            context.args.stringArg("observation"), context.args.stringArg("newHypothesis"),
            context.args.stringArg("newSuccessCriteria"), context.args.stringArg("nextStep"), System.currentTimeMillis())
    }

    private suspend fun reconcileUnknownJobs(
        userId: String, at: Long, overrideObservation: String?, overrideHypothesis: String?,
        overrideSuccessCriteria: String?, overrideNextStep: String?,
    ): ToolCallResult {
        val cfg = service.labConfig(userId)
        if (cfg.executorUrl.isBlank() || cfg.executorToken.isBlank() || cfg.executorCertSha256.isBlank()) {
            return ToolCallResult.failure("executor_unavailable", "Нет сохранённых данных подключения домашнего исполнителя.")
        }
        val health = withContext(Dispatchers.IO) {
            runCatching { LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256, "GET", "/v1/health", timeoutMs = 8000) }
        }.getOrNull()
        if (health == null || health.status != 200) {
            return ToolCallResult.failure("executor_unavailable", "Домашний исполнитель недоступен; результаты прерванных заданий остаются неизвестными.")
        }
        service.reconnectExecutor(userId, at)
        // Reconcile unknown results AND any job whose done/failed record was interrupted
        // before its attempt/hypothesis/journal update (atomic record now prevents new ones).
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
                keptUnknown++; details += "${job.id}: отпечаток не подтверждён"
                continue
            }
            if (job.projectId.isBlank()) { keptUnknown++; continue }
            val recorded = recordRealResult(userId, job, job.projectId, res,
                overrideObservation, overrideHypothesis, overrideSuccessCriteria, overrideNextStep, System.currentTimeMillis())
            if (recorded.ok) {
                reconciled++
                val refreshed = service.labJobs(userId).firstOrNull { it.id == job.id }
                val recData = buildJsonObject {
                    put("jobId", job.id); put("projectId", job.projectId); put("attemptId", job.attemptId)
                    put("outcome", refreshed?.outcome.orEmpty()); put("status", refreshed?.status.orEmpty())
                    put("resultSha256", refreshed?.resultSha256.orEmpty())
                    put("hypothesisVersion", service.project(userId, job.projectId)?.hypothesisVersion ?: 0)
                }
                reconciledJson += recData
                details += "${job.id}: восстановлен результат ${refreshed?.outcome.orEmpty()}"
            } else {
                keptUnknown++; details += "${job.id}: ${recorded.errorCode}"
            }
        }
        val msg = "Сверка с исполнителем: восстановлено $reconciled, остаются неизвестными $keptUnknown." +
            if (details.isNotEmpty()) " " + details.joinToString("; ") + "." else ""
        return ToolCallResult(true, msg, buildJsonObject {
            put("reconciled", reconciled); put("keptUnknown", keptUnknown); put("pendingTotal", pending.size)
            put("jobs", buildJsonArray { reconciledJson.forEach { add(it) } })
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
                val cfg = service.labConfig(userId)
                if (cfg.executorUrl.isNotBlank() && cfg.executorToken.isNotBlank() && cfg.executorCertSha256.isNotBlank()) {
                    val targetJob = service.labJobs(userId).firstOrNull { it.id == id }
                    if (targetJob != null && targetJob.status in setOf("queued", "running")) {
                        withContext(Dispatchers.IO) {
                            runCatching { LabExecutorClient.request(cfg.executorUrl, cfg.executorToken, cfg.executorCertSha256, "POST", "/v1/jobs/$id/cancel", "{}", 8000) }
                        }
                    }
                }
                curiosityResult(service.cancelLabJob(userId, id)) {}
            }
            "lose_connection" -> ToolCallResult(true, "Потеряна связь с исполнителем; прерванных заданий: ${service.loseExecutorConnection(userId)}. Их результат неизвестен.")
            "reconnect" -> {
                val res = service.reconnectExecutor(userId)
                ToolCallResult(res.ok, res.message)
            }
            "reconcile" -> reconcileUnknownJobs(userId, now(), context.args.stringArg("observation"),
                context.args.stringArg("newHypothesis"), context.args.stringArg("newSuccessCriteria"), context.args.stringArg("nextStep"))
            "stop_all" -> ToolCallResult(true, "Остановлена вся исследовательская работа; отменено заданий: ${service.stopAllResearch(userId)}.")
            else -> {
                val jobs = service.labJobs(userId)
                val cfg = service.labConfig(userId)
                val text = if (jobs.isEmpty()) "Заданий в лаборатории нет." else jobs.joinToString("\n") { j ->
                    "— ${j.id}: ${j.status}${if (j.outcome.isNotBlank()) " / ${j.outcome}" else ""}, ${j.workspace}, бюджет ${j.reservedUnits} ед.${if (j.isolation.isNotBlank()) ", ${j.isolation}" else ""}${if (j.resultSha256.isNotBlank()) ", результат ${j.resultSha256.take(12)}" else ""}"
                }
                ToolCallResult(true, text + "\nИсполнитель: ${if (cfg.executorConnected) "подключён (${cfg.executorBackend.ifBlank { "docker" }})" else "недоступен"}.\n" + service.activeReport(userId))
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
                val res = service.recordAttemptOutcome(userId, context.args.stringArg("projectId").orEmpty(),
                    context.args.stringArg("attemptId").orEmpty(), context.args.stringArg("outcome") ?: "insufficient_data",
                    context.args.stringArg("observation").orEmpty(), context.args.stringArg("output").orEmpty(),
                    context.args.stringArg("newHypothesis"), context.args.stringArg("newSuccessCriteria"))
                curiosityResult(res) {}
            }
            "pause" -> curiosityResult(service.pauseProject(userId, context.args.stringArg("projectId").orEmpty(), context.args.stringArg("reason").orEmpty(), context.args.stringArg("resumeCondition").orEmpty())) {}
            "resume" -> {
                val r = service.resumeProject(userId, context.args.stringArg("projectId").orEmpty())
                if (r.ok) ToolCallResult(true, r.message) else ToolCallResult.failure("resume_failed", r.message)
            }
            "stop" -> {
                val pid = context.args.stringArg("projectId").orEmpty()
                val proj = service.project(userId, pid)
                val res = service.stopProject(userId, pid)
                if (res.ok && proj != null) {
                    val topicIds = setOf(proj.topicId)
                    for (tid in topicIds) runCatching { host.initiatives.closeInitiativesBySource(userId, "curiosity:$tid") }
                }
                curiosityResult(res) {}
            }
            "complete" -> curiosityResult(service.completeProject(userId, context.args.stringArg("projectId").orEmpty(),
                context.args.stringArg("conclusion").orEmpty(), context.args.stringArg("status") ?: "completed")) {}
            "explain" -> {
                val p = service.explainPosition(userId, context.args.stringArg("projectId").orEmpty()) ?: return ToolCallResult.failure("not_found", "Проект не найден.")
                ToolCallResult(true, "Проект «${p["question"]}»: было v${p["oldVersion"]} «${p["oldHypothesis"]}», сейчас v${p["version"]} «${p["currentHypothesis"]}». Причина: ${p["changedByObservation"]}. Следующий шаг: ${p["nextStep"]}. Проверка на телефоне ещё предстоит.", buildJsonObject {
                    put("projectId", p["projectId"].toString()); put("oldHypothesis", p["oldHypothesis"].toString())
                    put("oldVersion", p["oldVersion"]?.toString() ?: "1"); put("hypothesis", p["currentHypothesis"].toString())
                    put("version", p["version"]?.toString() ?: "1"); put("changedByObservation", p["changedByObservation"].toString())
                    put("nextStep", p["nextStep"].toString()); put("phoneChecksPending", true)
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
            else -> ToolCallResult(true, service.activeReport(userId))
        }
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
