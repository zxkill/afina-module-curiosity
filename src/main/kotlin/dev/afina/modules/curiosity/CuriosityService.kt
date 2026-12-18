package dev.afina.modules.curiosity

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipFile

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
    val lookupQuery: String = "",
    val seedKey: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)

data class InterestSeed(
    val key: String,
    val title: String,
    val lookupQuery: String,
    val question: String,
    val motivation: String,
    val hypothesis: String,
    val successCriteria: String,
    val stopCondition: String,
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
    /** Verification against the actual public page fetched over HTTPS. */
    val verified: Boolean = false,
    val httpStatus: Int = 0,
    val contentSha256: String = "",
    val evidence: String = "",
    val queryUsed: String = "",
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
    /** Paired home executor control-plane endpoint (HTTPS with pinned lab certificate). */
    val executorUrl: String = "",
    val executorToken: String = "",
    val executorCertSha256: String = "",
    val executorBackend: String = "",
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
    /** Provenance returned by the real executor after a verified run. */
    val scriptSha256: String = "",
    val inputSha256: String = "",
    val resultSha256: String = "",
    val requestFingerprint: String = "",
    val isolation: String = "",
    val elapsedSec: Double = 0.0,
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
    val testReportPath: String = "",
    val testReportSha256: String = "",
    val artifactSha256: String = "",
    val artifactComposition: List<String> = emptyList(),
    val viewedContentHash: String = "",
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
    val missingMetrics: List<String> = emptyList(),
    val comparable: Boolean = true,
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

    /** Internal circle of Athena's own questions; it is not derived from the owner's profile. */
    val ownSeeds: List<InterestSeed> = listOf(
        InterestSeed(
            "birdsong", "Как птицы учатся петь", "birdsong learning vocal learning",
            "Как молодые птицы осваивают песню и какие механизмы обучения подтверждены публикациями?",
            "Собственный интерес Афины к обучению песне у птиц; не связан с делами владельца.",
            "Обучение песне у певчих птиц опирается на слуховой образец и поэтапную практику с обратной связью.",
            "Найти и сверить рецензируемые обзоры и экспериментальные работы с датами и ссылками; отделить оригиналы от пересказов.",
            "Если подтверждённых публикаций мало или противоречия не разрешаются источниками.",
        ),
        InterestSeed(
            "pause-speech", "Пауза в речи и конец реплики человека",
            "speech pause turn-taking end of utterance",
            "Почему пауза не всегда означает конец реплики и как это влияет на разговорные системы?",
            "Наблюдение из собственной работы: преждевременная реакция обрывает человека.",
            "Короткая внутренняя пауза статистически отличается от настоящего конца реплики, но одного порога тишины недостаточно.",
            "Сверить публикации о паузах и передаче реплики с датами и ссылками; отметить противоречащие результаты.",
            "Если публикации не дают проверяемых различий или данных слишком мало.",
        ),
        InterestSeed(
            "sleep-memory", "Как сон влияет на закрепление памяти",
            "sleep memory consolidation review",
            "Что известно о связи сна и закрепления декларативной памяти?",
            "Собственный вопрос Афины о том, как воспоминания переходят в долговременную память.",
            "Сон способствует консолидации памяти, но эффект зависит от стадии сна и типа задачи.",
            "Найти обзоры и исследования с датами и ссылками, отметить ограничения и противоречия.",
            "Если найденные работы не позволяют отделить эффект сна от других факторов.",
        ),
        InterestSeed(
            "octopus-sleep", "Почему у осьминогов бывает сон, похожий на активный",
            "octopus sleep active sleep review",
            "Что известно о фазах сна головоногих моллюсков?",
            "Свободный выбор Афины: необычное явление из сравнительной физиологии.",
            "У головоногих описаны чередующиеся состояния покоя и активности, но их нельзя напрямую отождествлять с быстрым сном млекопитающих.",
            "Сверить оригинальные публикации и обзоры, отделив наблюдения от интерпретаций.",
            "Если доступные публикации не содержат проверяемых данных о фазах сна.",
        ),
    )

    fun seedFor(topic: InterestTopic): InterestSeed? =
        ownSeeds.firstOrNull { it.key == topic.seedKey } ?: ownSeeds.firstOrNull { it.title == topic.title }

    /**
     * Athena selects her own free-choice question without any owner input.
     * Forgotten or stopped topics are never silently reopened under a new name.
     */
    fun selfChooseTopic(userId: String, now: Long = now()): Pair<CuriosityResult, InterestTopic?> {
        val state = store.load(userId)
        val activeTitles = state.topics.filter { it.status !in setOf("deleted", "stopped") }.map { norm(it.title) }.toSet()
        val available = ownSeeds.filter { seed ->
            norm(seed.title) !in activeTitles && norm(seed.title) !in state.forgottenTopics &&
                state.topics.none { norm(it.title) == norm(seed.title) && it.status == "stopped" }
        }
        val seed = available.firstOrNull()
            ?: return CuriosityResult(false, "no_available_interest", "Все собственные вопросы уже открыты, остановлены или забыты; новый без явного повода не выбираю.") to null
        val (res, topic) = createTopic(
            userId, seed.title, "free_choice",
            "собственный выбор Афины: ${seed.motivation}",
            now = now, explicitOwnerRequest = false, lookupQuery = seed.lookupQuery, seedKey = seed.key,
        )
        return res to topic
    }

    fun createTopic(
        userId: String, title: String, originType: String, originNote: String = "",
        originSourceRef: String = "", now: Long = now(), explicitOwnerRequest: Boolean = false,
        lookupQuery: String = "", seedKey: String = "",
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
            lookupQuery = lookupQuery.trim(), seedKey = seedKey.trim(),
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
        val fb = canonicalFeedback(feedback)
        val projectIds = state.projects.filter { it.topicId == topicId }.map { it.id }.toSet()
        val updated = when (fb) {
            "later", "позже" -> old.copy(ownerTellPausedUntil = if (deferUntil > now) deferUntil else now + 2 * 3600_000L, updatedAt = now)
            "not_interested", "неинтересно" -> old.copy(ownerTell = "limited", tellPriority = maxOf(1, old.tellPriority - 2), updatedAt = now)
            "no_tell", "не_рассказывай", "больше_не_рассказывай" -> old.copy(ownerTell = "never_proactive", updatedAt = now)
            "stop_research", "прекрати", "останови" -> old.copy(status = "stopped", updatedAt = now)
            "forget", "забудь" -> old.copy(status = "deleted", title = "[удалённая тема]", originNote = "", privateTerms = mutableListOf(), originSourceRef = "", updatedAt = now)
            "resume", "reopen", "возобнови" -> old.copy(status = "active", ownerTell = "allowed", ownerTellPausedUntil = 0L, updatedAt = now)
            else -> return CuriosityResult(false, "bad_feedback", "Неизвестное действие владельца.")
        }
        state.topics[idx] = updated
        if (fb == "stop_research" || fb == "forget") {
            for (p in state.projects.indices) {
                if (state.projects[p].topicId == topicId) {
                    state.projects[p] = state.projects[p].copy(
                        status = "stopped", updatedAt = now,
                        conclusion = if (fb == "forget") "Удалено/забыто владельцем" else "Остановлено владельцем",
                    )
                }
            }
            // Cancel/withdraw dependent jobs in all states. Forgotten jobs lose their result output too.
            for (j in state.jobs.indices) {
                val job = state.jobs[j]
                if (job.projectId.isNotBlank() && job.projectId in projectIds) {
                    if (fb == "forget") {
                        state.jobs[j] = job.copy(
                            status = "cancelled", error = "owner_forgotten", outcome = "",
                            output = "", command = "[redacted]", inputData = emptyList(), updatedAt = now,
                        )
                    } else if (job.status in setOf("queued", "running")) {
                        state.jobs[j] = job.copy(status = "cancelled", error = "owner_stopped", output = "", updatedAt = now)
                    }
                }
            }
        }
        if (fb == "forget") {
            state.forgottenTopics += norm(old.title)
            // Remove all derived project/question/attempt data and journal lines instead of merely stopping them.
            state.projects.removeAll { it.topicId == topicId }
            state.sources.removeAll { it.topicId == topicId || (reason.isNotBlank() && it.sourceRef == reason) || (old.originSourceRef.isNotBlank() && it.sourceRef == old.originSourceRef) }
            state.journal.removeAll { it.topicId == topicId || it.projectId in projectIds || (reason.isNotBlank() && it.refId == reason) }
            state.proposals.removeAll {
                (old.originSourceRef.isNotBlank() && it.sourceRef == old.originSourceRef) ||
                    (reason.isNotBlank() && it.sourceRef == reason)
            }
            addJournal(state, userId, "", "", "stopped", "Удалённая тема и зависимые материалы отозваны; на исполнителе помечены к удалению. Оригинал в другом сервисе не удаляется.", topicId, now)
        } else if (fb == "stop_research") {
            addJournal(state, userId, topicId, "", "stopped", "Исследование темы «${old.title}» остановлено владельцем; новые проекты и попытки по ней запрещены до явного возобновления.", topicId, now)
        }
        save(userId, state, now)
        return CuriosityResult(true, message = when (updated.status) {
            "stopped" -> "Исследование остановлено; запуски отменены, новые проекты и попытки по теме запрещены. Возобновить можно только явной просьбой."
            "deleted" -> "Тема и зависимые материалы отозваны; повторно без вашей явной просьбы она не появится."
            else -> when (updated.ownerTell) {
                "never_proactive" -> "Больше не буду сама рассказывать и включать тему в сводки; отвечу, если спросите сами."
                "limited" -> "Поняла, рассказывать буду реже; изучать в собственном бюджете могу продолжить."
                else -> "Хорошо, отложила рассказ о теме."
            }
        })
    }

    /** Canonical owner-feedback actions shared by every language variant. */
    fun canonicalFeedback(feedback: String): String {
        val raw = feedback.trim().lowercase().replace('ё', 'е')
            .replace(Regex("[^а-яa-z0-9_ ]+"), " ").replace(Regex("\\s+"), " ").trim()
        return when {
            raw in setOf("забудь", "забудь это", "забудь все", "забудь наш разговор", "forget") ||
                raw.startsWith("забудь ") -> "forget"
            raw in setOf("останови", "прекрати", "stop_research", "стоп", "останови исследование", "прекрати исследовать", "прекрати исследовать эту тему", "прекрати это") ||
                raw.startsWith("останови ") || raw.startsWith("прекрати ") || raw.startsWith("перестань ") -> "stop_research"
            raw in setOf("не рассказывай", "больше не рассказывай", "больше_не_рассказывай", "no_tell", "не рассказывай об этом", "больше про это не рассказывай") ||
                raw.contains("больше не рассказывай") || raw.contains("не рассказывай") -> "no_tell"
            raw in setOf("неинтересно", "мне неинтересно", "не интересно", "not_interested") -> "not_interested"
            raw in setOf("позже", "later", "сейчас некогда", "некогда") -> "later"
            raw in setOf("возобнови", "resume", "reopen", "возобнови тему", "возобнови исследование", "возобнови проект") ||
                raw.startsWith("возобнови") -> "resume"
            else -> raw
        }
    }

    // ------------------------------------------------------------ 4.2 sources and cloud boundary

    fun addSource(
        userId: String, topicId: String, type: String, title: String, url: String = "",
        origin: String = "", author: String = "", originalPublishedAt: Long = 0L,
        retrievedAt: Long = now(), retellsSourceId: String? = null, contradictsSourceId: String? = null,
        note: String = "", sourceRef: String = "", now: Long = retrievedAt,
        verified: Boolean = false, httpStatus: Int = 0, contentSha256: String = "",
        evidence: String = "", queryUsed: String = "",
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
        if (textContainsBlocked(topic, title) || textContainsBlocked(topic, note) ||
            textContainsBlocked(topic, evidence) || textContainsBlocked(topic, queryUsed)) {
            return CuriosityResult(false, "private_boundary", "Не сохраняю закрытую деталь в источник.") to null
        }
        val src = ResearchSource(
            id = id("src"), userId = userId, topicId = topicId, type = type, title = title.trim(), url = url.trim(),
            origin = origin.trim(), author = author.trim(), originalPublishedAt = originalPublishedAt,
            retrievedAt = retrievedAt, canonicalSourceId = canonicalId,
            contradictsSourceId = contradictsSourceId, note = note.trim(), sourceRef = sourceRef,
            verified = verified, httpStatus = httpStatus, contentSha256 = contentSha256,
            evidence = evidence.trim(), queryUsed = queryUsed,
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

    private fun scrub(text: String, topic: InterestTopic): String {
        var out = text
        for (term in topic.privateTerms) if (term.isNotBlank()) out = out.replace(term, " ", ignoreCase = true)
        return out.replace(Regex("\\s+"), " ").trim()
    }

    fun cloudSearchQuery(userId: String, topicId: String, intent: String, now: Long = now()): String {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return ""
        if (topic.status == "deleted") return ""
        val cleanIntent = scrub(intent, topic)
        if (cleanIntent.isNotBlank()) return cleanIntent
        // Fallback must also be sanitized: a closed fragment may be inside the topic title or lookup hint.
        val safeHint = scrub(topic.lookupQuery, topic)
        if (safeHint.isNotBlank()) return safeHint
        val safeTitle = scrub(topic.title, topic)
        return if (safeTitle.isBlank()) "" else "публичные источники: $safeTitle"
    }

    fun cloudDigest(userId: String, topicId: String, now: Long = now()): String {
        val state = store.load(userId)
        val topic = state.topics.firstOrNull { it.id == topicId } ?: return ""
        if (topic.status == "deleted") return ""
        val canonical = state.sources.filter { it.topicId == topicId && it.canonicalSourceId == null }
        val lines = mutableListOf<String>()
        for (s in canonical) {
            val line = buildString {
                append(s.title)
                if (s.author.isNotBlank()) append(" — ${s.author}")
                if (s.originalPublishedAt > 0) append(", дата ${Instant.ofEpochMilli(s.originalPublishedAt).toLocalDateSafe()}")
                if (s.url.isNotBlank()) append(", ${s.url}")
                if (s.note.isNotBlank()) append(". ${s.note}")
            }
            val safe = scrub(line, topic)
            val changedByScrub = safe != line.replace(Regex("\\s+"), " ").trim()
            if (!changedByScrub && safe.isNotBlank()) lines += safe
        }
        val title = scrub(topic.title, topic).ifBlank { "Публичные источники" }
        if (lines.isEmpty()) return if (title == "Публичные источники") "" else "$title:\n— публичных материалов нет"
        return "$title:\n" + lines.joinToString("\n") { "— $it" }
    }

    private fun Instant.toLocalDateSafe(): String = toString().take(10)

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
        val affectedTopics = state.topics.filter { it.originSourceRef == sourceRef }.map { it.id }.toSet()
        val affectedProjects = state.projects.filter { p -> p.topicId in affectedTopics || p.attempts.any { sourceRef in it.dataRefs } }.map { it.id }.toSet()
        for (i in state.topics.indices) {
            val t = state.topics[i]
            if (t.id in affectedTopics) {
                state.topics[i] = t.copy(status = "deleted", title = "[удалённая тема]", originNote = "", originSourceRef = "", privateTerms = mutableListOf(), updatedAt = now)
                state.forgottenTopics += norm(t.title)
                changed++
            }
        }
        // Revoke dependent work and every derived copy/result; unrelated jobs remain untouched.
        for (j in state.jobs.indices) {
            if (state.jobs[j].projectId in affectedProjects) {
                state.jobs[j] = state.jobs[j].copy(
                    status = "cancelled", error = "source_excluded", outcome = "",
                    output = "", command = "[redacted]", inputData = emptyList(), updatedAt = now,
                )
                changed++
            }
        }
        state.projects.removeAll { it.id in affectedProjects }
        changed += affectedProjects.size
        val beforeJournal = state.journal.size
        state.journal.removeAll { it.topicId in affectedTopics || it.projectId in affectedProjects || it.refId == sourceRef }
        changed += beforeJournal - state.journal.size
        val removedSources = state.sources.count { it.sourceRef == sourceRef || it.topicId in affectedTopics }
        state.sources.removeAll { it.sourceRef == sourceRef || it.topicId in affectedTopics }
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

    private fun validateLabInputs(state: CuriosityState, projectId: String, command: String, inputData: List<String>): CuriosityResult {
        // Collective policy applies to every call path: no closed detail from any topic may enter lab inputs.
        val terms = state.topics.flatMap { it.privateTerms }.filter { it.isNotBlank() }.distinct()
        val allInputs = listOf(command) + inputData
        if (terms.any { term -> allInputs.any { it.contains(term, ignoreCase = true) } }) {
            return CuriosityResult(false, "private_boundary", "Личная закрытая деталь не передаётся в лабораторию.")
        }
        if (projectId.isNotBlank()) {
            val project = state.projects.firstOrNull { it.id == projectId }
                ?: return CuriosityResult(false, "project_not_found", "Проект задания не найден.")
            if (project.status != "active") return CuriosityResult(false, "project_not_active", "Проект задания не активен (${project.status}).")
            val topic = state.topics.firstOrNull { it.id == project.topicId }
                ?: return CuriosityResult(false, "topic_not_found", "Тема проекта не найдена.")
            if (topic.status != "active") return CuriosityResult(false, "topic_inactive", "Тема остановлена/удалена; задания запрещены до явного возобновления.")
        } else if (state.topics.isNotEmpty()) {
            return CuriosityResult(false, "project_required", "Лабораторное задание должно быть привязано к активному исследовательскому проекту.")
        }
        return CuriosityResult(true)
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
        val policy = validateLabInputs(state, projectId, command, inputData)
        if (!policy.ok) return policy to null
        if (cpu !in 1..c.allowedCpu) return CuriosityResult(false, "cpu_limit", "Запрошено CPU больше выделенного лимита (${c.allowedCpu}).") to null
        if (memoryMb !in 64..c.allowedMemoryMb) return CuriosityResult(false, "memory_limit", "Запрошена память больше лимита (${c.allowedMemoryMb} МБ).") to null
        if (timeoutSec !in 1..c.allowedTimeoutSec) return CuriosityResult(false, "timeout_limit", "Срок больше разрешённого (${c.allowedTimeoutSec} с).") to null
        if (diskMb !in 1..c.allowedDiskMb) return CuriosityResult(false, "disk_limit", "Диск больше лимита (${c.allowedDiskMb} МБ).") to null
        val existing = state.jobs.firstOrNull { it.attemptKey == attemptKey }
        if (existing != null) {
            if (existing.projectId != projectId || (projectId.isNotBlank() && existing.attemptId.isNotBlank() && existing.attemptId != attemptId)) {
                return CuriosityResult(false, "attempt_key_conflict", "Ключ попытки уже принадлежит другому проекту/заданию; перепривязка запрещена.") to null
            }
            return CuriosityResult(true, "Попытка уже учтена один раз; повторный запуск не создаёт дубль.") to existing
        }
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
        // Recheck policy immediately before actual execution as well.
        val policy = validateLabInputs(state, job.projectId, job.command, job.inputData)
        if (!policy.ok) {
            state.jobs[idx] = job.copy(status = "cancelled", error = policy.errorCode, output = "", updatedAt = now)
            save(userId, state, now)
            return policy
        }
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

    /**
     * Called by a freshly created module instance: running jobs last updated before
     * this process/module started cannot still be polled by their original call.
     * They become "result unknown" once; reconcile may later verify an executor result.
     */
    fun recoverStaleRunning(userId: String, createdBefore: Long, now: Long = now()): Int {
        val state = store.load(userId)
        var n = 0
        for (i in state.jobs.indices) {
            val job = state.jobs[i]
            if (job.status == "running" && job.updatedAt < createdBefore) {
                state.jobs[i] = job.copy(status = "unknown", outcome = "unknown", error = "core_restarted", updatedAt = now)
                if (job.projectId.isNotBlank() && job.attemptId.isNotBlank()) {
                    val pIdx = state.projects.indexOfFirst { it.id == job.projectId }
                    if (pIdx >= 0) {
                        val p = state.projects[pIdx]
                        val aIdx = p.attempts.indexOfFirst { it.id == job.attemptId }
                        if (aIdx >= 0 && p.attempts[aIdx].status in setOf("queued", "planned", "running")) {
                            val attempts = p.attempts.toMutableList()
                            attempts[aIdx] = attempts[aIdx].copy(status = "unknown", observation = "результат неизвестен после перезапуска Core", resultAt = now)
                            state.projects[pIdx] = p.copy(attempts = attempts, updatedAt = now)
                        }
                    }
                }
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
        state.jobs[idx] = job.copy(status = "cancelled", error = reason, output = "", outcome = "", updatedAt = now)
        if (job.projectId.isNotBlank() && job.attemptId.isNotBlank()) {
            val pIdx = state.projects.indexOfFirst { it.id == job.projectId }
            if (pIdx >= 0) {
                val p = state.projects[pIdx]
                val aIdx = p.attempts.indexOfFirst { it.id == job.attemptId }
                if (aIdx >= 0) {
                    val attempts = p.attempts.toMutableList()
                    attempts[aIdx] = attempts[aIdx].copy(status = "cancelled", observation = "остановлено владельцем", resultAt = now)
                    state.projects[pIdx] = p.copy(attempts = attempts, updatedAt = now)
                }
            }
        }
        save(userId, state, now)
        return CuriosityResult(true, message = "Задание остановлено; повторно не перезапускается.")
    }

    fun stopAllResearch(userId: String, now: Long = now()): Int {
        val state = store.load(userId)
        var n = 0
        for (i in state.jobs.indices) {
            if (state.jobs[i].status in setOf("queued", "running")) {
                state.jobs[i] = state.jobs[i].copy(status = "cancelled", error = "owner_stop_all", output = "", outcome = "", updatedAt = now)
                n++
            }
        }
        state.config = state.config.copy(researchEnabled = false, executorConnected = false)
        for (p in state.projects.indices) {
            if (state.projects[p].status == "active") {
                val proj = state.projects[p]
                val attempts = proj.attempts.map { a ->
                    if (a.status in setOf("queued", "planned", "running", "unknown")) a.copy(status = "cancelled", resultAt = now) else a
                }.toMutableList()
                state.projects[p] = proj.copy(status = "paused", pauseReason = "owner_stop_all", attempts = attempts, updatedAt = now)
            }
        }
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
        if (topic.status == "stopped") return CuriosityResult(false, "topic_stopped", "Тема остановлена; новые проекты запрещены до явного возобновления.") to null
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
        val topic = state.topics.firstOrNull { it.id == p.topicId }
        if (topic == null || topic.status != "active") {
            return CuriosityResult(false, "topic_inactive", "Тема проекта не активна (${topic?.status ?: "нет"}); новые попытки запрещены.") to null
        }
        if (nextStep.isBlank()) return CuriosityResult(false, "step_required", "Не указан следующий шаг.") to null
        // Check every input path, not only dataRefs: empty dataRefs previously skipped command validation.
        val privateInputs = listOf(command, nextStep, attemptKey) + dataRefs
        if (privateInputs.any { textContainsBlocked(topic, it) }) {
            return CuriosityResult(false, "private_boundary", "Личная закрытая деталь не передаётся в лабораторию.") to null
        }
        val existingAttempt = state.projects.flatMap { proj -> proj.attempts.map { proj to it } }.firstOrNull { it.second.attemptKey == attemptKey }
        val existingJob = state.jobs.firstOrNull { it.attemptKey == attemptKey }
        if (existingAttempt != null || existingJob != null) {
            val ownerProject = existingAttempt?.first?.id ?: existingJob?.projectId
            if (ownerProject != projectId) {
                return CuriosityResult(false, "attempt_key_conflict", "Ключ попытки уже принадлежит другому проекту; перепривязка запрещена.") to null
            }
            return CuriosityResult(true, "Попытка уже запланирована; повтор не создаёт дубль.") to existingAttempt?.second
        }
        val units = maxOf(1, (timeoutSec + 59) / 60 + cpu * 2)
        if (limitUnits <= 0 || units > limitUnits) {
            return CuriosityResult(false, "attempt_limit_exceeded", "Попытке нужно $units ед., но её лимит $limitUnits ед.; запуск отклонён до списания.") to null
        }
        val remainingBudget = state.config.budgetUnits - state.config.usedUnits
        if (units > remainingBudget) {
            return CuriosityResult(false, "budget_exceeded", "Общий бюджет не позволяет попытку: нужно $units ед., осталось $remainingBudget.") to null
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
        if (jIdx >= 0) {
            val savedJob = fresh.jobs[jIdx]
            if (savedJob.projectId.isNotBlank() && savedJob.projectId != projectId) {
                return CuriosityResult(false, "attempt_key_conflict", "Задание уже привязано к другому проекту; перепривязка запрещена.") to null
            }
            fresh.jobs[jIdx] = savedJob.copy(projectId = projectId, attemptId = attemptId)
        }
        addJournal(fresh, userId, fp.topicId, projectId, "check", "Попытка: ${attempt.step}. Сравнение и критерий определены до запуска.", attempt.id, now)
        save(userId, fresh, now)
        return CuriosityResult(true, message = "Попытка запланирована; задание ${job.id} в изолированной среде.") to attempt
    }

    /** Convenience to record a completed synthetic attempt directly (without a lab executor) or after job result. */
    fun recordAttemptOutcome(
        userId: String, projectId: String, attemptId: String, outcome: String, observation: String,
        output: String = "", newHypothesis: String? = null, newSuccessCriteria: String? = null,
        jobId: String? = null, now: Long = now(), newNextStep: String? = null,
    ): CuriosityResult {
        val state = store.load(userId)
        val res = recordAttemptOutcomeInState(state, userId, projectId, attemptId, outcome, observation,
            output, newHypothesis, newSuccessCriteria, jobId, now, newNextStep)
        if (res.ok || res.errorCode == "attempt_cancelled") save(userId, state, now)
        return res
    }

    /** Mutates [state]; caller saves atomically together with any job provenance. */
    private fun recordAttemptOutcomeInState(
        state: CuriosityState, userId: String, projectId: String, attemptId: String, outcome: String,
        observation: String, output: String, newHypothesis: String?, newSuccessCriteria: String?,
        jobId: String?, now: Long, newNextStep: String?,
    ): CuriosityResult {
        val pIdx = state.projects.indexOfFirst { it.id == projectId }
        if (pIdx < 0) return CuriosityResult(false, "project_not_found", "Проект не найден.")
        val p = state.projects[pIdx]
        val aIdx = p.attempts.indexOfFirst { it.id == attemptId || (attemptId.isBlank() && it.attemptKey == jobId) }
        if (aIdx < 0) return CuriosityResult(false, "attempt_not_found", "Попытка не найдена.")
        val attempt = p.attempts[aIdx]
        val terminal = setOf("success", "falsified", "insufficient_data", "execution_failure", "unknown", "cancelled")
        if (attempt.status in terminal && !(attempt.status == "unknown" && outcome in setOf("success", "falsified", "insufficient_data", "execution_failure"))) {
            return CuriosityResult(true, message = "Результат этой попытки уже учтён один раз.")
        }
        if (outcome !in setOf("success", "falsified", "insufficient_data", "execution_failure", "unknown")) {
            return CuriosityResult(false, "bad_outcome", "Неизвестный исход попытки.")
        }
        if (attempt.status == "unknown" && outcome != "unknown") {
            // A verified executor result may resolve an earlier unknown outcome exactly once.
        }
        if (attempt.jobId.isNotBlank() && (jobId == null || jobId == attempt.jobId)) {
            val jIdx = state.jobs.indexOfFirst { it.id == attempt.jobId }
            if (jIdx >= 0) {
                val job = state.jobs[jIdx]
                if (job.status == "cancelled") {
                    val cancelledAttempt = attempt.copy(status = "cancelled", observation = "остановлено владельцем", resultAt = now)
                    val attempts = p.attempts.toMutableList(); attempts[aIdx] = cancelledAttempt
                    state.projects[pIdx] = p.copy(attempts = attempts, updatedAt = now)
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
        if (!newNextStep.isNullOrBlank()) updated = updated.copy(nextStep = newNextStep.trim())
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
        val label = outcomeLabel(outcome)
        val msg = if (outcome == "execution_failure" || outcome == "unknown") "Исход «$label» не считается подтверждением или опровержением; можно возобновить с последней подтверждённой попытки."
        else if (revised) "Результат учтён, гипотеза пересмотрена до версии ${updated.hypothesisVersion}; прежний результат сохранён."
        else "Результат попытки: $label."
        return CuriosityResult(true, message = msg)
    }

    /** Record a literature/verification step without a lab job or budget charge. */
    fun recordLiteratureReview(
        userId: String, projectId: String, step: String, observation: String,
        dataRefs: List<String> = emptyList(), nextStep: String = "", now: Long = now(),
    ): Pair<CuriosityResult, ResearchAttempt?> {
        val state = store.load(userId)
        val pIdx = state.projects.indexOfFirst { it.id == projectId }
        if (pIdx < 0) return CuriosityResult(false, "project_not_found", "Проект не найден.") to null
        val p = state.projects[pIdx]
        if (p.status != "active") return CuriosityResult(false, "project_not_active", "Проект не активен (${p.status}).") to null
        if (step.isBlank() || observation.isBlank()) return CuriosityResult(false, "args_required", "Нужны шаг и наблюдение.") to null
        val attempt = ResearchAttempt(
            id = id("att"), projectId = projectId, step = step.trim(), dataRefs = dataRefs,
            limitUnits = 0, attemptKey = "lit_" + id("k"), status = "insufficient_data",
            observation = observation.trim(), output = dataRefs.joinToString(","), resultAt = now, createdAt = now,
        )
        val updated = p.copy(
            attempts = (p.attempts + attempt).toMutableList(),
            nextStep = nextStep.trim().ifBlank { p.nextStep },
            updatedAt = now,
        )
        state.projects[pIdx] = updated
        addJournal(state, userId, p.topicId, projectId, "literature", "Литературный шаг: ${step.trim()}. ${observation.trim()}", attempt.id, now)
        addJournal(state, userId, p.topicId, projectId, "result", "Литературный обзор: недостаточно данных для проверки гипотезы; найдено и сверено источников: ${dataRefs.size}${if (dataRefs.isNotEmpty()) " (${dataRefs.joinToString(", ")})" else ""}.", attempt.id, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Литературный шаг записан; гипотеза пока не подтверждена и не опровергнута.") to attempt
    }

    // ------------------------------------------------------------ real executor integration

    fun saveExecutorConnection(
        userId: String, url: String, token: String, certPin: String, backend: String,
        now: Long = now(),
    ): CuriosityResult {
        val state = store.load(userId)
        val c = state.config
        val cleanUrl = url.trim().trimEnd('/')
        if (!cleanUrl.startsWith("https://") || token.isBlank() || !certPin.trim().matches(Regex("[0-9a-fA-F:]{64,95}"))) {
            return CuriosityResult(false, "bad_executor_config", "Нужны HTTPS-адрес, токен и SHA-256 отпечаток сертификата исполнителя.")
        }
        state.config = c.copy(
            executorConnected = true, executorSimulated = false,
            executorUrl = cleanUrl, executorToken = token.trim(), executorCertSha256 = certPin.trim().lowercase(),
            executorBackend = backend.trim().ifBlank { "docker" },
            allowedCpu = minOf(c.allowedCpu, 1), allowedMemoryMb = minOf(c.allowedMemoryMb, 256),
            allowedTimeoutSec = minOf(c.allowedTimeoutSec, 30), allowedDiskMb = minOf(c.allowedDiskMb, 32),
            networkAllowed = false, hostFsAllowed = false, backgroundAutonomous = false,
        )
        save(userId, state, now)
        return CuriosityResult(true, "Домашний исполнитель подключён: ${state.config.executorBackend}, лимиты 1 CPU / 256 МБ / 32 МБ / 30 с; сеть и рабочие каталоги задания запрещены.")
    }

    fun clearExecutorConnection(userId: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        state.config = state.config.copy(
            executorConnected = false, executorSimulated = true, executorUrl = "", executorToken = "",
            executorCertSha256 = "", executorBackend = "",
        )
        save(userId, state, now)
        return CuriosityResult(true, "Подключение исполнителя удалено; незавершённые результаты остаются неизвестными.")
    }

    fun markJobUnknown(userId: String, jobId: String, reason: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.")
        val job = state.jobs[idx]
        if (job.status == "done" || job.status == "failed" || job.status == "cancelled") {
            return CuriosityResult(true, "Задание уже завершено; статус не меняю.")
        }
        state.jobs[idx] = job.copy(status = "unknown", outcome = "unknown", error = reason.take(120), output = "", updatedAt = now)
        if (job.projectId.isNotBlank() && job.attemptId.isNotBlank()) {
            val pIdx = state.projects.indexOfFirst { it.id == job.projectId }
            if (pIdx >= 0) {
                val p = state.projects[pIdx]
                val aIdx = p.attempts.indexOfFirst { it.id == job.attemptId }
                if (aIdx >= 0 && p.attempts[aIdx].status in setOf("queued", "planned", "running")) {
                    val attempts = p.attempts.toMutableList()
                    attempts[aIdx] = attempts[aIdx].copy(status = "unknown", observation = "результат неизвестен: ${reason.take(80)}", resultAt = now)
                    state.projects[pIdx] = p.copy(attempts = attempts, updatedAt = now)
                }
            }
        }
        save(userId, state, now)
        return CuriosityResult(true, "Результат задания неизвестен; повторный запуск не выполняется, бюджет не списывается повторно.")
    }

    fun recordExecutorAccepted(
        userId: String, jobId: String, fingerprint: String, scriptSha: String, inputSha: String,
        isolation: String, now: Long = now(),
    ): CuriosityResult {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.")
        val job = state.jobs[idx]
        state.jobs[idx] = job.copy(
            status = "running", requestFingerprint = fingerprint.take(128), scriptSha256 = scriptSha.take(128),
            inputSha256 = inputSha.take(128), isolation = isolation.take(32), updatedAt = now,
        )
        save(userId, state, now)
        return CuriosityResult(true, "Задание принято исполнителем.")
    }

    fun recordExecutorResult(
        userId: String, jobId: String, outcome: String, observation: String, output: String,
        scriptSha: String, inputSha: String, resultSha: String, fingerprint: String, isolation: String,
        elapsedSec: Double, newHypothesis: String? = null, newSuccessCriteria: String? = null,
        nextStep: String? = null, now: Long = now(),
    ): Pair<CuriosityResult, ResearchProject?> {
        val state = store.load(userId)
        val idx = state.jobs.indexOfFirst { it.id == jobId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Задание не найдено.") to null
        val job = state.jobs[idx]
        if (job.status == "cancelled") return CuriosityResult(false, "attempt_cancelled", "Задание отменено; результат не засчитывается.") to null
        if (outcome !in setOf("success", "falsified", "insufficient_data", "execution_failure", "unknown")) {
            return CuriosityResult(false, "bad_outcome", "Неизвестный исход опыта.") to null
        }
        val linkedProject = state.projects.firstOrNull { it.id == job.projectId }
        val linkedAttempt = linkedProject?.attempts?.firstOrNull { it.id == job.attemptId }
        val attemptTerminal = linkedAttempt == null ||
            linkedAttempt.status in setOf("success", "falsified", "insufficient_data", "execution_failure", "cancelled") ||
            (outcome == "unknown" && linkedAttempt.status == "unknown")
        if (job.status in setOf("done", "failed") && job.outcome == outcome && attemptTerminal) {
            return CuriosityResult(true, "Результат этого задания уже учтён один раз.") to linkedProject
        }
        // Bind accepted provenance before recording; changed hashes for the same job are a conflict.
        if (job.requestFingerprint.isNotBlank() && fingerprint.isNotBlank() && job.requestFingerprint != fingerprint) {
            return CuriosityResult(false, "fingerprint_mismatch", "Отпечаток результата не совпадает с принятым заданием.") to null
        }
        if (job.scriptSha256.isNotBlank() && scriptSha.isNotBlank() && job.scriptSha256 != scriptSha) {
            return CuriosityResult(false, "provenance_mismatch", "SHA-256 скрипта не совпадает с принятым заданием.") to null
        }
        if (job.inputSha256.isNotBlank() && inputSha.isNotBlank() && job.inputSha256 != inputSha) {
            return CuriosityResult(false, "provenance_mismatch", "SHA-256 входа не совпадает с принятым заданием.") to null
        }
        val status = if (outcome == "execution_failure") "failed" else if (outcome == "unknown") "unknown" else "done"
        state.jobs[idx] = job.copy(
            status = status, outcome = outcome, output = output.take(4000),
            scriptSha256 = scriptSha.take(128).ifBlank { job.scriptSha256 },
            inputSha256 = inputSha.take(128).ifBlank { job.inputSha256 },
            resultSha256 = resultSha.take(128), requestFingerprint = fingerprint.take(128).ifBlank { job.requestFingerprint },
            isolation = isolation.take(32), elapsedSec = elapsedSec, updatedAt = now,
        )
        if (job.projectId.isBlank() || job.attemptId.isBlank()) {
            save(userId, state, now)
            return CuriosityResult(true, "Результат задания сохранён: $outcome.") to null
        }
        // Apply job provenance and the scientific attempt/hypothesis update in ONE store save,
        // so a crash cannot leave a done job with a queued attempt and unrevised hypothesis.
        val res = recordAttemptOutcomeInState(state, userId, job.projectId, job.attemptId, outcome, observation,
            output, newHypothesis, newSuccessCriteria, jobId, now, nextStep)
        if (res.ok || res.errorCode == "attempt_cancelled") save(userId, state, now)
        val project = state.projects.firstOrNull { it.id == job.projectId }
        return res to project
    }

    /** Build the exact payload for a diary note + optional initiative, if ownership allows telling. */
    fun sharePayload(userId: String, projectId: String, now: Long = now()): Map<String, String>? {
        val text = shouldShareUpdate(userId, projectId, now) ?: return null
        val state = store.load(userId)
        val p = state.projects.firstOrNull { it.id == projectId } ?: return null
        val topic = state.topics.firstOrNull { it.id == p.topicId } ?: return null
        if (!canTellOwner(topic, now)) return null
        val confirmed = p.attempts.lastOrNull { it.status in setOf("success", "falsified", "insufficient_data") } ?: return null
        val sourceRef = "curiosity:${topic.id}"
        val topicLine = when (confirmed.status) {
            "success" -> "Подтверждено по вопросу «${p.question}»: ${confirmed.observation.ifBlank { confirmed.step }}"
            "falsified" -> "Компромисс/опровержение по вопросу «${p.question}»: ${confirmed.observation.ifBlank { confirmed.step }}"
            else -> "Литературный обзор по вопросу «${p.question}»: ${confirmed.observation.ifBlank { confirmed.step }}"
        }
        return mapOf(
            "text" to text,
            "diaryTitle" to "Исследование: ${p.question}".take(160),
            "diaryContent" to text.take(3500),
            "sourceRef" to sourceRef,
            "dedupKey" to "$sourceRef:${p.id}:${confirmed.id}",
            "initiativeTopic" to topicLine.take(180),
            "initiativeReason" to text.take(500),
            "priority" to topic.tellPriority.coerceIn(1, 5).toString(),
            "attemptId" to confirmed.id,
            "topicId" to topic.id,
        )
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
            lines += "— [${p.id}] «${p.question}» [${p.status}; гипотеза v${p.hypothesisVersion}; попыток ${p.attempts.size}; тема: ${topic?.title ?: "—"}${if (p.pauseReason.isNotBlank()) "; пауза: ${p.pauseReason}" else ""}]"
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
                             improvements: List<String>, regressions: List<String>, limitations: List<String>, comparison: String,
                             testReportSha: String, artifactSha: String): String =
        hash(listOf(kind, title, targetVersion, baselineVersion, summary, tests.joinToString("|"), permissions.joinToString("|"),
            rollbackPlan, artifactRef, improvements.joinToString("|"), regressions.joinToString("|"), limitations.joinToString("|"), comparison,
            testReportSha, artifactSha).joinToString("::"))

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
        val missing = mutableListOf<String>()
        for (key in (baselineMetrics.keys + candidateMetrics.keys).sorted()) {
            val b = baselineMetrics[key]
            val c = candidateMetrics[key]
            if (b == null || c == null) {
                // Missing measurement is not zero; do not classify it as an improvement/regression.
                missing += key
                continue
            }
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
        val comparable = missing.isEmpty() && baselineMetrics.isNotEmpty() && candidateMetrics.isNotEmpty()
        val tradeoff = when {
            !comparable -> "Сравнение невозможно: ${if (missing.isNotEmpty()) "отсутствуют метрики ${missing.joinToString(", ")}" else "нет измерений у одной из сборок"}; отсутствующие значения не считаются нулём."
            improvements.isNotEmpty() && regressions.isNotEmpty() -> "Есть компромисс: ${improvements.joinToString("; ")}; но ${regressions.joinToString("; ")}. Оба результата показаны владельцу; проверка на телефоне ещё предстоит."
            improvements.isNotEmpty() -> "Улучшение: ${improvements.joinToString("; ")}; ограничения: см. отчёт. Проверка на телефоне ещё предстоит."
            regressions.isNotEmpty() -> "Ухудшение: ${regressions.joinToString("; ")}."
            else -> "Различий в метриках нет."
        }
        return BuildComparison(baselineLabel, candidateLabel, deltas, improvements, regressions, tradeoff,
            phoneChecksPending = true, missingMetrics = missing, comparable = comparable)
    }

    private fun fileSha256(file: File): String? = try {
        if (!file.isFile || file.length() <= 0) null
        else MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) { null }

    private fun validateArtifact(kind: String, file: File): Pair<String?, String> {
        if (!file.isFile) return null to "artifact_missing"
        if (file.length() <= 0) return null to "artifact_empty"
        if (kind == "core") {
            if (!file.name.endsWith(".zip")) return null to "artifact_not_zip"
            val ok = try {
                ZipFile(file).use { zip ->
                    val manifestEntry = zip.getEntry("build-manifest.json") ?: return null to "build_manifest_missing"
                    val binary = listOf("core.apk", "app-debug.apk", "core.jar", "classes.dex").mapNotNull { zip.getEntry(it) }.firstOrNull()
                        ?: return null to "artifact_binary_missing"
                    val manifestRaw = zip.getInputStream(manifestEntry).use { String(it.readBytes(), Charsets.UTF_8) }
                    val obj = runCatching { Json.parseToJsonElement(manifestRaw).jsonObject }.getOrNull()
                        ?: return null to "build_manifest_invalid"
                    if (obj["kind"]?.jsonPrimitive?.content != "core") return null to "build_kind_mismatch"
                    if (obj["sourceCommit"]?.jsonPrimitive?.content.isNullOrBlank()) return null to "build_source_missing"
                    if (obj["version"]?.jsonPrimitive?.content.isNullOrBlank()) return null to "build_version_missing"
                    if (obj["modulesCompatible"]?.jsonPrimitive?.content != "true") return null to "modules_not_compatible"
                    val binarySha = MessageDigest.getInstance("SHA-256").digest(zip.getInputStream(binary).use { it.readBytes() })
                        .joinToString("") { "%02x".format(it) }
                    if (obj["artifactSha256"]?.jsonPrimitive?.content != binarySha) return null to "build_binary_hash_mismatch"
                    true
                }
            } catch (_: Throwable) { false }
            if (!ok) return null to "artifact_invalid_core"
        }
        if (kind == "module") {
            if (!file.name.endsWith(".zip")) return null to "artifact_not_zip"
            val ok = try {
                ZipFile(file).use { zip ->
                    val manifest = zip.getEntry("manifest.json") ?: return null to "artifact_manifest_missing"
                    val dex = zip.getEntry("classes.dex") ?: return null to "artifact_dex_missing"
                    val manifestObj = zip.getInputStream(manifest).use { String(it.readBytes(), Charsets.UTF_8) }
                    val dexBytes = zip.getInputStream(dex).use { it.readBytes() }
                    val parsed = runCatching { Json.parseToJsonElement(manifestObj).jsonObject }.getOrNull()
                    parsed != null && parsed["id"]?.jsonPrimitive?.content?.isNotBlank() == true &&
                        parsed["version"]?.jsonPrimitive?.content?.isNotBlank() == true &&
                        dexBytes.size > 4 && String(dexBytes, 0, 4, Charsets.US_ASCII).startsWith("dex")
                }
            } catch (_: Throwable) { false }
            if (!ok) return null to "artifact_invalid_module"
        }
        val sha = fileSha256(file) ?: return null to "artifact_unreadable"
        return sha to ""
    }

    private fun validateTestReport(file: File, artifactSha: String): Pair<String?, String> {
        if (!file.isFile) return null to "test_report_missing"
        val raw = try { file.readText(Charsets.UTF_8) } catch (_: Throwable) { return null to "test_report_unreadable" }
        val obj = try { Json.parseToJsonElement(raw).jsonObject } catch (_: Throwable) { return null to "test_report_invalid_json" }
        val passed = obj["passed"]?.jsonPrimitive?.intOrNull
        val failed = obj["failed"]?.jsonPrimitive?.intOrNull
        if (passed == null || failed == null || passed <= 0 || failed != 0) return null to "test_results_not_passed"
        val bound = obj["artifactSha256"]?.jsonPrimitive?.content
        if (bound != artifactSha) return null to "test_report_not_bound_to_artifact"
        return fileSha256(file) to ""
    }

    fun createProposal(
        userId: String, kind: String, title: String, targetVersion: String, baselineVersion: String,
        changeSummary: String, tests: List<String>, improvements: List<String> = emptyList(),
        regressions: List<String> = emptyList(), limitations: List<String> = emptyList(),
        permissions: List<String> = emptyList(), rollbackPlan: String, artifactRef: String,
        sourceRef: String = "", comparison: BuildComparison? = null, testReportPath: String = "", now: Long = now(),
    ): Pair<CuriosityResult, UpdateProposal?> {
        if (kind !in setOf("module", "core")) return CuriosityResult(false, "bad_kind", "Тип обновления: module или core.") to null
        if (title.isBlank() || changeSummary.isBlank() || tests.isEmpty() || rollbackPlan.isBlank() || artifactRef.isBlank() || testReportPath.isBlank()) {
            return CuriosityResult(false, "args_required", "Нужны описание, тесты, протокол тестов, план возврата и файл артефакта.") to null
        }
        val artifactFile = File(artifactRef.trim())
        val (artifactSha, artifactError) = validateArtifact(kind, artifactFile)
        if (artifactSha == null) return CuriosityResult(false, artifactError, "Файл артефакта отсутствует или не соответствует составу сборки.") to null
        val reportFile = File(testReportPath.trim())
        val (reportSha, reportError) = validateTestReport(reportFile, artifactSha!!)
        if (reportSha == null) return CuriosityResult(false, reportError, "Протокол тестов отсутствует, не привязан к SHA-256 артефакта или содержит ошибки.") to null
        val composition = if (artifactFile.name.endsWith(".zip")) {
            runCatching { ZipFile(artifactFile).use { z -> z.entries().toList().map { it.name } } }.getOrDefault(emptyList())
        } else listOf("file:${artifactFile.name}:${artifactFile.length()}")
        val state = store.load(userId)
        val comparisonJson = comparison?.let { "${it.baselineLabel} -> ${it.candidateLabel}; ${it.tradeoff}; comparable=${it.comparable}; missing=${it.missingMetrics.joinToString(",")}" }.orEmpty()
        val h = proposalHash(kind, title.trim(), targetVersion.trim(), baselineVersion.trim(), changeSummary.trim(), tests, permissions,
            rollbackPlan.trim(), artifactRef.trim(), improvements, regressions, limitations, comparisonJson, reportSha, artifactSha)
        // artifactSha is non-null after validation; keep the smart value explicit for the constructor.
        val proposal = UpdateProposal(
            id = id("prp"), userId = userId, kind = kind, title = title.trim(), targetVersion = targetVersion.trim(),
            baselineVersion = baselineVersion.trim(), changeSummary = changeSummary.trim(), tests = tests,
            improvements = improvements, regressions = regressions, limitations = limitations,
            permissions = permissions, rollbackPlan = rollbackPlan.trim(), artifactRef = artifactRef.trim(),
            sourceRef = sourceRef, comparisonJson = comparisonJson, testReportPath = testReportPath.trim(),
            testReportSha256 = reportSha, artifactSha256 = artifactSha, artifactComposition = composition,
            contentHash = h, status = "ready_for_owner", createdAt = now, updatedAt = now,
        )
        state.proposals += proposal
        addJournal(state, userId, "", "", "idea", "Подготовлено предложение обновления (${kind}): ${proposal.title}. Только для проверки владельцем; лаборатория не устанавливает.", proposal.id, now)
        save(userId, state, now)
        return CuriosityResult(true, message = "Предложение готово к просмотру владельцем: ${proposal.title}; проверены файл и протокол тестов, установка не выполнялась.") to proposal
    }

    private fun liveFilesMatch(p: UpdateProposal): Boolean {
        val artifactSha = fileSha256(File(p.artifactRef)) ?: return false
        if (artifactSha != p.artifactSha256) return false
        val reportSha = fileSha256(File(p.testReportPath)) ?: return false
        return reportSha == p.testReportSha256
    }

    private fun revokeIfChanged(state: CuriosityState, idx: Int, now: Long): Boolean {
        val p = state.proposals[idx]
        if (p.status in setOf("ready_for_owner", "rejected", "changes_requested")) return false
        if (liveFilesMatch(p)) return false
        state.proposals[idx] = p.copy(status = "changes_requested", ownerApprovedHash = "", viewedContentHash = "", revision = p.revision + 1, updatedAt = now)
        return true
    }

    fun proposals(userId: String): List<UpdateProposal> {
        val state = store.load(userId)
        var changed = false
        for (i in state.proposals.indices) if (revokeIfChanged(state, i, now())) changed = true
        if (changed) save(userId, state, now())
        return state.proposals
    }

    fun verifyProposal(userId: String, proposalId: String, now: Long = now()): CuriosityResult {
        val state = store.load(userId)
        val idx = state.proposals.indexOfFirst { it.id == proposalId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Предложение не найдено.")
        val p = state.proposals[idx]
        if (!liveFilesMatch(p)) {
            val revoked = revokeIfChanged(state, idx, now)
            if (revoked) save(userId, state, now)
            return CuriosityResult(false, "artifact_changed",
                "Файл артефакта или протокол тестов изменён/отсутствует по прежнему пути; согласие отозвано, требуется новое предложение.")
        }
        return CuriosityResult(true, "Артефакт ${p.artifactSha256.take(12)} и протокол тестов ${p.testReportSha256.take(12)} соответствуют сохранённому составу (${p.artifactComposition.joinToString(", ")}).")
    }

    fun ownerDecision(userId: String, proposalId: String, decision: String, expectedContentHash: String = "", now: Long = now(), ownerConfirmed: Boolean = false): CuriosityResult {
        val state = store.load(userId)
        val idx = state.proposals.indexOfFirst { it.id == proposalId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Предложение не найдено.")
        val p = state.proposals[idx]
        if (p.status in setOf("rejected", "changes_requested")) return CuriosityResult(false, "already_closed", "Решение по предложению уже принято или требуется новое предложение.")
        if (!liveFilesMatch(p)) {
            val revoked = revokeIfChanged(state, idx, now)
            if (revoked) save(userId, state, now)
            return CuriosityResult(false, "artifact_changed", "Файл артефакта или протокол тестов изменён/отсутствует по прежнему пути; согласие отозвано.")
        }
        val updated = when (decision.lowercase()) {
            "view", "покажи" -> p.copy(status = "viewed", viewedContentHash = p.contentHash, updatedAt = now)
            "revise", "доработай" -> p.copy(status = "changes_requested", updatedAt = now)
            "reject", "отклоняю" -> p.copy(status = "rejected", ownerApprovedHash = "", updatedAt = now)
            "approve", "установить_согласовано" -> {
                if (!ownerConfirmed) {
                    return CuriosityResult(false, "owner_confirmation_required", "Решение об установке принимает только владелец через подтверждение в интерфейсе Core; модель и лаборатория не вправе одобрять за него.")
                }
                if (p.status != "viewed" || p.viewedContentHash != p.contentHash) {
                    return CuriosityResult(false, "not_viewed", "Сначала покажите точный состав предложения владельцу; согласие без просмотра не принимается.")
                }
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
            "approved_not_installed" -> "Согласие на установку точной версии ${p.targetVersion} (${p.contentHash.take(12)}) записано только для этой версии; артефакт ${p.artifactSha256.take(12)} и тесты ${p.testReportSha256.take(12)} проверены. Установка выполняется владельцем штатным способом; лаборатория ничего не устанавливает."
            "viewed" -> "Материалы открыты: артефакт ${p.artifactRef} (${p.artifactComposition.joinToString(", ")}), протокол тестов ${p.testReportPath}, права ${p.permissions.ifEmpty { listOf("без дополнительных") }}, план возврата: ${p.rollbackPlan}. Просмотр не разрешает установку."
            "changes_requested" -> "Отправлено на доработку; изменённый вариант нужно показать заново."
            "rejected" -> "Предложение отклонено; рабочая версия не менялась."
            else -> "Решение записано."
        }
        return CuriosityResult(true, message = msg)
    }

    fun modifyProposal(
        userId: String, proposalId: String, changeSummary: String?, tests: List<String>? = null,
        artifactRef: String? = null, testReportPath: String? = null, now: Long = now(),
    ): CuriosityResult {
        val state = store.load(userId)
        val idx = state.proposals.indexOfFirst { it.id == proposalId }
        if (idx < 0) return CuriosityResult(false, "not_found", "Предложение не найдено.")
        val old = state.proposals[idx]
        val newSummary = changeSummary?.trim()?.takeIf { it.isNotBlank() } ?: old.changeSummary
        val newTests = tests ?: old.tests
        val newArtifact = artifactRef?.trim()?.takeIf { it.isNotBlank() } ?: old.artifactRef
        val newReport = testReportPath?.trim()?.takeIf { it.isNotBlank() } ?: old.testReportPath
        val artifactFile = File(newArtifact)
        val (artifactSha, artifactError) = validateArtifact(old.kind, artifactFile)
        if (artifactSha == null) return CuriosityResult(false, artifactError, "Файл артефакта отсутствует или не соответствует составу сборки.")
        val reportFile = File(newReport)
        val (reportSha, reportError) = validateTestReport(reportFile, artifactSha!!)
        if (reportSha == null) return CuriosityResult(false, reportError, "Протокол тестов отсутствует или не привязан к SHA-256 артефакта.")
        val composition = if (artifactFile.name.endsWith(".zip")) {
            runCatching { ZipFile(artifactFile).use { z -> z.entries().toList().map { it.name } } }.getOrDefault(emptyList())
        } else listOf("file:${artifactFile.name}:${artifactFile.length()}")
        val h = proposalHash(old.kind, old.title, old.targetVersion, old.baselineVersion, newSummary, newTests, old.permissions,
            old.rollbackPlan, newArtifact, old.improvements, old.regressions, old.limitations, old.comparisonJson, reportSha, artifactSha)
        val updated = old.copy(
            changeSummary = newSummary, tests = newTests, artifactRef = newArtifact, testReportPath = newReport,
            testReportSha256 = reportSha, artifactSha256 = artifactSha, artifactComposition = composition,
            contentHash = h, status = "ready_for_owner", ownerApprovedHash = "", viewedContentHash = "",
            revision = old.revision + 1, updatedAt = now,
        )
        state.proposals[idx] = updated
        save(userId, state, now)
        return CuriosityResult(true, message = "Предложение изменено (ревизия ${updated.revision}); файлы и тесты проверены заново, прежнее согласие и просмотр сброшены, требуется новое решение владельца.")
    }

    fun installByLab(userId: String, proposalId: String): CuriosityResult {
        // The laboratory has no installation/publishing path by design.
        verifyProposal(userId, proposalId)
        return CuriosityResult(false, "owner_manual_install_required", "Лаборатория не публикует и не устанавливает обновления; решение и установка принадлежат владельцу штатным способом.")
    }

    fun workingVersions(userId: String): Map<String, String> {
        val state = store.load(userId)
        return mapOf("core" to state.workingCoreVersion) + state.workingModules
    }

    /** Reflect the actually installed Core version observed from the host package. */
    fun syncWorkingCoreVersion(userId: String, version: String, now: Long = now()) {
        if (version.isBlank()) return
        val state = store.load(userId)
        if (state.workingCoreVersion != version) {
            state.workingCoreVersion = version
            save(userId, state, now)
        }
    }
}
