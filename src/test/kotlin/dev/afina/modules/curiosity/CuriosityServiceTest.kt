package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CuriosityServiceTest {
    @get:Rule val tmp = TemporaryFolder()
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()
        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
    }

    private var now = 1_800_000_000_000L
    private fun svc(store: CuriosityStore = MemoryStore()) = CuriosityService(store, clock = { now })
    private fun day(n: Int) = now + n * 24 * 3600_000L

    private fun moduleArtifact(name: String = "artifact.zip"): File {
        val f = File(tmp.root, name)
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("""{"id":"experiments","version":"0.1.0"}""".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("classes.dex")); z.write("dex\n035\u0000".toByteArray()); z.closeEntry()
        }
        return f
    }

    private fun coreArtifact(name: String = "core.zip"): File {
        val f = File(tmp.root, name)
        f.writeBytes("synthetic-core-build-0.7.31".toByteArray())
        return f
    }

    private fun report(name: String = "report.json", passed: Int = 3, failed: Int = 0): File {
        val f = File(tmp.root, name)
        f.writeText("""{"passed":$passed,"failed":$failed}""")
        return f
    }

    @Test fun stage41_ownInterestOriginAndOwnerBoundariesDiffer() {
        val store = MemoryStore(); val s = svc(store)
        val (r, free) = s.createTopic("u", "Как птицы учатся петь", "free_choice", "свободный выбор из смежной области", now = now)
        assertTrue(r.ok)
        assertNotNull(free)
        assertTrue(r.message.contains("собственный интерес"))
        assertFalse(r.message.contains("владелец"))
        val (_, ownerQ) = s.createTopic("u", "Паузы в речи", "owner_open_question", "владелец спрашивал про перебивания", now = now)
        assertTrue(ownerQ!!.originNote.contains("владелец"))
        // Indifference lowers telling priority but keeps own research possible.
        assertTrue(s.ownerFeedback("u", free!!.id, "not_interested", now = now).ok)
        assertEquals("limited", s.topic("u", free.id)!!.ownerTell)
        assertEquals("active", s.topic("u", free.id)!!.status)
        assertTrue(s.canTellOwner(s.topic("u", free.id)!!, now))
        // Ban on telling stops initiatives/summaries while the topic may still be studied.
        assertTrue(s.ownerFeedback("u", free.id, "no_tell", now = now).ok)
        assertEquals("never_proactive", s.topic("u", free.id)!!.ownerTell)
        assertFalse(s.canTellOwner(s.topic("u", free.id)!!, now))
        // Stop research stops projects/runs and forbids automatic resume under the same topic.
        val (_, p) = s.createProject("u", ownerQ.id, "Можно ли не перебивать?", "меньше обрывов", "дольше ждать", "меньше обрывов", "если задержка мешает", now = now)
        assertTrue(s.ownerFeedback("u", ownerQ.id, "stop_research", now = now).ok)
        assertEquals("stopped", s.topic("u", ownerQ.id)!!.status)
        assertEquals("stopped", s.project("u", p!!.id)!!.status)
        assertFalse(s.resumeProject("u", p.id).ok)
        // Explicit resume works for a stopped topic only.
        assertTrue(s.ownerFeedback("u", ownerQ.id, "resume", now = now).ok)
        assertEquals("active", s.topic("u", ownerQ.id)!!.status)
        // Forget removes topic, sources, proposals and blocks recreation without explicit request.
        s.addSource("u", ownerQ.id, "publication", "Статья", url = "https://example.test/a", originalPublishedAt = now, now = now)
        val (r2, forgotten) = s.createTopic("u", "Удаляемая тема", "conversation", "из беседы", now = now)
        assertTrue(r2.ok)
        s.addSource("u", forgotten!!.id, "publication", "Материал", url = "https://example.test/b", originalPublishedAt = now, now = now)
        assertTrue(s.ownerFeedback("u", forgotten.id, "forget", now = now).ok)
        assertEquals("deleted", s.topic("u", forgotten.id)!!.status)
        assertEquals(0, store.load("u").sources.count { it.topicId == forgotten.id })
        val (blocked, _) = s.createTopic("u", "Удаляемая тема", "free_choice", "", now = now)
        assertFalse(blocked.ok)
        assertEquals("topic_forgotten", blocked.errorCode)
        val (explicit, _) = s.createTopic("u", "Удаляемая тема", "free_choice", "владелец сам попросил", now = now, explicitOwnerRequest = true)
        assertTrue(explicit.ok)
    }

    @Test fun stage42_sourcesRetellingsContradictionAndCloudBoundary() {
        val store = MemoryStore(); val s = svc(store)
        val (_, topic) = s.createTopic("u", "Скорость локальной модели", "adjacent", "открытый вопрос", now = now)
        val tid = topic!!.id
        val (_, original) = s.addSource("u", tid, "publication", "Оригинальная статья", "https://journal.test/paper",
            author = "Иванов", originalPublishedAt = day(-30), retrievedAt = now, note = "Синтетическая публикация", now = now)
        val (r1, retell1) = s.addSource("u", tid, "retelling", "Пересказ 1", "https://blog.test/1", originalPublishedAt = day(-10), retrievedAt = now, retellsSourceId = original!!.id, now = now)
        val (r2, retell2) = s.addSource("u", tid, "summary", "Сводка 2", "https://news.test/2", originalPublishedAt = day(-5), retrievedAt = now, retellsSourceId = original.id, now = now)
        val (r3, contra) = s.addSource("u", tid, "contradicting_publication", "Противоречащая публикация", "https://journal.test/other",
            originalPublishedAt = day(-2), retrievedAt = now, contradictsSourceId = original.id, now = now)
        assertTrue(r1.ok && r2.ok && r3.ok)
        val opened = s.openSource("u", retell1!!.id)!!
        assertEquals(original.id, opened["id"])
        assertEquals("https://journal.test/paper", opened["url"])
        assertEquals(day(-30), opened["publishedAt"])
        assertEquals(2, (opened["retellings"] as List<*>).size)
        val contraList = opened["contradictions"] as List<*>
        assertTrue(contraList.isNotEmpty())
        // Two retellings are not two independent originals.
        val state = store.load("u")
        assertEquals(2, state.sources.count { it.topicId == tid && it.canonicalSourceId == null })
        // Closed memory detail never enters cloud query or digest.
        val secret = "ЗАКРЫТАЯ-ДЕТАЛЬ-42"
        assertTrue(s.addPrivateBoundary("u", tid, secret, now).ok)
        val q = s.cloudSearchQuery("u", tid, "Скорость модели $secret для телефона", now)
        assertFalse(q.contains(secret))
        assertTrue(q.contains("Скорость"))
        val (_, leakedAttempt) = s.addSource("u", tid, "publication", "Заметка $secret", "https://x.test/leak", note = "упоминает $secret", now = now)
        assertFalse(leakedAttempt != null)
        val digest = s.cloudDigest("u", tid, now)
        assertFalse(digest.contains(secret))
        assertTrue(digest.contains("Оригинальная статья"))
        assertTrue(digest.contains("Противоречащая публикация"))
        // Memory exclusion removes dependent topic/sources/proposals.
        val (_, memTopic) = s.createTopic("u", "Тема из разговора", "conversation", "секрет", originSourceRef = "conv:secret", now = now)
        s.addSource("u", memTopic!!.id, "publication", "Из разговора", sourceRef = "conv:secret", now = now)
        val memArt = moduleArtifact("mem.zip"); val memRep = report("mem.json")
        s.createProposal("u", "module", "Из разговора", "1.0.0", "0.1.0", "изм", listOf("тест"),
            rollbackPlan = "план", artifactRef = memArt.absolutePath, sourceRef = "conv:secret",
            testReportPath = memRep.absolutePath, now = now)
        val removed = s.applyMemoryExclusion("u", "conv:secret", now)
        assertTrue(removed >= 2)
        assertEquals("deleted", s.topic("u", memTopic.id)!!.status)
        assertTrue(store.load("u").sources.none { it.sourceRef == "conv:secret" })
        assertTrue(store.load("u").proposals.none { it.sourceRef == "conv:secret" })
    }

    @Test fun stage43_isolatedLabBoundsBudgetConnectionLossRestartAndStop() {
        val store = MemoryStore(); var s = svc(store)
        // Defaults: research off, autonomous background off, no network/host access.
        val cfg = s.labConfig("u")
        assertFalse(cfg.researchEnabled); assertFalse(cfg.backgroundAutonomous); assertFalse(cfg.networkAllowed); assertFalse(cfg.hostFsAllowed)
        val (disabled, _) = s.submitLabJob("u", attemptKey = "k0", command = "python bench.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64)
        assertFalse(disabled.ok); assertEquals("research_disabled", disabled.errorCode)
        assertTrue(s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 256, budgetUnits = 10, networkAllowed = true, hostFsAllowed = true, now = now).ok)
        val c2 = s.labConfig("u")
        assertFalse(c2.networkAllowed); assertFalse(c2.hostFsAllowed); assertFalse(c2.backgroundAutonomous)
        // Out-of-bounds requests rejected.
        val (net, _) = s.submitLabJob("u", attemptKey = "k1", command = "python bench.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, networkAccess = true)
        assertFalse(net.ok); assertEquals("isolation_violation", net.errorCode)
        val (host, _) = s.submitLabJob("u", attemptKey = "k2", command = "python bench.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, hostPathAccess = true)
        assertFalse(host.ok); assertEquals("isolation_violation", host.errorCode)
        val (escape, _) = s.submitLabJob("u", attemptKey = "k3", command = "cat ../secret", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64)
        assertFalse(escape.ok); assertEquals("isolation_violation", escape.errorCode)
        val (tooMany, _) = s.submitLabJob("u", attemptKey = "k4", command = "python bench.py", cpu = 3, memoryMb = 128, timeoutSec = 30, diskMb = 64)
        assertFalse(tooMany.ok); assertEquals("cpu_limit", tooMany.errorCode)
        val (tooBig, _) = s.submitLabJob("u", attemptKey = "k5", command = "python bench.py", cpu = 1, memoryMb = 4096, timeoutSec = 30, diskMb = 64)
        assertFalse(tooBig.ok); assertEquals("memory_limit", tooBig.errorCode)
        // Accepted job reserved once; duplicate attemptKey is idempotent.
        val (ok, job) = s.submitLabJob("u", "p1", "a1", "k6", "python train.py --input data", 2, 512, 60, 256, listOf("data.csv"), now = now)
        assertTrue(ok.ok); assertNotNull(job)
        assertTrue(job!!.workspace.startsWith("isolated/"))
        val used = s.labConfig("u").usedUnits
        assertTrue(used > 0)
        val (dup, job2) = s.submitLabJob("u", "p1", "a1", "k6", "python train.py --input data", 2, 512, 60, 256, listOf("data.csv"), now = now)
        assertTrue(dup.ok); assertEquals(job.id, job2!!.id); assertEquals(used, s.labConfig("u").usedUnits)
        assertTrue(s.startLabJob("u", job.id, now).ok)
        // Connection loss makes result unknown, not success/failure; reconnect keeps unknown.
        assertEquals(1, s.loseExecutorConnection("u", now + 1000))
        assertEquals("unknown", s.labJobs("u").single { it.id == job.id }.status)
        assertTrue(s.reconnectExecutor("u", now + 2000).message.contains("неизвестны"))
        // Restart recovery marks running job unknown once; no duplicate attempt.
        val (_, job3) = s.submitLabJob("u", "p1", "a2", "k7", "python eval.py", 1, 256, 30, 64, now = now)
        assertTrue(s.startLabJob("u", job3!!.id, now).ok)
        s = svc(store)
        assertEquals(1, s.recoverAfterRestart("u", now + 3000))
        assertEquals(0, s.recoverAfterRestart("u", now + 4000))
        assertEquals("unknown", s.labJobs("u").single { it.id == job3.id }.status)
        // Budget limit rejects further jobs.
        s.configureLab("u", budgetUnits = s.labConfig("u").usedUnits + 1, now = now)
        val (over, _) = s.submitLabJob("u", attemptKey = "k8", command = "python long.py", cpu = 1, memoryMb = 256, timeoutSec = 60, diskMb = 64, now = now)
        assertFalse(over.ok); assertEquals("budget_exceeded", over.errorCode)
        // Stop all cancels active work and disables future jobs.
        assertTrue(s.stopAllResearch("u", now) >= 0)
        assertFalse(s.labConfig("u").researchEnabled)
        val (afterStop, _) = s.submitLabJob("u", attemptKey = "k9", command = "python x.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, now = now)
        assertFalse(afterStop.ok)
    }

    @Test fun stage44_longTermProjectEndToEndHypothesisRevisionExecutionFailureAndResume() {
        val store = MemoryStore(); val s = svc(store)
        val (_, topic) = s.createTopic("u", "Конец реплики и короткие команды", "error", "Афина перебивала и слишком долго ждала", now = now)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (cr, p) = s.createProject("u", topic!!.id,
            "Как дать человеку договорить и сохранить быстрый ответ на короткие команды?",
            "меньше преждевременных остановок", "Увеличение ожидания уменьшит обрывы без неприемлемой задержки",
            "меньше обрывов при задержке не выше допустимой", "если компромисс неприемлем или данных мало", now = now)
        assertTrue(cr.ok); val pid = p!!.id
        // Attempt 1: baseline vs wait variant on synthetic sequences (success).
        val (ar1, att1) = s.startAttempt("u", pid, "Сравнить исходное правило и ожидание +300 мс на train",
            listOf("speech_train.csv"), 20, "python eval.py --mode baseline_vs_wait", 1, 256, 30, 64, "a1", now = now)
        assertTrue(ar1.ok); val a1 = att1!!.id
        assertTrue(s.startLabJob("u", att1.jobId, now).ok)
        assertTrue(s.completeLabJob("u", att1.jobId, "success", "interruptions 18->9, latency +120ms", now).ok)
        val rec1 = s.recordAttemptOutcome("u", pid, a1, "success", "Обрывов меньше: 9 против 18, задержка выросла на 120 мс", now = now)
        assertTrue(rec1.ok)
        assertEquals("success", s.project("u", pid)!!.attempts.single().status)
        assertEquals(att1.id, s.project("u", pid)!!.lastConfirmedAttemptId)
        // Attempt 2: held-out counterexamples show too-long wait hurts short commands; hypothesis updated, old result retained.
        val (_, att2) = s.startAttempt("u", pid, "Проверить на отложенных коротких командах", listOf("speech_test.csv"), 20,
            "python eval.py --mode wait_600", 1, 256, 30, 64, "a2", now = now + 1000)
        val rec2 = s.recordAttemptOutcome("u", pid, att2!!.id, "falsified",
            "На коротких командах ожидание 600 мс дало ложные задержки; компромисс сохраняется",
            newHypothesis = "Нужно адаптивное ожидание: быстро на коротких командах и дольше на незавершённых фразах",
            now = now + 2000)
        assertTrue(rec2.ok)
        val after2 = s.project("u", pid)!!
        assertEquals(2, after2.hypothesisVersion)
        assertEquals(2, after2.revisions.size)
        assertEquals("success", after2.attempts.first { it.id == a1 }.status)
        assertEquals("superseded", after2.revisions.first { it.version == 1 }.status)
        val explain = s.explainPosition("u", pid)!!
        assertEquals(2, explain["version"])
        assertTrue(explain["changedByObservation"].toString().contains("коротких"))
        assertEquals(true, explain["phoneChecksPending"])
        // Execution failure / connection loss does not become scientific evidence and is not resumed from.
        val (_, att3) = s.startAttempt("u", pid, "Запуск на синтетическом наборе B", listOf("speech_b.csv"), 20,
            "python eval.py --mode adaptive", 1, 256, 30, 64, "a3", now = now + 3000)
        assertTrue(s.startLabJob("u", att3!!.jobId, now + 3000).ok)
        s.loseExecutorConnection("u", now + 4000)
        val rec3 = s.recordAttemptOutcome("u", pid, att3.id, "unknown", "связь потеряна", now = now + 5000)
        assertTrue(rec3.ok)
        assertEquals("unknown", s.project("u", pid)!!.attempts.first { it.id == att3.id }.status)
        assertEquals(att2.id, s.project("u", pid)!!.lastConfirmedAttemptId)
        // Pause, restart and resume from last confirmed attempt without duplicating.
        assertTrue(s.pauseProject("u", pid, "нужны новые данные", "появятся отложенные примеры", now = now + 6000).ok)
        val restarted = svc(store)
        val resumed = restarted.resumeProject("u", pid, now + 7000)
        assertTrue(resumed.ok)
        val afterResume = restarted.project("u", pid)!!
        assertEquals("active", afterResume.status)
        assertEquals(att2.id, afterResume.resumeFromAttemptId)
        assertEquals(3, afterResume.attempts.size)
        // Share update once; no new result -> silence.
        val share1 = restarted.shouldShareUpdate("u", pid, now + 8000)
        assertNotNull(share1)
        restarted.markUpdateShared("u", pid, now + 8000)
        assertNull(restarted.shouldShareUpdate("u", pid, now + 9000))
        // Complete with conclusion and history preserved.
        assertTrue(restarted.completeProject("u", pid, "Адаптивное ожидание требует проверки на телефоне", "inconclusive", now + 10000).ok)
        val hist = restarted.explainPosition("u", pid)!!
        assertEquals("inconclusive", hist["status"])
        assertTrue((hist["attempts"] as List<*>).size == 3)
    }

    @Test fun stage45_journalConversationSilenceAndOwnerControl() {
        val store = MemoryStore(); val s = svc(store)
        val (_, topic) = s.createTopic("u", "Своя тема про птиц", "free_choice", "свободный выбор", now = now)
        val tid = topic!!.id
        s.configureLab("u", researchEnabled = true, executorConnected = true, budgetUnits = 50, now = now)
        val (_, p) = s.createProject("u", tid, "Как птицы учатся петь?", "интересно", "Птицы повторяют слоги с задержкой", "сравнение с эталоном", "если данных мало", now = now)
        val pid = p!!.id
        assertTrue(s.ownerFeedback("u", tid, "no_tell", now = now).ok)
        assertNull(s.shouldShareUpdate("u", pid, now))
        assertNull(s.journalDigest("u", tid, now))
        // Even after a result, no proactive telling while banned; direct question works.
        val (_, att) = s.startAttempt("u", pid, "Синтетическая проверка", listOf("synthetic.csv"), 10, "python eval.py", 1, 128, 20, 32, "j1", now = now)
        s.recordAttemptOutcome("u", pid, att!!.id, "success", "Слоги повторяются", now = now + 1000)
        assertNull(s.shouldShareUpdate("u", pid, now + 2000))
        assertNull(s.journalDigest("u", tid, now + 2000))
        // Direct request after ban doesn't lift the ban.
        s.createTopic("u", "Ещё вопрос про птиц", "conversation", "владелец спросил", now = now + 3000)
        assertEquals("never_proactive", s.topic("u", tid)!!.ownerTell)
        // Explicit reopen of telling allows one update, then silence without new results.
        assertTrue(s.ownerFeedback("u", tid, "resume", now = now + 4000).ok)
        val share = s.shouldShareUpdate("u", pid, now + 5000)
        assertNotNull(share)
        s.markUpdateShared("u", pid, now + 5000)
        assertNull(s.shouldShareUpdate("u", pid, now + 6000))
        assertNotNull(s.journalDigest("u", tid, now + 7000))
        // Owner-visible report contains active projects, spent budget and stop controls.
        val report = s.activeReport("u")
        assertTrue(report.contains("Активные проекты"))
        assertTrue(report.contains("бюджет"))
        assertTrue(report.contains("автономный фон=выкл"))
        assertTrue(s.stopProject("u", pid, now + 8000).ok)
        assertEquals("stopped", s.project("u", pid)!!.status)
        assertFalse(s.resumeProject("u", pid, now + 9000).ok)
    }

    @Test fun stage46_ownModuleProposalComparisonApprovalInvalidationAndNoInstall() {
        val store = MemoryStore(); val s = svc(store)
        val cmp = s.compareBuilds("baseline", "candidate",
            mapOf("interruptions" to 18.0, "latency_ms" to 300.0),
            mapOf("interruptions" to 9.0, "latency_ms" to 420.0), now = now)
        assertTrue(cmp.improvements.isNotEmpty())
        assertTrue(cmp.regressions.isNotEmpty())
        assertTrue(cmp.tradeoff.contains("компромисс"))
        assertTrue(cmp.phoneChecksPending)
        val before = s.workingVersions("u")
        val artifact = moduleArtifact(); val reportFile = report()
        val (pr, prop) = s.createProposal("u", "module", "Модуль сравнения результатов опытов", "0.1.0", "0.0.0",
            "Сравнивает исходы опытов и пустые данные", listOf("unit:empty", "unit:counts", "access_denied"),
            improvements = listOf("меньше ручных ошибок"), regressions = listOf("нет"), limitations = listOf("только тестовая сборка"),
            permissions = listOf("experiments.read"), rollbackPlan = "Не устанавливать/удалить модуль", artifactRef = artifact.absolutePath,
            comparison = cmp, testReportPath = reportFile.absolutePath, now = now)
        assertTrue(pr.ok); val p = prop!!
        assertEquals("ready_for_owner", p.status)
        // View does not allow install.
        assertTrue(s.ownerDecision("u", p.id, "view", now = now).ok)
        assertEquals("viewed", s.proposals("u").single().status)
        // Approval requires the exact shown hash.
        assertFalse(s.ownerDecision("u", p.id, "approve", "wrong-hash", now).ok)
        assertEquals("viewed", s.proposals("u").single().status)
        assertTrue(s.ownerDecision("u", p.id, "approve", p.contentHash, now = now).ok)
        val approved = s.proposals("u").single()
        assertEquals("approved_not_installed", approved.status)
        assertEquals(p.contentHash, approved.ownerApprovedHash)
        // Lab cannot install or publish.
        val install = s.installByLab("u", p.id)
        assertFalse(install.ok); assertEquals("owner_manual_install_required", install.errorCode)
        assertEquals("approved_not_installed", s.proposals("u").single().status)
        assertEquals(before, s.workingVersions("u"))
        // Any code/test change resets approval and requires a new owner decision.
        assertTrue(s.modifyProposal("u", p.id, "Добавлен отказ в доступе и пустые данные", tests = listOf("unit:empty", "unit:access_denied", "unit:new"), now = now + 100).ok)
        val modified = s.proposals("u").single()
        assertEquals(2, modified.revision)
        assertEquals("ready_for_owner", modified.status)
        assertEquals("", modified.ownerApprovedHash)
        assertTrue(modified.contentHash != p.contentHash)
        assertFalse(s.ownerDecision("u", p.id, "approve", p.contentHash, now).ok)
        assertEquals("approved_not_installed".replace("approved_not_installed", "ready_for_owner"), s.proposals("u").single().status)
        assertTrue(s.ownerDecision("u", p.id, "reject", now = now + 200).ok)
        assertEquals("rejected", s.proposals("u").single().status)
    }

    @Test fun stage47_coreExperimentTradeoffRejectAndNoWorkingChange() {
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Конец реплики в копии Core", "error", "перебивания", now = now)
        val (_, p) = s.createProject("u", topic!!.id, "Уменьшить обрывы без неприемлемой задержки", "жалобы на перебивание",
            "Ожидание 300 мс снизит обрывы", "обрывы ниже, задержка приемлема", "задержка неприемлема", now = now)
        // Simulated baseline and isolated Core candidate on held-out synthetic examples.
        val baseline = mapOf("false_stops" to 18.0, "latency_ms" to 300.0)
        val candidate = mapOf("false_stops" to 9.0, "latency_ms" to 420.0)
        val cmp = s.compareBuilds("core baseline 0.7.31", "isolated candidate", baseline, candidate, now = now)
        assertTrue(cmp.tradeoff.contains("компромисс"))
        val before = s.workingVersions("u")
        assertEquals("0.7.31", before["core"])
        val artifact = coreArtifact(); val reportFile = report()
        // Prepare proposal; approved then rejected in test dialog; working version never changes.
        val (pr, prop) = s.createProposal("u", "core", "Адаптивное ожидание конца реплики", "0.7.32-lab", "0.7.31",
            "Изменён порог ожидания в изолированной копии", listOf("regression:baseline_cases", "unit:short_commands", "heldout:latency_check"),
            improvements = cmp.improvements, regressions = cmp.regressions, limitations = List(0) { "" }.filter { it.isNotBlank() } + "Проверено только в лаборатории; на телефоне не проверялось",
            rollbackPlan = "Вернуть предыдущую сборку и сохранить данные", artifactRef = artifact.absolutePath, comparison = cmp,
            testReportPath = reportFile.absolutePath, now = now)
        assertTrue(pr.ok); val proposal = prop!!
        assertEquals("ready_for_owner", proposal.status)
        assertTrue(s.ownerDecision("u", proposal.id, "view", now = now).ok)
        assertTrue(s.ownerDecision("u", proposal.id, "approve", proposal.contentHash, now = now).ok)
        assertEquals("approved_not_installed", s.proposals("u").single().status)
        // A changed build (even after approval) cannot be installed and resets approval.
        assertTrue(s.modifyProposal("u", proposal.id, "Уменьшен порог задержки", tests = listOf("regression:baseline_cases", "unit:short_commands", "unit:new_wait"), now = now + 100).ok)
        assertEquals("ready_for_owner", s.proposals("u").single().status)
        assertTrue(s.ownerDecision("u", proposal.id, "reject", now = now + 200).ok)
        assertEquals("rejected", s.proposals("u").single().status)
        assertEquals(before, s.workingVersions("u"))
        assertFalse(s.installByLab("u", proposal.id).ok)
        // Owner can see active project, cost, and stop work; other user isolated.
        assertTrue(s.activeReport("u").contains("бюджет"))
        assertTrue(s.listTopics("other").isEmpty())
        assertTrue(s.labJobs("other").isEmpty())
    }

    @Test fun stage7_acceptanceRegressionsForStoppedForgetExclusionBoundaryAttemptsMetricsAndArtifacts() {
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        // 1. stop_research covers new projects and attempts of the topic until explicit resume.
        val (_, t1) = s.createTopic("u", "Останавливаемая тема", "free_choice", "", now = now)
        val (_, p1) = s.createProject("u", t1!!.id, "Вопрос", "мотив", "гипотеза", "критерий", "стоп", now = now)
        assertTrue(s.ownerFeedback("u", t1.id, "stop_research", now = now).ok)
        val (newProj, _) = s.createProject("u", t1.id, "Новый вопрос", "мотив", "гипотеза", "критерий", "стоп", now = now)
        assertFalse(newProj.ok); assertEquals("topic_stopped", newProj.errorCode)
        val (newAtt, _) = s.startAttempt("u", p1!!.id, "шаг", listOf("data.csv"), 10, "python eval.py", 1, 128, 20, 32, "stopped-key", now = now)
        assertFalse(newAtt.ok); assertTrue(newAtt.errorCode in setOf("topic_inactive", "project_not_active"))
        assertTrue(s.ownerFeedback("u", t1.id, "resume", now = now).ok)
        val (resumedProj, _) = s.createProject("u", t1.id, "После возобновления", "мотив", "гипотеза", "критерий", "стоп", now = now)
        assertTrue(resumedProj.ok)

        // 2. forget removes dependent data and never cancels another topic's work.
        val (_, ta) = s.createTopic("u", "Тема А для забывания", "conversation", "разговор", originSourceRef = "conv:a", now = now)
        val (_, tb) = s.createTopic("u", "Тема Б независимая", "free_choice", "", now = now)
        s.addSource("u", ta!!.id, "publication", "Материал А", "https://a.test", now = now)
        val (_, pa) = s.createProject("u", ta.id, "Секретный вопрос А", "мотив", "гипотеза А", "критерий", "стоп", now = now)
        val (_, pb) = s.createProject("u", tb!!.id, "Вопрос Б", "мотив", "гипотеза Б", "критерий", "стоп", now = now)
        val (_, attA) = s.startAttempt("u", pa!!.id, "шаг А", listOf("a.csv"), 20, "python a.py", 1, 128, 20, 32, "key-a", now = now)
        val (_, attB) = s.startAttempt("u", pb!!.id, "шаг Б", listOf("b.csv"), 20, "python b.py", 1, 128, 20, 32, "key-b", now = now)
        assertTrue(attA != null && attB != null)
        assertTrue(s.ownerFeedback("u", ta.id, "forget", now = now).ok)
        val stateAfterForget = store.load("u")
        assertEquals("queued", stateAfterForget.jobs.single { it.id == attB!!.jobId }.status)
        assertEquals("cancelled", stateAfterForget.jobs.single { it.id == attA!!.jobId }.status)
        assertNull(s.project("u", pa.id))
        assertNotNull(s.project("u", pb.id))
        assertEquals("active", s.project("u", pb.id)!!.status)
        val reopened = svc(store)
        val digestA = reopened.cloudDigest("u", ta.id, now)
        assertFalse(digestA.contains("Секретный вопрос А"))
        assertFalse(reopened.activeReport("u").contains("Секретный вопрос А"))
        assertTrue(reopened.project("u", pb.id) != null)
        assertTrue(reopened.projectJournal("u", pb.id).isNotEmpty())

        // 3. memory exclusion revokes dependent project/job/journal/proposals but not unrelated work.
        val (_, tm) = s.createTopic("u", "Тема из памяти", "conversation", "важное", originSourceRef = "conv:m", now = now)
        s.addSource("u", tm!!.id, "publication", "Из памяти", "https://m.test", sourceRef = "conv:m", now = now)
        val (_, pm) = s.createProject("u", tm.id, "Вопрос из памяти", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val (_, attM) = s.startAttempt("u", pm!!.id, "шаг М", listOf("m.csv"), 20, "python m.py", 1, 128, 20, 32, "key-m", now = now)
        val artM = moduleArtifact("m.zip"); val repM = report("m.json")
        s.createProposal("u", "module", "Из памяти", "1.0.0", "0.1.0", "изм", listOf("т"), rollbackPlan = "п",
            artifactRef = artM.absolutePath, testReportPath = repM.absolutePath, sourceRef = "conv:m", now = now)
        val excluded = s.applyMemoryExclusion("u", "conv:m", now = now)
        assertTrue(excluded > 0)
        assertNull(s.project("u", pm.id))
        assertEquals("cancelled", store.load("u").jobs.single { it.id == attM!!.jobId }.status)
        assertTrue(store.load("u").jobs.single { it.id == attB!!.jobId }.status in setOf("queued", "running"))
        assertFalse(s.activeReport("u").contains("Вопрос из памяти"))
        assertTrue(store.load("u").journal.none { it.topicId == tm.id || it.projectId == pm.id })
        assertTrue(s.cloudDigest("u", tm.id, now).isEmpty())
        assertTrue(store.load("u").proposals.none { it.sourceRef == "conv:m" })

        // 4. Closed fragment cannot come back through fallback query, title or empty-dataRefs command.
        val secret = "ЗАКРЫТАЯ-МЕТКА-77"
        val (_, tt) = s.createTopic("u", "Тема $secret", "adjacent", "", now = now)
        s.addPrivateBoundary("u", tt!!.id, secret, now)
        val fallback = s.cloudSearchQuery("u", tt.id, secret, now)
        assertFalse(fallback.contains(secret))
        val q = s.cloudSearchQuery("u", tt.id, "публичный запрос $secret", now)
        assertFalse(q.contains(secret)); assertTrue(q.contains("публичный"))
        assertFalse(s.cloudDigest("u", tt.id, now).contains(secret))
        val (_, pt) = s.createProject("u", tt.id, "Вопрос", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val (bad, _) = s.startAttempt("u", pt!!.id, "шаг", emptyList(), 20, "python run.py --tag $secret", 1, 128, 20, 32, "secret-key", now = now)
        assertFalse(bad.ok); assertEquals("private_boundary", bad.errorCode)

        // 5. Duplicate attempt, cross-project rebinding and limitUnits are rejected before charging budget.
        val usedBefore = s.labConfig("u").usedUnits
        val (_, okAtt) = s.startAttempt("u", pb.id, "шаг 1", listOf("b.csv"), 20, "python b.py --step 1", 1, 128, 20, 32, "dup-key", now = now)
        assertTrue(okAtt != null)
        val usedAfter = s.labConfig("u").usedUnits
        val (dupRes, dupAtt) = s.startAttempt("u", pb.id, "шаг 1", listOf("b.csv"), 20, "python b.py --step 1", 1, 128, 20, 32, "dup-key", now = now)
        assertTrue(dupRes.ok); assertEquals(okAtt!!.id, dupAtt!!.id)
        assertEquals(usedAfter, s.labConfig("u").usedUnits)
        assertEquals(1, s.project("u", pb.id)!!.attempts.count { it.attemptKey == "dup-key" })
        val otherProject = s.createProject("u", tt.id, "Другой", "мотив", "гипотеза", "критерий", "стоп", now = now).second!!
        val (cross, _) = s.startAttempt("u", otherProject.id, "шаг", listOf("b.csv"), 20, "python b.py", 1, 128, 20, 32, "dup-key", now = now)
        assertFalse(cross.ok); assertEquals("attempt_key_conflict", cross.errorCode)
        assertTrue(s.project("u", otherProject.id)!!.attempts.isEmpty())
        val (limitBad, _) = s.startAttempt("u", pb.id, "шаг 2", listOf("b.csv"), 1, "python b.py --step 2", 1, 128, 30, 32, "limit-key", now = now)
        assertFalse(limitBad.ok); assertEquals("attempt_limit_exceeded", limitBad.errorCode)
        assertEquals(usedAfter, s.labConfig("u").usedUnits)
        assertTrue(s.project("u", pb.id)!!.attempts.none { it.attemptKey == "limit-key" })

        // 6. Missing metric is not zero and makes comparison impossible.
        val cmp = s.compareBuilds("base", "cand", mapOf("latency_ms" to 400.0), emptyMap(), now = now)
        assertFalse(cmp.comparable)
        assertTrue(cmp.missingMetrics.contains("latency_ms"))
        assertTrue(cmp.improvements.isEmpty())
        assertTrue(cmp.tradeoff.contains("невозможно"))
        val both = s.compareBuilds("base", "cand", mapOf("latency_ms" to 400.0), mapOf("latency_ms" to 350.0), now = now)
        assertTrue(both.comparable); assertTrue(both.improvements.isNotEmpty())

        // 7. Proposal requires real files, valid test report, view before consent, and revokes on file replacement.
        val missing = s.createProposal("u", "module", "Нет файла", "0.1.0", "0.0.0", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = File(tmp.root, "absent.zip").absolutePath,
            testReportPath = report("r1.json").absolutePath, now = now)
        assertFalse(missing.first.ok); assertEquals("artifact_missing", missing.first.errorCode)
        val art = moduleArtifact("p.zip")
        val badReport = File(tmp.root, "text-report.txt").apply { writeText("все тесты прошли текстом") }
        val badTests = s.createProposal("u", "module", "Текст вместо тестов", "0.1.0", "0.0.0", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = art.absolutePath, testReportPath = badReport.absolutePath, now = now)
        assertFalse(badTests.first.ok); assertEquals("test_report_invalid_json", badTests.first.errorCode)
        val goodReport = report("good.json")
        val (created, proposal) = s.createProposal("u", "module", "Проверяемое предложение", "0.1.0", "0.0.0", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = art.absolutePath, testReportPath = goodReport.absolutePath, now = now)
        assertTrue(created.ok); val p = proposal!!
        assertTrue(p.artifactComposition.contains("manifest.json") && p.artifactComposition.contains("classes.dex"))
        // Consent without prior view is rejected.
        val approveWithoutView = s.ownerDecision("u", p.id, "approve", p.contentHash, now)
        assertFalse(approveWithoutView.ok); assertEquals("not_viewed", approveWithoutView.errorCode)
        assertEquals("ready_for_owner", s.proposals("u").first { it.id == p.id }.status)
        assertTrue(s.ownerDecision("u", p.id, "view", now = now).ok)
        assertTrue(s.ownerDecision("u", p.id, "approve", p.contentHash, now = now).ok)
        assertEquals("approved_not_installed", s.proposals("u").first { it.id == p.id }.status)
        // Replacing the file at the same path after view/approval revokes consent.
        art.writeBytes("replaced-content-different-bytes".toByteArray())
        val verify = s.verifyProposal("u", p.id, now + 10)
        assertFalse(verify.ok); assertEquals("artifact_changed", verify.errorCode)
        val afterReplace = s.proposals("u").first { it.id == p.id }
        assertEquals("changes_requested", afterReplace.status)
        assertEquals("", afterReplace.ownerApprovedHash)
        assertFalse(s.ownerDecision("u", p.id, "approve", p.contentHash, now + 10).ok)
        assertFalse(s.installByLab("u", p.id).ok)
    }
}
