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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = CuriosityModule(host, manifest)
}

private fun kotlinx.serialization.json.JsonObject.boolArg(name: String): Boolean? =
    stringArg(name)?.trim()?.lowercase()?.let {
        when (it) { "true", "1", "yes", "да" -> true; "false", "0", "no", "нет" -> false; else -> null }
    }

private fun <T> curiosityResult(r: CuriosityResult, block: () -> T): ToolCallResult =
    if (r.ok) ToolCallResult(true, r.message) else ToolCallResult.failure(r.errorCode.ifBlank { "failed" }, r.message)

private class CuriosityModule(
    private val host: ModuleHost,
    override val manifest: ModuleManifest,
) : BuiltinModule {
    private val db = CuriosityDb(host.context)
    private val store = SqliteCuriosityStore(host.context, db)
    private val service = CuriosityService(store)

    override suspend fun authorize(context: ToolCallContext, tool: ToolManifest): PermissionDecision? {
        if (context.userId == null) return PermissionDecision(false, reason = "user_required")
        return null
    }

    private fun epoch(context: ToolCallContext, name: String): Long? =
        context.args.stringArg(name)?.trim()?.toLongOrNull() ?: context.args.intArg(name)?.toLong()

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        val userId = context.userId ?: return ToolCallResult.failure("unauthorized", "Доступно только владельцу.")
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

    private fun topics(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        return when (action) {
            "create" -> {
                val (res, topic) = service.createTopic(userId, context.args.stringArg("title") ?: context.args.stringArg("content").orEmpty(),
                    context.args.stringArg("originType") ?: "free_choice", context.args.stringArg("originNote").orEmpty(),
                    context.args.stringArg("sourceRef").orEmpty(), explicitOwnerRequest = context.args.boolArg("explicitOwnerRequest") ?: false)
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject {
                    put("id", topic?.id ?: ""); put("title", topic?.title ?: ""); put("originType", topic?.originType ?: "")
                    put("originExplanation", topic?.let { service.originExplanation(it) } ?: ""); put("status", topic?.status ?: "")
                })
            }
            "feedback" -> {
                val id = context.args.stringArg("topicId") ?: context.args.stringArg("id").orEmpty()
                val res = service.ownerFeedback(userId, id, context.args.stringArg("feedback") ?: "later",
                    deferUntil = epoch(context, "deferUntil") ?: 0L, reason = context.args.stringArg("reason").orEmpty())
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

    private fun sources(context: ToolCallContext, userId: String): ToolCallResult {
        val action = context.args.stringArg("action")?.trim()?.lowercase() ?: "list"
        val topicId = context.args.stringArg("topicId").orEmpty()
        return when (action) {
            "add" -> {
                val (res, src) = service.addSource(userId, topicId, context.args.stringArg("type") ?: "publication",
                    context.args.stringArg("title") ?: context.args.stringArg("content").orEmpty(),
                    context.args.stringArg("url").orEmpty(), context.args.stringArg("origin").orEmpty(),
                    context.args.stringArg("author").orEmpty(), epoch(context, "publishedAt") ?: 0L,
                    epoch(context, "retrievedAt") ?: System.currentTimeMillis(),
                    context.args.stringArg("retellsSourceId"), context.args.stringArg("contradictsSourceId"),
                    context.args.stringArg("note").orEmpty(), context.args.stringArg("sourceRef").orEmpty())
                if (!res.ok) ToolCallResult.failure(res.errorCode, res.message)
                else ToolCallResult(true, res.message, buildJsonObject { put("id", src?.id ?: ""); put("type", src?.type ?: "") })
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
                val n = service.applyMemoryExclusion(userId, ref)
                ToolCallResult(true, "Отозвано зависимых записей: $n; закрытые сведения исключены из будущих запросов.")
            }
            else -> {
                val all = store.load(userId).sources.filter { topicId.isBlank() || it.topicId == topicId }
                val text = if (all.isEmpty()) "Источников нет." else all.joinToString("\n") { s ->
                    "— ${s.id}: [${s.type}] «${s.title}»${if (s.url.isNotBlank()) " ${s.url}" else ""}${if (s.canonicalSourceId != null) " (пересказ ${s.canonicalSourceId}, не отдельный первоисточник)" else ""}${if (s.originalPublishedAt > 0) ", ${java.time.Instant.ofEpochMilli(s.originalPublishedAt)}" else ""}"
                }
                ToolCallResult(true, text)
            }
        }
    }

    private fun lab(context: ToolCallContext, userId: String): ToolCallResult {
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
                curiosityResult(service.cancelLabJob(userId, id)) {}
            }
            "lose_connection" -> ToolCallResult(true, "Потеряна связь с исполнителем; прерванных заданий: ${service.loseExecutorConnection(userId)}. Их результат неизвестен.")
            "reconnect" -> curiosityResult(service.reconnectExecutor(userId)) {}
            "stop_all" -> ToolCallResult(true, "Остановлена вся исследовательская работа; отменено заданий: ${service.stopAllResearch(userId)}.")
            else -> {
                val jobs = service.labJobs(userId)
                val text = if (jobs.isEmpty()) "Заданий в лаборатории нет." else jobs.joinToString("\n") { j ->
                    "— ${j.id}: ${j.status}${if (j.outcome.isNotBlank()) " / ${j.outcome}" else ""}, ${j.workspace}, бюджет ${j.reservedUnits} ед."
                }
                ToolCallResult(true, text + "\n" + service.activeReport(userId))
            }
        }
    }

    private fun project(context: ToolCallContext, userId: String): ToolCallResult {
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
            "stop" -> curiosityResult(service.stopProject(userId, context.args.stringArg("projectId").orEmpty())) {}
            "complete" -> curiosityResult(service.completeProject(userId, context.args.stringArg("projectId").orEmpty(),
                context.args.stringArg("conclusion").orEmpty(), context.args.stringArg("status") ?: "completed")) {}
            "explain" -> {
                val p = service.explainPosition(userId, context.args.stringArg("projectId").orEmpty()) ?: return ToolCallResult.failure("not_found", "Проект не найден.")
                ToolCallResult(true, "Проект «${p["question"]}»: было v${p["oldVersion"]} «${p["oldHypothesis"]}», сейчас v${p["version"]} «${p["currentHypothesis"]}». Причина: ${p["changedByObservation"]}. Следующий шаг: ${p["nextStep"]}. Проверка на телефоне ещё предстоит.")
            }
            "share" -> {
                val id = context.args.stringArg("projectId").orEmpty()
                val text = service.shouldShareUpdate(userId, id)
                if (text == null) ToolCallResult(true, "Новых подтверждённых результатов нет — сохраняю тишину.")
                else { service.markUpdateShared(userId, id); ToolCallResult(true, text) }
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
                    context.args.stringArg("decision") ?: "view", context.args.stringArg("expectedContentHash").orEmpty())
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
