package dev.afina.modules.curiosity

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@Serializable
data class InterestTopic(
    val id: String,
    val userId: String,
    val title: String,
    /** free_choice, adjacent, owner_open_question, error, conversation */
    val originType: String,
    val originNote: String = "",
    val originSourceRef: String = "",
    /** active, paused, stopped, deleted */
    val status: String = "active",
    /** allowed, limited, never_proactive */
    val ownerTell: String = "allowed",
    val ownerTellPausedUntil: Long = 0L,
    val tellPriority: Int = 3,
    val privateTerms: MutableList<String> = mutableListOf(),
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class ResearchSource(
    val id: String,
    val userId: String,
    val topicId: String,
    /** primary, dataset, publication, contradicting_publication, retelling, summary */
    val type: String,
    val title: String,
    val url: String = "",
    val origin: String = "",
    val author: String = "",
    val originalPublishedAt: Long = 0L,
    val retrievedAt: Long,
    val canonicalSourceId: String? = null,
    val contradictsSourceId: String? = null,
    val note: String = "",
    val sourceRef: String = "",
)

@Serializable
data class HypothesisRevision(
    val version: Int,
    val hypothesis: String,
    val reason: String,
    val attemptId: String = "",
    val status: String = "active", // active, superseded
    val createdAt: Long,
)

@Serializable
data class ResearchAttempt(
    val id: String,
    val projectId: String,
    val step: String,
    val dataRefs: List<String> = emptyList(),
    val limitUnits: Int = 0,
    val attemptKey: String,
    /** planned, queued, running, success, falsified, insufficient_data, execution_failure, unknown, cancelled */
    val status: String = "planned",
    val jobId: String = "",
    val observation: String = "",
    val output: String = "",
    val resultAt: Long = 0L,
    val createdAt: Long,
)

@Serializable
data class ResearchProject(
    val id: String,
    val userId: String,
    val topicId: String,
    val question: String,
    val motivation: String,
    val hypothesis: String,
    val hypothesisVersion: Int = 1,
    val revisions: MutableList<HypothesisRevision> = mutableListOf(),
    val successCriteria: String,
    val stopCondition: String,
    val owner: String = "afina", // afina, owner
    /** active, paused, completed, falsified, inconclusive, stopped */
    val status: String = "active",
    val attempts: MutableList<ResearchAttempt> = mutableListOf(),
    val nextStep: String = "",
    val pauseReason: String = "",
    val resumeCondition: String = "",
    val resumeFromAttemptId: String = "",
    val lastConfirmedAttemptId: String = "",
    val lastSharedAttemptId: String = "",
    val conclusion: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class JournalEntry(
    val id: String,
    val userId: String,
    val topicId: String = "",
    val projectId: String = "",
    val kind: String, // idea, hypothesis_changed, check, result, execution_failure, paused, resumed, stopped, conclusion
    val text: String,
    val refId: String = "",
    val createdAt: Long,
)

@Serializable
data class LabConfig(
    val researchEnabled: Boolean = false,
    /** Autonomy is off; this build never enables autonomous background execution automatically. */
    val backgroundAutonomous: Boolean = false,
    val executorConnected: Boolean = false,
    val executorSimulated: Boolean = true,
    val allowedCpu: Int = 2,
    val allowedMemoryMb: Int = 1024,
    val allowedTimeoutSec: Int = 300,
    val allowedDiskMb: Int = 512,
    val budgetUnits: Int = 100,
    val usedUnits: Int = 0,
    val networkAllowed: Boolean = false,
    val hostFsAllowed: Boolean = false,
)

@Serializable
data class LabJob(
    val id: String,
    val userId: String,
    val projectId: String = "",
    val attemptId: String = "",
    val attemptKey: String,
    val command: String,
    val cpu: Int,
    val memoryMb: Int,
    val timeoutSec: Int,
    val diskMb: Int,
    val inputData: List<String> = emptyList(),
    val workspace: String,
    val reservedUnits: Int,
    /** queued, running, done, failed, cancelled, unknown */
    val status: String = "queued",
    /** "", success, falsified, insufficient_data, execution_failure, unknown */
    val outcome: String = "",
    val output: String = "",
    val error: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class UpdateProposal(
    val id: String,
    val userId: String,
    /** module or core */
    val kind: String,
    val title: String,
    val targetVersion: String,
    val baselineVersion: String,
    val changeSummary: String,
    val tests: List<String>,
    val improvements: List<String> = emptyList(),
    val regressions: List<String> = emptyList(),
    val limitations: List<String> = emptyList(),
    val permissions: List<String> = emptyList(),
    val rollbackPlan: String,
    val artifactRef: String,
    val sourceRef: String = "",
    val comparisonJson: String = "",
    val contentHash: String,
    /** ready_for_owner, viewed, changes_requested, rejected, approved_not_installed, cancelled */
    val status: String = "ready_for_owner",
    val ownerApprovedHash: String = "",
    val revision: Int = 1,
    val createdAt: Long,
    val updatedAt: Long,
)

@Serializable
data class CuriosityState(
    var config: LabConfig = LabConfig(),
    val topics: MutableList<InterestTopic> = mutableListOf(),
    val sources: MutableList<ResearchSource> = mutableListOf(),
    val projects: MutableList<ResearchProject> = mutableListOf(),
    val journal: MutableList<JournalEntry> = mutableListOf(),
    val jobs: MutableList<LabJob> = mutableListOf(),
    val proposals: MutableList<UpdateProposal> = mutableListOf(),
    val forgottenTopics: MutableList<String> = mutableListOf(),
    val exclusions: MutableList<String> = mutableListOf(),
    var workingCoreVersion: String = "0.7.31",
    val workingModules: MutableMap<String, String> = mutableMapOf(),
    var updatedAt: Long = 0L,
)

interface CuriosityStore {
    fun load(userId: String): CuriosityState
    fun save(userId: String, state: CuriosityState)
}

data class CuriosityResult(
    val ok: Boolean,
    val errorCode: String = "",
    val message: String = "",
    val warning: String = "",
    val needsClarification: Boolean = false,
)

data class BuildComparison(
    val baselineLabel: String,
    val candidateLabel: String,
    val metricDeltas: Map<String, Double>,
    val improvements: List<String>,
    val regressions: List<String>,
    val tradeoff: String,
    val phoneChecksPending: Boolean = true,
)

data class ProjectResume(
    val ok: Boolean,
    val attemptId: String = "",
    val message: String = "",
    val attemptNumber: Int = 0,
)

class CuriosityService(
    private val store: CuriosityStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private fun now() = clock()
    private fun id(prefix: String) = prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(16)
    private fun save(userId: String, state: CuriosityState, at: Long) { state.updatedAt = at; store.save(userId, state) }
    private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^а-яa-z0-9]+"), " ").trim()
    private fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private fun addJournal(state: CuriosityState, userId: String, topicId: String, projectId: String, kind: String, text: String, refId: String, at: Long) {
        state.journal += JournalEntry(id = id("jrn"), userId = userId, topicId = topicId, projectId = projectId, kind = kind, text = text, refId = refId, createdAt = at)
    }

    // ------------------------------------------------------------ 4.1 interests / own topics

    fun createTopic(
        userId: String, title: String, originType: String, originNote: String = "",
        originSourceRef: String = "", now: Long = now(), explicitOwnerRequest: Boolean = false,
    ): Pair<CuriosityResult, InterestTopic?> {
        val clean = title.trim()
        if (clean.isBlank()) return CuriosityResult(false, "title_required", "Нужна тема.") to null
        val allowedOrigins = setOf("free_choice", "adjacent", "owner_open_question", "error", "conversation")
        if (originType !in allowedOrigins) return CuriosityResult(false, "bad_origin", "Неизвестное происхождение темы.") to null
        val state = store.load(userId)
        val key = norm(clean)
        if (key in state.forgottenTopics && !explicitOwnerRequest) {
            return CuriosityResult(false, "topic_forgotten", "Эта тема была удалена по просьбе владельца; без явной просьбы не возобновляю.") to null
        }
        state.topics.firstOrNull { norm(it.title) == key && it.status != "deleted" }?.let { existing ->
            return CuriosityResult(true, message = "Тема уже есть: «${existing.title}» (${existing.status}).") to existing
        }
        val topic = InterestTopic(
            id = id("top"), userId = userId, title = clean, originType = originType,
            originNote = originNote.trim(), originSourceRef = originSourceRef,
            createdAt = now, updatedAt = now,
        )
        state.topics += topic
        state.forgottenTopics.remove(key)
        addJournal(state, userId, topic.id, "", "idea", "Выбран вопрос «$clean»: ${originExplanation(topic)}", topic.id, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Тема «$clean»: ${originExplanation(topic)}.") to topic
    }

    fun originExplanation(topic: InterestTopic): String = when (topic.originType) {
        "free_choice" -> "свободный выбор Афины" + if (topic.originNote.isNotBlank()) " (${topic.originNote}); это её собственный интерес, не приписанный владельцу" else "; это её собственный интерес, не приписанный владельцу"
        "adjacent" -> "смежная область: ${topic.originNote.ifBlank { "рядом с обсуждённой темой" }}"
        "owner_open_question" -> "открытый вопрос из разговора: ${topic.originNote.ifBlank { "владелец упоминал тему" }}"
        "error" -> "собственная ошибка/пробел в работе: ${topic.originNote.ifBlank { "нужно разобраться" }}"
        else -> "разговор: ${topic.originNote.ifBlank { "тема возникла в беседе" }}"
    }

    fun listTopics(userId: String): List<InterestTopic> = store.load(userId).topics
    fun topic(userId: String, topicId: String): InterestTopic? = store.load(userId).topics.firstOrNull { it.id == topicId }

    fun canTellOwner(topic: InterestTopic, now: Long = now()): Boolean =
        topic.status == "active" && topic.ownerTell != "never_proactive" && topic.ownerTellPausedUntil <= now

    fun ownerFeedback(
        userId: String, topicId: String, feedback: String, now: Long = now(),
        deferUntil: Long = 0L, reason: String = "",
    ): CuriosityResult {
        val state = store.load(userId)
        val idx = state.topics.indexOfFirst { it.id == topicId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Тема не найдена.")
        val old = state.topics[idx]
        val updated = when (feedback.lowercase()) {
            "later", "позже" -> old.copy(ownerTellPausedUntil = if (deferUntil > now) deferUntil else now + 2 * 3600_000L, updatedAt = now)
            "not_interested", "неинтересно" -> old.copy(ownerTell = "limited", tellPriority = maxOf(1, old.tellPriority - 2), updatedAt = now)
            "no_tell", "не_рассказывай", "больше_не_рассказывай" -> old.copy(ownerTell = "never_proactive", updatedAt = now)
            "stop_research", "прекрати", "останови" -> old.copy(status = "stopped", updatedAt = now)
            "forget", "забудь" -> old.copy(status = "deleted", originNote = "", privateTerms = mutableListOf(), originSourceRef = "", updatedAt = now)
            "resume", "reopen", "возобнови" -> old.copy(status = "active", ownerTell = "allowed", ownerTellPausedUntil = 0L, updatedAt = now)
            else -> return CuriosityResult(false, "bad_feedback", "Неизвестное действие владельца.")
        }
        state.topics[idx] = updated
        if (updated.status == "stopped" || updated.status == "deleted") {
            val projectIds = state.projects.filter { it.topicId == topicId }.map { it.id }.toSet()
            for (p in state.projects.indices) {
                if (state.projects[p].topicId == topicId && state.projects[p].status == "active") {
                    state.projects[p] = state.projects[p].copy(status = "stopped", updatedAt = now, conclusion = "Остановлено владельцем")
                }
            }
            for (j in state.jobs.indices) {
                if ((state.jobs[j].projectId in projectIds || state.jobs[j].status in setOf("queued", "running")) &&
                    state.jobs[j].status in setOf("queued", "running") && (feedback.lowercase() == "forget" || state.jobs[j].projectId in projectIds)) {
                    state.jobs[j] = state.jobs[j].copy(status = "cancelled", error = "owner_stopped_or_forgotten", output = "", updatedAt = now)
                }
            }
        }
        if (feedback.lowercase() == "forget") {
            state.forgottenTopics += norm(old.title)
            state.sources.removeAll { it.topicId == topicId || (reason.isNotBlank() && it.sourceRef == reason) }
            state.proposals.removeAll { it.sourceRef != "" && it.sourceRef == old.originSourceRef && old.originSourceRef.isNotBlank() }
            addJournal(state, userId, topicId, "", "stopped", "Тема «${old.title}» удалена/забыта; зависимые материалы и отложенные предложения отозваны, на исполнителе помечены к удалению. Оригинал в другом сервисе не удаляется.", topicId, now)
        } else if (feedback.lowercase() == "stop_research") {
            addJournal(state, userId, topicId, "", "stopped", "Исследование темы «${old.title}» остановлено владельцем; автозапуск исключён.", topicId, now)
        }
        save(userId, state, now)
        return CuriosityResult(true, message = when (updated.status) {
            "stopped" -> "Исследование остановлено; запуски отменены, автоматическое возобновление исключено. Возобновить можно только явной просьбой."
            "deleted" -> "Тема и зависимые материалы отозваны; повторно без вашей явной просьбы она не появится."
            else -> when (updated.ownerTell) {
                "never_proactive" -> "Больше не буду сама рассказывать и включать тему в сводки; отвечу, если спросите сами."
                "limited" -> "Поняла, рассказывать буду реже; изучать в собственном бюджете могу продолжить."
                else -> "Хорошо, отложила рассказ о теме."
            }
        })
    }

    // ------------------------------------------------------------ 4.2 sources and cloud boundary

    fun addSource(
        userId: String, topicId: String, type: String, title: String, url: String = "",
        origin: String = "", author: String = "", originalPublishedAt: Long = 0L,
        retrievedAt: Long = now(), retellsSourceId: String? = null, contradictsSourceId: String? = null,
        note: String = "", sourceRef: String = "", now: Long = retrievedAt,
    ): Pair<CuriosityResult, ResearchSource?> {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return CuriosityResult(false, "topic_not_found", "Тема не найдена.") to null
        if (topic.status == "deleted") return CuriosityResult(false, "topic_deleted", "Тема удалена.") to null
        var canonicalId: String? = null
        if (type in setOf("retelling", "summary") || retellsSourceId != null) {
            val target = retellsSourceId?.let { rid -> state.sources.firstOrNull { it.id == rid } }
                ?: return CuriosityResult(false, "canonical_required", "Для пересказа нужен оригинал.") to null
            canonicalId = target.canonicalSourceId ?: target.id
        }
        if (textContainsBlocked(topic, title) || textContainsBlocked(topic, note)) {
            return CuriosityResult(false, "private_boundary", "Не сохраняю закрытую деталь в источник.") to null
        }
        val src = ResearchSource(
            id = id("src"), userId = userId, topicId = topicId, type = type, title = title.trim(), url = url.trim(),
            origin = origin.trim(), author = author.trim(), originalPublishedAt = originalPublishedAt,
            retrievedAt = retrievedAt, canonicalSourceId = canonicalId,
            contradictsSourceId = contradictsSourceId, note = note.trim(), sourceRef = sourceRef,
        )
        state.sources += src
        save(userId, state, now)
        return CuriosityResult(true, message = "Источник сохранён (${if (canonicalId != null) "пересказ/сводка, не отдельный первоисточник" else "оригинал"}).") to src
    }

    private fun textContainsBlocked(topic: InterestTopic, text: String): Boolean =
        topic.privateTerms.any { term -> term.isNotBlank() && text.contains(term, ignoreCase = true) }

    fun addPrivateBoundary(userId: String, topicId: String, term: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.topics.indexOfFirst { it.id == topicId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Тема не найдена.")
        val clean = term.trim()
        if (clean.isBlank()) return CuriosityResult(false, "bad_term", "Пустая закрытая деталь.")
        val topic = state.topics[idx]
        if (clean !in topic.privateTerms) topic.privateTerms += clean
        // Remove already stored source notes containing the closed detail from cloud-visible material.
        for (i in state.sources.indices) {
            if (state.sources[i].topicId == topicId) {
                val s = state.sources[i]
                if (s.note.contains(clean, true) || s.title.contains(clean, true)) {
                    state.sources[i] = s.copy(note = s.note.replace(clean, "[закрыто]", true), title = s.title.replace(clean, "[закрыто]", true))
                }
            }
        }
        save(userId, state, now)
        return CuriosityResult(true, message = "Закрытая деталь исключена из облачных запросов и вывода.")
    }

    fun cloudSearchQuery(userId: String, topicId: String, intent: String, now: Long = now()): String {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return ""
        var q = intent
        for (t in topic.privateTerms) q = q.replace(t, " ", ignoreCase = true)
        val clean = q.replace(Regex("\\s+"), " ").trim()
        return clean.ifBlank { "публичные источники: ${topic.title}" }
    }

    fun cloudDigest(userId: String, topicId: String, now: Long = now()): String {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return ""
        val canonical = state.sources.filter { it.topicId == topicId && it.canonicalSourceId == null }
        val lines = mutableListOf<String>()
        for (s in canonical) {
            val line = buildString {
                append(s.title)
                if (s.author.isNotBlank()) append(" — ${s.author}")
                if (s.originalPublishedAt > 0) append(", дата ${Instant.ofEpochMilli(s.originalPublishedAt).toString().take(10)}")
                if (s.url.isNotBlank()) append(", ${s.url}")
                if (s.note.isNotBlank()) append(". ${s.note}")
            }
            if (!textContainsBlocked(topic, line)) lines += line
        }
        val title = if (textContainsBlocked(topic, topic.title)) "Публичные источники" else topic.title
        return "$title:\n" + lines.joinToString("\n") { "— $it" }
    }

    fun openSource(userId: String, sourceId: String): Map<String, Any?>? {
        val state = store.load(userId)
        val requested = state.sources.firstOrNull { it.id == sourceId } ?: return null
        val canonical = requested.canonicalSourceId?.let { cid -> state.sources.firstOrNull { it.id == cid } } ?: requested
        val retellings = state.sources.filter { it.canonicalSourceId == canonical.id }
        return mapOf(
            "id" to canonical.id, "title" to canonical.title, "url" to canonical.url,
            "origin" to canonical.origin, "author" to canonical.author,
            "publishedAt" to canonical.originalPublishedAt, "retrievedAt" to canonical.retrievedAt,
            "canonical" to (requested.id == canonical.id),
            "retellings" to retellings.map { mapOf("id" to it.id, "type" to it.type, "title" to it.title, "retrievedAt" to it.retrievedAt) },
            "contradictions" to state.sources.filter { it.contradictsSourceId == canonical.id || it.id == canonical.contradictsSourceId }
                .map { mapOf("id" to it.id, "title" to it.title, "publishedAt" to it.originalPublishedAt, "url" to it.url) },
        )
    }

    fun applyMemoryExclusion(userId: String, sourceRef: String, now: Long = now()): Int {
        val state = store.load(userId)
        var changed = 0
        for (i in state.topics.indices) {
            val t = state.topics[i]
            if (t.originSourceRef == sourceRef) {
                state.topics[i] = t.copy(status = "deleted", originNote = "", originSourceRef = "", privateTerms = mutableListOf(), updatedAt = now)
                state.forgottenTopics += norm(t.title)
                changed++
            }
        }
        val removedSources = state.sources.count { it.sourceRef == sourceRef }
        state.sources.removeAll { it.sourceRef == sourceRef }
        changed += removedSources
        val removedProposals = state.proposals.count { it.sourceRef == sourceRef }
        state.proposals.removeAll { it.sourceRef == sourceRef }
        changed += removedProposals
        if (sourceRef !in state.exclusions) state.exclusions += sourceRef
        if (changed > 0) save(userId, state, now)
        return changed
    }

    // ------------------------------------------------------------ 4.3 isolated home computation

    fun labConfig(userId: String): LabConfig = store.load(userId).config

    fun configureLab(
        userId: String,
        researchEnabled: Boolean? = null, executorConnected: Boolean? = null,
        allowedCpu: Int? = null, allowedMemoryMb: Int? = null, allowedTimeoutSec: Int? = null,
        allowedDiskMb: Int? = null, budgetUnits: Int? = null, networkAllowed: Boolean? = null,
        hostFsAllowed: Boolean? = null, now: Long = now(),
    ): CuriosityResult {
        val state = store.load(userId)
        val c = state.config
        val next = c.copy(
            researchEnabled = researchEnabled ?: c.researchEnabled,
            executorConnected = executorConnected ?: c.executorConnected,
            allowedCpu = (allowedCpu ?: c.allowedCpu).coerceIn(1, 16),
            allowedMemoryMb = (allowedMemoryMb ?: c.allowedMemoryMb).coerceIn(128, 32768),
            allowedTimeoutSec = (allowedTimeoutSec ?: c.allowedTimeoutSec).coerceIn(10, 3600),
            allowedDiskMb = (allowedDiskMb ?: c.allowedDiskMb).coerceIn(32, 8192),
            budgetUnits = (budgetUnits ?: c.budgetUnits).coerceAtLeast(0),
            networkAllowed = networkAllowed ?: false,
            hostFsAllowed = hostFsAllowed ?: false,
            // Autonomous background mode is not enabled by this feature.
            backgroundAutonomous = false,
        )
        // Isolation defaults remain safe even if a caller asks for network or host FS in this stage.
        state.config = next.copy(networkAllowed = false, hostFsAllowed = false)
        save(userId, state, now)
        return CuriosityResult(true, message = "Лаборатория: исследование=${if (next.researchEnabled) "вкл" else "выкл"}, исполнитель=${if (next.executorConnected) "подключён (изолированная симуляция)" else "недоступен"}, лимиты CPU ${next.allowedCpu}, память ${next.allowedMemoryMb} МБ, срок ${next.allowedTimeoutSec} с, диск ${next.allowedDiskMb} МБ, бюджет ${next.budgetUnits} ед., сеть и рабочие каталоги запрещены, автономный фон выключен.")
    }

    fun submitLabJob(
        userId: String, projectId: String = "", attemptId: String = "", attemptKey: String,
        command: String, cpu: Int, memoryMb: Int, timeoutSec: Int, diskMb: Int,
        inputData: List<String> = emptyList(), networkAccess: Boolean = false,
        hostPathAccess: Boolean = false, now: Long = now(),
    ): Pair<CuriosityResult, LabJob?> {
        val state = store.load(userId)
        val c = state.config
        if (!c.researchEnabled) return CuriosityResult(false, "research_disabled", "Исследования выключены владельцем.") to null
        if (!c.executorConnected) return CuriosityResult(false, "executor_unavailable", "Исполнитель недоступен; результат пока неизвестен, задание не отправлено.") to null
        if (command.isBlank()) return CuriosityResult(false, "command_required", "Пустая команда.") to null
        if (networkAccess || hostPathAccess) return CuriosityResult(false, "isolation_violation", "Сеть и рабочие каталоги запрещены политикой изоляции.") to null
        if (command.contains("..") || command.startsWith("/") || command.contains("~") || Regex("(rm\\s+-rf|sudo|ssh|curl|wget)").containsMatchIn(command)) {
            return CuriosityResult(false, "isolation_violation", "Команда выходит за разрешённые границы изолированной среды.") to null
        }
        if (inputData.any { it.isBlank() || it.contains("/") || it.contains("\\") || it.contains("..") }) {
            return CuriosityResult(false, "isolation_violation", "Входные данные должны быть перечислены по разрешённым именам без путей.") to null
        }
        if (cpu !in 1..c.allowedCpu) return CuriosityResult(false, "cpu_limit", "Запрошено CPU больше выделенного лимита (${c.allowedCpu}).") to null
        if (memoryMb !in 64..c.allowedMemoryMb) return CuriosityResult(false, "memory_limit", "Запрошена память больше лимита (${c.allowedMemoryMb} МБ).") to null
        if (timeoutSec !in 1..c.allowedTimeoutSec) return CuriosityResult(false, "timeout_limit", "Срок больше разрешённого (${c.allowedTimeoutSec} с).") to null
        if (diskMb !in 1..c.allowedDiskMb) return CuriosityResult(false, "disk_limit", "Диск больше лимита (${c.allowedDiskMb} МБ).") to null
        val existing = state.jobs.firstOrNull { it.attemptKey == attemptKey }
        if (existing != null) return CuriosityResult(true, "Попытка уже учтена один раз; повторный запуск не создаёт дубль.") to existing
        val units = maxOf(1, (timeoutSec + 59) / 60 + cpu * 2)
        if (c.usedUnits + units > c.budgetUnits) {
            return CuriosityResult(false, "budget_exceeded", "Лимит расходов исчерпан: нужно $units ед., доступно ${c.budgetUnits - c.usedUnits}.") to null
        }
        val jobId = id("job")
        val job = LabJob(
            id = jobId, userId = userId, projectId = projectId, attemptId = attemptId, attemptKey = attemptKey,
            command = command.trim(), cpu = cpu, memoryMb = memoryMb, timeoutSec = timeoutSec, diskMb = diskMb,
            inputData = inputData.distinct(), workspace = "isolated/$jobId",
            reservedUnits = units, status = "queued", createdAt = now, updatedAt = now,
        )
        state.jobs += job
        state.config = c.copy(usedUnits = c.usedUnits + units)
        save(userId, state, now)
        return CuriosityResult(true, message = "Задание поставлено в изолированную среду ${job.workspace}; зарезервировано $units ед. бюджета.") to job
    }

    fun startLabJob(userId: String, jobId: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.")
        val job = state.jobs[idx]
        if (job.status != "queued") return CuriosityResult(false, "bad_state", "Задание уже не в очереди.")
        if (!state.config.executorConnected) return CuriosityResult(false, "executor_unavailable", "Исполнитель недоступен; результат неизвестен.")
        state.jobs[idx] = job.copy(status = "running", updatedAt = now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Задание запущено в ${job.workspace}.")
    }

    fun completeLabJob(userId: String, jobId: String, outcome: String, output: String = "", now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.")
        val job = state.jobs[idx]
        if (job.status in setOf("done", "failed", "cancelled", "unknown")) {
            return CuriosityResult(true, message = "Результат задания уже зафиксирован один раз.")
        }
        if (outcome !in setOf("success", "falsified", "insufficient_data", "execution_failure")) {
            return CuriosityResult(false, "bad_outcome", "Неизвестный исход опыта.")
        }
        val status = if (outcome == "execution_failure") "failed" else "done"
        state.jobs[idx] = job.copy(status = status, outcome = outcome, output = output.take(4000), updatedAt = now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Исход задания: ${outcomeLabel(outcome)}.")
    }

    fun loseExecutorConnection(userId: String, now: Long = now()): Int {
        val state = store.load(userId)
        var n = 0
        for (i in state.jobs.indices) {
            if (state.jobs[i].status == "running") {
                state.jobs[i] = state.jobs[i].copy(status = "unknown", outcome = "unknown", error = "connection_lost", output = "", updatedAt = now)
                n++
            }
        }
        state.config = state.config.copy(executorConnected = false)
        save(userId, state, now)
        return n
    }

    fun reconnectExecutor(userId: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        state.config = state.config.copy(executorConnected = true)
        save(userId, state, now)
        val unknown = state.jobs.count { it.status == "unknown" }
        return CuriosityResult(true, message = if (unknown > 0) "Исполнитель снова на связи; результаты $unknown прерванных заданий неизвестны и не считаются успехом или провалом." else "Исполнитель снова на связи.")
    }

    fun recoverAfterRestart(userId: String, now: Long = now()): Int {
        val state = store.load(userId)
        var n = 0
        for (i in state.jobs.indices) {
            if (state.jobs[i].status == "running") {
                state.jobs[i] = state.jobs[i].copy(status = "unknown", outcome = "unknown", error = "core_restarted", updatedAt = now)
                n++
            }
        }
        if (n > 0) save(userId, state, now)
        return n
    }

    fun cancelLabJob(userId: String, jobId: String, now: Long = now(), reason: String = "owner_stop"): CuriosityResult {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.")
        val job = state.jobs[idx]
        if (job.status in setOf("done", "failed", "cancelled", "unknown")) return CuriosityResult(false, "already_closed", "Задание уже завершено.")
        state.jobs[idx] = job.copy(status = "cancelled", error = reason, output = "", updatedAt = now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Задание остановлено; повторно не перезапускается.")
    }

    fun stopAllResearch(userId: String, now: Long = now()): Int {
        val state = store.load(userId)
        var n = 0
        for (i in state.jobs.indices) {
            if (state.jobs[i].status in setOf("queued", "running")) {
                state.jobs[i] = state.jobs[i].copy(status = "cancelled", error = "owner_stop_all", output = "", updatedAt = now)
                n++
            }
        }
        state.config = state.config.copy(researchEnabled = false, executorConnected = false)
        for (p in state.projects.indices) if (state.projects[p].status == "active") state.projects[p] = state.projects[p].copy(status = "paused", pauseReason = "owner_stop_all", updatedAt = now)
        save(userId, state, now)
        return n
    }

    fun labJobs(userId: String): List<LabJob> = store.load(userId).jobs

    private fun outcomeLabel(o: String): String = when (o) {
        "success" -> "подтверждено"; "falsified" -> "опровергнуто"; "insufficient_data" -> "недостаточно данных";
        "execution_failure" -> "сбой выполнения"; "unknown" -> "результат неизвестен"; else -> o
    }

    // ------------------------------------------------------------ 4.4 long-term research project

    fun createProject(
        userId: String, topicId: String, question: String, motivation: String, hypothesis: String,
        successCriteria: String, stopCondition: String, owner: String = "afina", now: Long = now(),
    ): Pair<CuriosityResult, ResearchProject?> {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return CuriosityResult(false, "topic_not_found", "Тема не найдена.") to null
        if (topic.status == "deleted") return CuriosityResult(false, "topic_deleted", "Тема удалена.") to null
        if (question.isBlank() || hypothesis.isBlank() || successCriteria.isBlank()) {
            return CuriosityResult(false, "args_required", "Нужны вопрос, гипотеза и условия успеха.") to null
        }
        val project = ResearchProject(
            id = id("prj"), userId = userId, topicId = topicId, question = question.trim(), motivation = motivation.trim(),
            hypothesis = hypothesis.trim(), successCriteria = successCriteria.trim(), stopCondition = stopCondition.trim(),
            owner = owner, createdAt = now, updatedAt = now,
        )
        project.revisions += HypothesisRevision(1, project.hypothesis, "начальная гипотеза", createdAt = now)
        state.projects += project
        addJournal(state, userId, topicId, project.id, "idea", "Начат проект: $question. Гипотеза: ${project.hypothesis}.", project.id, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Проект создан; личная цель Афины не занимает время в плане владельца.") to project
    }

    fun project(userId: String, projectId: String): ResearchProject? = store.load(userId).projects.firstOrNull { it.id == projectId }

    fun startAttempt(
        userId: String, projectId: String, nextStep: String, dataRefs: List<String>,
        limitUnits: Int, command: String, cpu: Int, memoryMb: Int, timeoutSec: Int, diskMb: Int,
        attemptKey: String, now: Long = now(),
    ): Pair<CuriosityResult, ResearchAttempt?> {
        val state = store.load(userId)
        val pIdx = state.projects.indexOfFirst { it.id == projectId }
        if (pIdx < 0) return CuriosityResult(false, "project_not_found", "Проект не найден.") to null
        val p = state.projects[pIdx]
        if (p.status != "active") return CuriosityResult(false, "project_not_active", "Проект не активен (${p.status}).") to null
        if (nextStep.isBlank()) return CuriosityResult(false, "step_required", "Не указан следующий шаг.") to null
        val topic = state.topics.firstOrNull { it.id == p.topicId }
        if (topic != null) {
            for (ref in dataRefs) for (term in topic.privateTerms) {
                if (ref.contains(term, true) || command.contains(term, true)) {
                    return CuriosityResult(false, "private_boundary", "Личная закрытая деталь не передаётся в лабораторию.") to null
                }
            }
        }
        val attemptId = id("att")
        val (submitRes, job) = submitLabJob(
            userId = userId, projectId = projectId, attemptId = attemptId, attemptKey = attemptKey,
            command = command, cpu = cpu, memoryMb = memoryMb, timeoutSec = timeoutSec, diskMb = diskMb,
            inputData = dataRefs, now = now,
        )
        if (!submitRes.ok || job == null) return submitRes to null
        // submitLabJob saved the job and budget; reload before adding the project attempt so nothing is lost.
        val fresh = store.load(userId)
        val fpIdx = fresh.projects.indexOfFirst { it.id == projectId }
        if (fpIdx < 0) return CuriosityResult(false, "project_not_found", "Проект не найден.") to null
        val fp = fresh.projects[fpIdx]
        val attempt = ResearchAttempt(
            id = attemptId, projectId = projectId, step = nextStep.trim(), dataRefs = dataRefs.distinct(),
            limitUnits = limitUnits, attemptKey = attemptKey, status = "queued", jobId = job.id, createdAt = now,
        )
        fresh.projects[fpIdx] = fp.copy(attempts = (fp.attempts + attempt).toMutableList(), nextStep = nextStep.trim(), updatedAt = now)
        val jIdx = fresh.jobs.indexOfFirst { it.id == job.id }
        if (jIdx >= 0) fresh.jobs[jIdx] = fresh.jobs[jIdx].copy(projectId = projectId, attemptId = attemptId)
        addJournal(fresh, userId, fp.topicId, projectId, "check", "Попытка: ${attempt.step}. Сравнение и критерий определены до запуска.", attempt.id, now)
        save(userId, fresh, now)
        return CuriosityResult(true, message = "Попытка запланирована; задание ${job.id} в изолированной среде.") to attempt
    }

    /** Convenience to record a completed synthetic attempt directly (without a lab executor) or after job result. */
    fun recordAttemptOutcome(
        userId: String, projectId: String, attemptId: String, outcome: String, observation: String,
        output: String = "", newHypothesis: String? = null, newSuccessCriteria: String? = null,
        jobId: String? = null, now: Long = now(),
    ): CuriosityResult {
        val state = store.load(userId)
        val pIdx = state.projects.indexOfFirst { it.id == projectId }
        if (pIdx < 0) return CuriosityResult(false, "project_not_found", "Проект не найден.")
        val p = state.projects[pIdx]
        val aIdx = p.attempts.indexOfFirst { it.id == attemptId || (attemptId.isBlank() && it.attemptKey == jobId) }
        if (aIdx < 0) return CuriosityResult(false, "attempt_not_found", "Попытка не найдена.")
        val attempt = p.attempts[aIdx]
        if (attempt.status in setOf("success", "falsified", "insufficient_data", "execution_failure", "unknown", "cancelled")) {
            return CuriosityResult(true, message = "Результат этой попытки уже учтён один раз.")
        }
        if (outcome !in setOf("success", "falsified", "insufficient_data", "execution_failure", "unknown")) {
            return CuriosityResult(false, "bad_outcome", "Неизвестный исход попытки.")
        }
        if (attempt.jobId.isNotBlank() && (jobId == null || jobId == attempt.jobId)) {
            val jIdx = state.jobs.indexOfFirst { it.id == attempt.jobId }
            if (jIdx >= 0) {
                val job = state.jobs[jIdx]
                if (job.status == "cancelled") {
                    val cancelledAttempt = attempt.copy(status = "cancelled", observation = "остановлено владельцем", resultAt = now)
                    val attempts = p.attempts.toMutableList(); attempts[aIdx] = cancelledAttempt
                    state.projects[pIdx] = p.copy(attempts = attempts, updatedAt = now)
                    save(userId, state, now)
                    return CuriosityResult(false, "attempt_cancelled", "Попытка отменена; результат не засчитан.")
                }
                val status = if (outcome == "execution_failure") "failed" else if (outcome == "unknown") "unknown" else "done"
                state.jobs[jIdx] = job.copy(status = status, outcome = outcome, output = output.take(4000), updatedAt = now)
            }
        }
        val revised = !newHypothesis.isNullOrBlank()
        val confirmed = outcome in setOf("success", "falsified", "insufficient_data")
        val updatedAttempt = attempt.copy(status = outcome, observation = observation.trim(), output = output.trim().take(2000), resultAt = now)
        val attempts = p.attempts.toMutableList(); attempts[aIdx] = updatedAttempt
        var updated = p.copy(attempts = attempts, updatedAt = now)
        if (confirmed && outcome != "insufficient_data") {
            updated = updated.copy(lastConfirmedAttemptId = attempt.id)
        }
        if (revised) {
            val revisions = updated.revisions.toMutableList()
            val oldIdx = revisions.indexOfLast { it.status == "active" }
            if (oldIdx >= 0) revisions[oldIdx] = revisions[oldIdx].copy(status = "superseded")
            val nextVersion = updated.hypothesisVersion + 1
            val reason = if (observation.isBlank()) "пересмотр после попытки ${attempt.id}" else observation.trim()
            val rewritten = newHypothesis!!.trim()
            revisions += HypothesisRevision(nextVersion, rewritten, reason, attempt.id, "active", now)
            updated = updated.copy(hypothesis = rewritten, hypothesisVersion = nextVersion, revisions = revisions,
                successCriteria = newSuccessCriteria?.trim()?.takeIf { it.isNotBlank() } ?: updated.successCriteria)
            addJournal(state, userId, updated.topicId, projectId, "hypothesis_changed",
                "Гипотеза изменена (версия $nextVersion): ${updated.hypothesis}. Причина: $reason. Прежний результат попытки ${attempt.id} сохранён.", attempt.id, now)
        }
        state.projects[pIdx] = updated
        addJournal(state, userId, updated.topicId, projectId,
            if (confirmed) "result" else "execution_failure",
            when (outcome) {
                "success" -> "Попытка ${attempt.step}: подтверждено. ${observation.trim()}"
                "falsified" -> "Попытка ${attempt.step}: опровергнуто/обнаружен компромисс. ${observation.trim()}"
                "insufficient_data" -> "Попытка ${attempt.step}: данных недостаточно. ${observation.trim()}"
                "execution_failure" -> "Попытка ${attempt.step}: сбой выполнения, научный вывод не сделан."
                else -> "Попытка ${attempt.step}: результат неизвестен (связь/перезапуск)."
            }, attempt.id, now)
        save(userId, state, now)
        val label = outcomeLabel(outcome)
        val msg = if (outcome == "execution_failure" || outcome == "unknown") "Исход «$label» не считается подтверждением или опровержением; можно возобновить с последней подтверждённой попытки."
        else if (revised) "Результат учтён, гипотеза пересмотрена до версии ${updated.hypothesisVersion}; прежний результат сохранён."
        else "Результат попытки: $label."
        return CuriosityResult(true, message = msg)
    }

    fun completeProject(userId: String, projectId: String, conclusion: String, status: String, now: Long = now()): CuriosityResult {
        if (status !in setOf("completed", "falsified", "inconclusive")) return CuriosityResult(false, "bad_status", "Итог проекта: completed, falsified или inconclusive.")
        val state = store.load(userId)
        val idx = state.projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Проект не найден.")
        val p = state.projects[idx]
        if (p.status == "stopped") return CuriosityResult(false, "project_stopped", "Остановленный проект закрывается только возобновлением владельца.")
        state.projects[idx] = p.copy(status = status, conclusion = conclusion.trim(), updatedAt = now)
        addJournal(state, userId, p.topicId, projectId, "conclusion", "Проект завершён ($status): ${conclusion.trim()}", projectId, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Проект закрыт: ${outcomeLabel(status)}. ${conclusion.trim()}")
    }

    fun pauseProject(userId: String, projectId: String, reason: String, resumeCondition: String = "", now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Проект не найден.")
        val p = state.projects[idx]
        if (p.status != "active") return CuriosityResult(false, "not_active", "Проект уже не активен.")
        state.projects[idx] = p.copy(status = "paused", pauseReason = reason.trim(), resumeCondition = resumeCondition.trim(), updatedAt = now)
        for (j in state.jobs.indices) {
            if (state.jobs[j].projectId == projectId && state.jobs[j].status in setOf("queued", "running")) {
                state.jobs[j] = state.jobs[j].copy(status = "cancelled", error = "project_paused", updatedAt = now)
            }
        }
        addJournal(state, userId, p.topicId, projectId, "paused", "Проект приостановлен: ${reason.trim()}${if (resumeCondition.isNotBlank()) "; вернуться, если: $resumeCondition" else ""}.", projectId, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Проект приостановлен; активные задания отменены. ${if (resumeCondition.isNotBlank()) "Условие возврата: $resumeCondition." else ""}")
    }

    fun resumeProject(userId: String, projectId: String, now: Long = now()): ProjectResume {
        val state = store.load(userId)
        val idx = state.projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return ProjectResume(false, message = "Проект не найден.")
        val p = state.projects[idx]
        if (p.status == "stopped") return ProjectResume(false, message = "Остановленный проект не возобновляется автоматически; нужно явное решение владельца.")
        if (p.status !in setOf("paused", "active", "falsified", "inconclusive")) return ProjectResume(false, message = "Проект уже завершён.")
        val lastConfirmed = p.attempts.lastOrNull { it.status in setOf("success", "falsified", "insufficient_data") }
            ?: p.attempts.lastOrNull { it.status in setOf("success", "falsified", "insufficient_data") }
        val resumeId = lastConfirmed?.id ?: p.lastConfirmedAttemptId
        val updated = p.copy(status = "active", pauseReason = "", resumeFromAttemptId = resumeId, resumeCondition = "", updatedAt = now)
        state.projects[idx] = updated
        addJournal(state, userId, p.topicId, projectId, "resumed",
            "Работа возобновлена с последней подтверждённой попытки ${resumeId.ifBlank { "начало" }}; незавершённые/неизвестные попытки не дублируются.", resumeId, now)
        save(userId, state, now)
        val num = updated.attempts.count { it.status in setOf("success", "falsified", "insufficient_data") }
        return ProjectResume(true, resumeId, "Продолжаю с последней подтверждённой попытки (${resumeId.ifBlank { "начало" }}); всего подтверждённых: $num.", num)
    }

    fun stopProject(userId: String, projectId: String, now: Long = now(), reason: String = "owner_stop"): CuriosityResult {
        val state = store.load(userId)
        val idx = state.projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Проект не найден.")
        val p = state.projects[idx]
        state.projects[idx] = p.copy(status = "stopped", pauseReason = reason, updatedAt = now)
        for (j in state.jobs.indices) if (state.jobs[j].projectId == projectId && state.jobs[j].status in setOf("queued", "running")) {
            state.jobs[j] = state.jobs[j].copy(status = "cancelled", error = "project_stopped", updatedAt = now)
        }
        addJournal(state, userId, p.topicId, projectId, "stopped", "Проект остановлен владельцем; автозапуск исключён.", projectId, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Проект остановлен; задания отменены, автоматическое возобновление исключено.")
    }

    fun explainPosition(userId: String, projectId: String): Map<String, Any?>? {
        val p = project(userId, projectId) ?: return null
        val old = p.revisions.firstOrNull { it.status == "superseded" } ?: p.revisions.firstOrNull()
        val current = p.revisions.lastOrNull { it.status == "active" } ?: p.revisions.lastOrNull()
        val changedBy = p.revisions.lastOrNull { it.version == p.hypothesisVersion }
        return mapOf(
            "projectId" to p.id, "question" to p.question, "status" to p.status,
            "oldHypothesis" to (old?.hypothesis ?: ""), "oldVersion" to (old?.version ?: 1),
            "currentHypothesis" to p.hypothesis, "version" to p.hypothesisVersion,
            "changedByObservation" to (changedBy?.reason ?: ""), "changedByAttempt" to (changedBy?.attemptId ?: ""),
            "successCriteria" to p.successCriteria, "stopCondition" to p.stopCondition,
            "nextStep" to p.nextStep, "resumeFrom" to p.resumeFromAttemptId,
            "attempts" to p.attempts.map { mapOf("id" to it.id, "step" to it.step, "status" to it.status, "observation" to it.observation) },
            "revisions" to p.revisions.map { mapOf("version" to it.version, "hypothesis" to it.hypothesis, "reason" to it.reason, "status" to it.status) },
            "conclusion" to p.conclusion,
            "phoneChecksPending" to true, // lab/synthetic measurements do not claim device measurement
        )
    }

    fun shouldShareUpdate(userId: String, projectId: String, now: Long = now()): String? {
        val state = store.load(userId)
        val p = state.projects.firstOrNull { it.id == projectId } ?: return null
        val topic = state.topics.firstOrNull { it.id == p.topicId } ?: return null
        if (!canTellOwner(topic, now)) return null
        if (p.status == "stopped") return null
        val confirmed = p.attempts.lastOrNull { it.status in setOf("success", "falsified", "insufficient_data") } ?: return null
        if (confirmed.id == p.lastSharedAttemptId) return null // silence without new results
        return "Новое по проекту «${p.question}»: ${outcomeLabel(confirmed.status)} — ${confirmed.observation.ifBlank { confirmed.step }}. Следующий шаг: ${p.nextStep.ifBlank { "уточнить план" }}."
    }

    fun markUpdateShared(userId: String, projectId: String, now: Long = now()): String? {
        val state = store.load(userId)
        val idx = state.projects.indexOfFirst { it.id == projectId }
        if (idx < 0) return null
        val p = state.projects[idx]
        val confirmed = p.attempts.lastOrNull { it.status in setOf("success", "falsified", "insufficient_data") } ?: return null
        state.projects[idx] = p.copy(lastSharedAttemptId = confirmed.id, updatedAt = now)
        save(userId, state, now)
        return confirmed.id
    }

    fun activeReport(userId: String): String {
        val state = store.load(userId)
        val active = state.projects.filter { it.status in setOf("active", "paused") }
        val lines = mutableListOf<String>()
        lines += "Активные проекты: ${active.size}."
        for (p in active) {
            val topic = state.topics.firstOrNull { it.id == p.topicId }
            lines += "— «${p.question}» [${p.status}; гипотеза v${p.hypothesisVersion}; попыток ${p.attempts.size}; тема: ${topic?.title ?: "—"}${if (p.pauseReason.isNotBlank()) "; пауза: ${p.pauseReason}" else ""}]"
        }
        val c = state.config
        lines += "Лаборатория: исследование=${if (c.researchEnabled) "вкл" else "выкл"}, исполнитель=${if (c.executorConnected) "подключён" else "недоступен"}, бюджет ${c.usedUnits}/${c.budgetUnits} ед., автономный фон=выкл."
        val activeJobs = state.jobs.filter { it.status in setOf("queued", "running") }
        if (activeJobs.isNotEmpty()) lines += "Задания: " + activeJobs.joinToString("; ") { "${it.id} (${it.status}, ${it.workspace})" }
        lines += "Остановить работу: organizer/curiosity stop_project или ownerFeedback stop_research; вся фоновая работа выключается отдельно."
        return lines.joinToString("\n")
    }

    fun projectJournal(userId: String, projectId: String): List<JournalEntry> =
        store.load(userId).journal.filter { it.projectId == projectId }.sortedBy { it.createdAt }

    fun journalDigest(userId: String, topicId: String, now: Long = now()): String? {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return null
        if (!canTellOwner(topic, now)) return null
        val entries = state.journal.filter { it.topicId == topicId && it.kind in setOf("hypothesis_changed", "result", "conclusion", "stopped") }
        if (entries.isEmpty()) return null
        return "Дневник Афины (${topic.title}):\n" + entries.takeLast(5).joinToString("\n") { "— ${it.text}" }
    }

    // ------------------------------------------------------------ 4.6 / 4.7 own updates, comparison, owner decision

    private fun proposalHash(kind: String, title: String, targetVersion: String, baselineVersion: String, summary: String,
                             tests: List<String>, permissions: List<String>, rollbackPlan: String, artifactRef: String,
                             improvements: List<String>, regressions: List<String>, limitations: List<String>, comparison: String): String =
        hash(listOf(kind, title, targetVersion, baselineVersion, summary, tests.joinToString("|"), permissions.joinToString("|"),
            rollbackPlan, artifactRef, improvements.joinToString("|"), regressions.joinToString("|"), limitations.joinToString("|"), comparison).joinToString("::"))

    fun compareBuilds(
        baselineLabel: String, candidateLabel: String,
        baselineMetrics: Map<String, Double>, candidateMetrics: Map<String, Double>,
        higherIsBetter: Set<String> = setOf("accuracy", "resolved"),
        lowerIsBetter: Set<String> = setOf("interruptions", "latency_ms", "false_stops"),
        now: Long = now(),
    ): BuildComparison {
        val deltas = linkedMapOf<String, Double>()
        val improvements = mutableListOf<String>()
        val regressions = mutableListOf<String>()
        for (key in (baselineMetrics.keys + candidateMetrics.keys).sorted()) {
            val b = baselineMetrics[key] ?: 0.0
            val c = candidateMetrics[key] ?: 0.0
            val d = c - b
            deltas[key] = d
            if (kotlin.math.abs(d) < 1e-9) continue
            val good = when {
                key in lowerIsBetter -> d < 0
                key in higherIsBetter -> d > 0
                else -> false
            }
            val desc = when (key) {
                "interruptions", "false_stops" -> "преждевременные остановки"
                "latency_ms" -> "задержка ответа"
                else -> key
            }
            if (good) improvements += "$desc: $b → $c" else regressions += "$desc: $b → $c"
        }
        val tradeoff = when {
            improvements.isNotEmpty() && regressions.isNotEmpty() -> "Есть компромисс: ${improvements.joinToString("; ")}; но ${regressions.joinToString("; ")}. Оба результата показаны владельцу; проверка на телефоне ещё предстоит."
            improvements.isNotEmpty() -> "Улучшение: ${improvements.joinToString("; ")}; ограничения: ${if (baselineMetrics.isEmpty()) "нет данных" else "см. отчёт"}. Проверка на телефоне ещё предстоит."
            regressions.isNotEmpty() -> "Ухудшение: ${regressions.joinToString("; ")}."
            else -> "Различий в метриках нет."
        }
        return BuildComparison(baselineLabel, candidateLabel, deltas, improvements, regressions, tradeoff, phoneChecksPending = true)
    }

    fun createProposal(
        userId: String, kind: String, title: String, targetVersion: String, baselineVersion: String,
        changeSummary: String, tests: List<String>, improvements: List<String> = emptyList(),
        regressions: List<String> = emptyList(), limitations: List<String> = emptyList(),
        permissions: List<String> = emptyList(), rollbackPlan: String, artifactRef: String,
        sourceRef: String = "", comparison: BuildComparison? = null, now: Long = now(),
    ): Pair<CuriosityResult, UpdateProposal?> {
        if (kind !in setOf("module", "core")) return CuriosityResult(false, "bad_kind", "Тип обновления: module или core.") to null
        if (title.isBlank() || changeSummary.isBlank() || tests.isEmpty() || rollbackPlan.isBlank() || artifactRef.isBlank()) {
            return CuriosityResult(false, "args_required", "Нужны описание, тесты, план возврата и ссылка на артефакт.") to null
        }
        val state = store.load(userId)
        val comparisonJson = comparison?.let { "${it.baselineLabel} -> ${it.candidateLabel}; ${it.tradeoff}" }.orEmpty()
        val h = proposalHash(kind, title, targetVersion, baselineVersion, changeSummary, tests, permissions, rollbackPlan, artifactRef, improvements, regressions, limitations, comparisonJson)
        val proposal = UpdateProposal(
            id = id("prp"), userId = userId, kind = kind, title = title.trim(), targetVersion = targetVersion.trim(),
            baselineVersion = baselineVersion.trim(), changeSummary = changeSummary.trim(), tests = tests,
            improvements = improvements, regressions = regressions, limitations = limitations,
            permissions = permissions, rollbackPlan = rollbackPlan.trim(), artifactRef = artifactRef.trim(),
            sourceRef = sourceRef, comparisonJson = comparisonJson, contentHash = h, status = "ready_for_owner",
            createdAt = now, updatedAt = now,
        )
        state.proposals += proposal
        addJournal(state, userId, "", "", "idea", "Подготовлено предложение обновления (${kind}): ${proposal.title}. Только для проверки владельцем; лаборатория не устанавливает.", proposal.id, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Предложение готово к решению владельца: ${proposal.title}; установка не выполнялась.") to proposal
    }

    fun proposals(userId: String): List<UpdateProposal> = store.load(userId).proposals

    fun ownerDecision(userId: String, proposalId: String, decision: String, expectedContentHash: String = "", now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.proposals.indexOfFirst { it.id == proposalId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Предложение не найдено.")
        val p = state.proposals[idx]
        if (p.status in setOf("rejected", "changes_requested")) return CuriosityResult(false, "already_closed", "Решение по предложению уже принято; для новой попытки нужно новое предложение.")
        val updated = when (decision.lowercase()) {
            "view", "покажи" -> p.copy(status = "viewed", updatedAt = now)
            "revise", "доработай" -> p.copy(status = "changes_requested", updatedAt = now)
            "reject", "отклоняю" -> p.copy(status = "rejected", ownerApprovedHash = "", updatedAt = now)
            "approve", "установить_согласовано" -> {
                if (expectedContentHash.isBlank() || expectedContentHash != p.contentHash) {
                    return CuriosityResult(false, "hash_mismatch", "Согласие относится только к точной показанной версии; код/состав изменились, покажите заново.")
                }
                p.copy(status = "approved_not_installed", ownerApprovedHash = p.contentHash, updatedAt = now)
            }
            else -> return CuriosityResult(false, "bad_decision", "Решение: view, revise, reject или approve.")
        }
        state.proposals[idx] = updated
        addJournal(state, userId, "", "", "conclusion", "Решение владельца по предложению «${p.title}»: ${updated.status}. Лаборатория не публикует и не устанавливает обновления.", proposalId, now)
        save(userId, state, now)
        val msg = when (updated.status) {
            "approved_not_installed" -> "Согласие на установку точной версии ${p.targetVersion} (${p.contentHash.take(12)}) записано только для этой версии. Установка выполняется владельцем штатным способом; лаборатория ничего не устанавливает."
            "viewed" -> "Материалы открыты; просмотр не разрешает установку."
            "changes_requested" -> "Отправлено на доработку; изменённый вариант нужно показать заново."
            "rejected" -> "Предложение отклонено; рабочая версия не менялась."
            else -> "Решение записано."
        }
        return CuriosityResult(true, message = msg)
    }

    fun modifyProposal(userId: String, proposalId: String, changeSummary: String?, tests: List<String>? = null, artifactRef: String? = null, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.proposals.indexOfFirst { it.id == proposalId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Предложение не найдено.")
        val old = state.proposals[idx]
        if (old.status == "approved_not_installed") {
            // Any change after approval invalidates the owner's consent for the previous exact version.
        }
        val newSummary = changeSummary?.trim()?.takeIf { it.isNotBlank() } ?: old.changeSummary
        val newTests = tests ?: old.tests
        val newArtifact = artifactRef?.trim()?.takeIf { it.isNotBlank() } ?: old.artifactRef
        val h = proposalHash(old.kind, old.title, old.targetVersion, old.baselineVersion, newSummary, newTests, old.permissions, old.rollbackPlan, newArtifact, old.improvements, old.regressions, old.limitations, old.comparisonJson)
        val updated = old.copy(changeSummary = newSummary, tests = newTests, artifactRef = newArtifact, contentHash = h,
            status = "ready_for_owner", ownerApprovedHash = "", revision = old.revision + 1, updatedAt = now)
        state.proposals[idx] = updated
        save(userId, state, now)
        return CuriosityResult(true, message = "Предложение изменено (ревизия ${updated.revision}); прежнее согласие сброшено, требуется новое решение владельца.")
    }

    fun installByLab(userId: String, proposalId: String): CuriosityResult {
        // The laboratory has no installation/publishing path by design.
        return CuriosityResult(false, "owner_manual_install_required", "Лаборатория не публикует и не устанавливает обновления; решение и установка принадлежат владельцу штатным способом.")
    }

    fun workingVersions(userId: String): Map<String, String> {
        val state = store.load(userId)
        return mapOf("core" to state.workingCoreVersion) + state.workingModules
    }
}
