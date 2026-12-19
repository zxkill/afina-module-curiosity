package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun coreArtifact(name: String = "core.zip"): File {
        val f = File(tmp.root, name)
        val binary = "synthetic-core-build-0.7.31".toByteArray()
        val binFile = File(tmp.root, name + ".bin").apply { writeBytes(binary) }
        val binSha = sha256(binFile)
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("build-manifest.json"))
            z.write("""{"kind":"core","version":"0.7.31","sourceCommit":"3d7cfaa","modulesCompatible":true,"artifactSha256":"$binSha"}""".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("core.apk")); z.write(binary); z.closeEntry()
        }
        return f
    }

    private fun report(name: String = "report.json", passed: Int = 3, failed: Int = 0, artifact: File? = null): File {
        val f = File(tmp.root, name)
        val bound = artifact?.let { sha256(it) } ?: ""
        f.writeText("""{"passed":$passed,"failed":$failed,"artifactSha256":"$bound"}""")
        return f
    }

    private fun sampleAudit(good: Boolean = false): ExperimentAudit {
        val fpCandidate = if (good) 0 else 70
        val outcome = if (good) "success" else "falsified"
        val declared = if (good) 0.0 else 0.5
        val result = Json.parseToJsonElement("""
            {"outcome":"$outcome","metrics":{"fpr_control":0.0214,"fpr_candidate":$declared,"rec_candidate":1.0,"lat_candidate":42.5},
             "observation":"synthetic share control",
             "evidence":{
               "hypothesis_check":"predeclared criterion",
               "metric_definitions":{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp"},
               "units":{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms"},
               "measurement_protocol":{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"},
               "variants":{
                 "control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
                 "candidate":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":$fpCandidate,"tn":${140 - fpCandidate},"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
               },
               "criterion":{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"},{"metric":"rec_candidate","op":">=","value":0.95},{"metric":"lat_candidate","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"},
               "comparisons":[],"label_independence":false,"counterexamples":["boundary"],"applicability":"synthetic","tradeoffs":[]
             }}
        """.trimIndent()).jsonObject
        return ExperimentEvaluator.audit(result)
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
            originalPublishedAt = day(-2), retrievedAt = now, contradictsSourceId = original.id,
            relationStatus = "contradicts_verified", relationEvidence = "тестовое сопоставление тезисов", now = now)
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
        val memArt = moduleArtifact("mem.zip"); val memRep = report("mem.json", artifact = memArt)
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
        val (_, tp) = s.createTopic("u", "Лабораторная тема", "free_choice", "", now = now)
        val pid = s.createProject("u", tp!!.id, "Лабораторный вопрос", "мотив", "гипотеза", "критерий", "стоп", now = now).second!!.id
        // Out-of-bounds requests rejected.
        val (net, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k1", command = "python bench.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, networkAccess = true)
        assertFalse(net.ok); assertEquals("isolation_violation", net.errorCode)
        val (host, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k2", command = "python bench.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, hostPathAccess = true)
        assertFalse(host.ok); assertEquals("isolation_violation", host.errorCode)
        val (escape, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k3", command = "cat ../secret", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64)
        assertFalse(escape.ok); assertEquals("isolation_violation", escape.errorCode)
        val (tooMany, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k4", command = "python bench.py", cpu = 3, memoryMb = 128, timeoutSec = 30, diskMb = 64)
        assertFalse(tooMany.ok); assertEquals("cpu_limit", tooMany.errorCode)
        val (tooBig, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k5", command = "python bench.py", cpu = 1, memoryMb = 4096, timeoutSec = 30, diskMb = 64)
        assertFalse(tooBig.ok); assertEquals("memory_limit", tooBig.errorCode)
        // Accepted job reserved once; duplicate attemptKey is idempotent.
        val (ok, job) = s.submitLabJob("u", pid, "a1", "k6", "python train.py --input data", 2, 512, 60, 256, listOf("data.csv"), now = now)
        assertTrue(ok.ok); assertNotNull(job)
        assertTrue(job!!.workspace.startsWith("isolated/"))
        val used = s.labConfig("u").usedUnits
        assertTrue(used > 0)
        val (dup, job2) = s.submitLabJob("u", pid, "a1", "k6", "python train.py --input data", 2, 512, 60, 256, listOf("data.csv"), now = now)
        assertTrue(dup.ok); assertEquals(job.id, job2!!.id); assertEquals(used, s.labConfig("u").usedUnits)
        assertTrue(s.startLabJob("u", job.id, now).ok)
        // Connection loss makes result unknown, not success/failure; reconnect keeps unknown.
        assertEquals(1, s.loseExecutorConnection("u", now + 1000))
        assertEquals("unknown", s.labJobs("u").single { it.id == job.id }.status)
        assertTrue(s.reconnectExecutor("u", now + 2000).message.contains("неизвестны"))
        // Restart recovery marks running job unknown once; no duplicate attempt.
        val (_, job3) = s.submitLabJob("u", pid, "a2", "k7", "python eval.py", 1, 256, 30, 64, now = now)
        assertTrue(s.startLabJob("u", job3!!.id, now).ok)
        s = svc(store)
        assertEquals(1, s.recoverAfterRestart("u", now + 3000))
        assertEquals(0, s.recoverAfterRestart("u", now + 4000))
        assertEquals("unknown", s.labJobs("u").single { it.id == job3.id }.status)
        // Budget limit rejects further jobs.
        s.configureLab("u", budgetUnits = s.labConfig("u").usedUnits + 1, now = now)
        val (over, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k8", command = "python long.py", cpu = 1, memoryMb = 256, timeoutSec = 60, diskMb = 64, now = now)
        assertFalse(over.ok); assertEquals("budget_exceeded", over.errorCode)
        // Stop all cancels active work and disables future jobs.
        assertTrue(s.stopAllResearch("u", now) >= 0)
        assertFalse(s.labConfig("u").researchEnabled)
        val (afterStop, _) = s.submitLabJob("u", projectId = pid, attemptKey = "k9", command = "python x.py", cpu = 1, memoryMb = 128, timeoutSec = 30, diskMb = 64, now = now)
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
        // Experiment results silence until analyzed; after a verified analysis one share is allowed.
        assertNull(restarted.sharePayload("u", pid, now + 7500))
        val analysis = restarted.recordAnalysis("u", pid, att2!!.id, "partial follow-up", "Обрывов меньше, но задержка выросла: компромисс.",
            "revise_hypothesis", null, "Проверить на телефоне", now + 7600, audit = sampleAudit(false))
        assertTrue(analysis.first.ok)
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
        assertNull(s.sharePayload("u", pid, now + 1500))
        val analyzed = s.recordAnalysis("u", pid, att.id, "good evidence", "Слоги повторяются, метрики согласованы.", "confirm", null, "Закрыть.", now + 1600, audit = sampleAudit(true))
        assertTrue(analyzed.first.ok)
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
        val artifact = moduleArtifact(); val reportFile = report(artifact = artifact)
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
        assertTrue(s.ownerDecision("u", p.id, "approve", p.contentHash, now = now, ownerConfirmed = true).ok)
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
        val artifact = coreArtifact(); val reportFile = report(artifact = artifact)
        // Prepare proposal; approved then rejected in test dialog; working version never changes.
        val (pr, prop) = s.createProposal("u", "core", "Адаптивное ожидание конца реплики", "0.7.32-lab", "0.7.31",
            "Изменён порог ожидания в изолированной копии", listOf("regression:baseline_cases", "unit:short_commands", "heldout:latency_check"),
            improvements = cmp.improvements, regressions = cmp.regressions, limitations = List(0) { "" }.filter { it.isNotBlank() } + "Проверено только в лаборатории; на телефоне не проверялось",
            rollbackPlan = "Вернуть предыдущую сборку и сохранить данные", artifactRef = artifact.absolutePath, comparison = cmp,
            testReportPath = reportFile.absolutePath, now = now)
        assertTrue(pr.ok); val proposal = prop!!
        assertEquals("ready_for_owner", proposal.status)
        assertTrue(s.ownerDecision("u", proposal.id, "view", now = now).ok)
        assertTrue(s.ownerDecision("u", proposal.id, "approve", proposal.contentHash, now = now, ownerConfirmed = true).ok)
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
        assertTrue(s.ownerFeedback("u", t1.id, "останови", now = now).ok)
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
        assertTrue(s.ownerFeedback("u", ta.id, "забудь", now = now).ok)
        val stateAfterForget = store.load("u")
        assertEquals("queued", stateAfterForget.jobs.single { it.id == attB!!.jobId }.status)
        assertEquals("cancelled", stateAfterForget.jobs.single { it.id == attA!!.jobId }.status)
        assertTrue(stateAfterForget.jobs.single { it.id == attA!!.jobId }.command == "[redacted]")
        assertTrue(stateAfterForget.jobs.single { it.id == attA!!.jobId }.output.isEmpty())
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
        val artM = moduleArtifact("m.zip"); val repM = report("m.json", artifact = artM)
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
        val goodReport = report("good.json", artifact = art)
        val (created, proposal) = s.createProposal("u", "module", "Проверяемое предложение", "0.1.0", "0.0.0", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = art.absolutePath, testReportPath = goodReport.absolutePath, now = now)
        assertTrue(created.ok); val p = proposal!!
        assertTrue(p.artifactComposition.contains("manifest.json") && p.artifactComposition.contains("classes.dex"))
        // Consent without prior view is rejected.
        val approveWithoutView = s.ownerDecision("u", p.id, "approve", p.contentHash, now, ownerConfirmed = true)
        assertFalse(approveWithoutView.ok); assertEquals("not_viewed", approveWithoutView.errorCode)
        assertEquals("ready_for_owner", s.proposals("u").first { it.id == p.id }.status)
        // Without the Core owner-confirmation flag even a viewed proposal cannot be approved programmatically.
        assertTrue(s.ownerDecision("u", p.id, "view", now = now).ok)
        val noOwner = s.ownerDecision("u", p.id, "approve", p.contentHash, now = now)
        assertFalse(noOwner.ok); assertEquals("owner_confirmation_required", noOwner.errorCode)
        assertTrue(s.ownerDecision("u", p.id, "approve", p.contentHash, now = now, ownerConfirmed = true).ok)
        assertEquals("approved_not_installed", s.proposals("u").first { it.id == p.id }.status)
        // Core proposal rejects a text file and a test report not bound to the artifact.
        val txtCore = File(tmp.root, "core.txt").apply { writeText("not a core build") }
        val coreBad = s.createProposal("u", "core", "Текст вместо ядра", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = txtCore.absolutePath, testReportPath = report("core.json", artifact = txtCore).absolutePath, now = now)
        assertFalse(coreBad.first.ok); assertEquals("artifact_not_zip", coreBad.first.errorCode)
        val coreZip = coreArtifact("c2.zip")
        val unbound = report("unbound.json")
        val coreUnbound = s.createProposal("u", "core", "Без привязки тестов", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = coreZip.absolutePath, testReportPath = unbound.absolutePath, now = now)
        assertFalse(coreUnbound.first.ok); assertEquals("test_report_not_bound_to_artifact", coreUnbound.first.errorCode)
        val coreGood = report("bound-core.json", artifact = coreZip)
        val coreOk = s.createProposal("u", "core", "Настоящая сборка", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = coreZip.absolutePath, testReportPath = coreGood.absolutePath, now = now)
        assertTrue(coreOk.first.ok)
        assertEquals("ready_for_owner", coreOk.second!!.status)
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

    @Test fun stage9_russianAliasesForgetCleanupDirectSubmitPolicyAndCoreProvenance() {
        val store = MemoryStore(); val s = svc(store)
        assertEquals("forget", s.canonicalFeedback("забудь"))
        assertEquals("forget", s.canonicalFeedback("Забудь наш разговор"))
        assertEquals("stop_research", s.canonicalFeedback("останови"))
        assertEquals("stop_research", s.canonicalFeedback("прекрати"))
        assertEquals("stop_research", s.canonicalFeedback("Прекрати исследовать эту тему!"))
        assertEquals("no_tell", s.canonicalFeedback("больше не рассказывай"))
        assertEquals("not_interested", s.canonicalFeedback("неинтересно"))
        assertEquals("later", s.canonicalFeedback("сейчас некогда"))

        // Direct submitLabJob enforces the same closed-detail and stopped-topic policy as startAttempt.
        assertTrue(s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 256, budgetUnits = 100, now = now).ok)
        val (_, ta) = s.createTopic("u", "Тема A", "free_choice", "", now = now)
        val (_, tb) = s.createTopic("u", "Тема B", "free_choice", "", now = now)
        val (_, pa) = s.createProject("u", ta!!.id, "Вопрос A", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val (_, pb) = s.createProject("u", tb!!.id, "Вопрос B", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val secret = "ЗАКРЫТАЯ-МЕТКА-9"
        assertTrue(s.addPrivateBoundary("u", ta.id, secret, now).ok)
        // Closed detail is rejected even when the project is unrelated and even on a direct submit.
        val (directPrivate, _) = s.submitLabJob("u", pb!!.id, "a0", "k-private", "python x.py --arg $secret", 1, 128, 20, 32, listOf("data.csv"), now = now)
        assertFalse(directPrivate.ok); assertEquals("private_boundary", directPrivate.errorCode)
        // Blank project is rejected while topics exist.
        val (noProject, _) = s.submitLabJob("u", attemptKey = "k-noproj", command = "python x.py", cpu = 1, memoryMb = 128, timeoutSec = 20, diskMb = 32, now = now)
        assertFalse(noProject.ok); assertEquals("project_required", noProject.errorCode)

        // Completed dependent job loses every trace of the label on Russian "забудь"; independent job survives.
        val (_, attA) = s.startAttempt("u", pa!!.id, "шаг A", listOf("a.csv"), 20, "python a.py", 1, 128, 20, 32, "key-a", now = now)
        val (_, attB) = s.startAttempt("u", pb.id, "шаг B", listOf("b.csv"), 20, "python b.py", 1, 128, 20, 32, "key-b", now = now)
        assertEquals("success", s.recordAttemptOutcome("u", pa.id, attA!!.id, "success", "метка $secret в результате", output = "output $secret", jobId = attA.jobId, now = now).let { if (it.ok) "success" else it.errorCode })
        // Put the label in the completed job's command/output to verify purge of completed state too.
        val stateWithOutput = store.load("u")
        val jIdx = stateWithOutput.jobs.indexOfFirst { it.id == attA.jobId }
        stateWithOutput.jobs[jIdx] = stateWithOutput.jobs[jIdx].copy(
            status = "done", outcome = "success", output = "метка $secret", command = "python run.py --tag $secret",
        )
        store.save("u", stateWithOutput)
        assertTrue(s.ownerFeedback("u", ta.id, "забудь", now = now + 10).ok)
        val afterForget = store.load("u")
        val forgottenJob = afterForget.jobs.single { it.id == attA.jobId }
        assertEquals("cancelled", forgottenJob.status)
        assertEquals("", forgottenJob.output); assertEquals("", forgottenJob.outcome)
        assertEquals("[redacted]", forgottenJob.command); assertTrue(forgottenJob.inputData.isEmpty())
        assertTrue(store.load("u").jobs.single { it.id == attB!!.jobId }.status == "queued")
        assertTrue(s.activeReport("u").none { false } && !s.activeReport("u").contains("Вопрос A"))
        assertTrue(s.activeReport("u").contains("Вопрос B"))
        assertNull(s.topic("u", ta.id)?.takeIf { it.status != "deleted" })

        // Russian "останови" and "прекрати" have the same effect as stop_research and block direct submitLabJob.
        val (_, tc) = s.createTopic("u", "Тема C", "free_choice", "", now = now)
        val (_, pc) = s.createProject("u", tc!!.id, "Вопрос C", "мотив", "гипотеза", "критерий", "стоп", now = now)
        assertTrue(s.ownerFeedback("u", tc.id, "останови", now = now + 20).ok)
        assertEquals("stopped", s.topic("u", tc.id)!!.status)
        assertEquals("stopped", s.project("u", pc!!.id)!!.status)
        val (directStopped, _) = s.submitLabJob("u", pc.id, "a2", "k-stopped", "python c.py", 1, 128, 20, 32, now = now + 21)
        assertFalse(directStopped.ok); assertEquals("project_not_active", directStopped.errorCode)
        val (_, td) = s.createTopic("u", "Тема D", "free_choice", "", now = now)
        val (_, pd) = s.createProject("u", td!!.id, "Вопрос D", "мотив", "гипотеза", "критерий", "стоп", now = now)
        assertTrue(s.ownerFeedback("u", td.id, "прекрати", now = now + 30).ok)
        assertEquals("stopped", s.topic("u", td.id)!!.status)
        val (directStopped2, _) = s.submitLabJob("u", pd!!.id, "a3", "k-stopped2", "python d.py", 1, 128, 20, 32, now = now + 31)
        assertFalse(directStopped2.ok); assertEquals("project_not_active", directStopped2.errorCode)

        // Memory exclusion also clears completed dependent job results while keeping independent work.
        val (_, te) = s.createTopic("u", "Тема из памяти", "conversation", "источник", originSourceRef = "conv:9", now = now)
        val (_, pe) = s.createProject("u", te!!.id, "Вопрос из памяти", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val (_, attE) = s.startAttempt("u", pe!!.id, "шаг E", listOf("e.csv"), 20, "python e.py", 1, 128, 20, 32, "key-e", now = now)
        s.recordAttemptOutcome("u", pe.id, attE!!.id, "falsified", "секрет памяти", output = "секрет памяти", jobId = attE.jobId, now = now)
        val ex = s.applyMemoryExclusion("u", "conv:9", now = now + 40)
        assertTrue(ex > 0)
        val excludedJob = store.load("u").jobs.single { it.id == attE.jobId }
        assertEquals("cancelled", excludedJob.status); assertEquals("", excludedJob.output); assertEquals("", excludedJob.outcome)
        assertEquals("[redacted]", excludedJob.command)
        assertTrue(store.load("u").jobs.single { it.id == attB!!.jobId }.status == "queued")

        // Core proposals: counters-only JSON and tampered/missing build manifest are rejected; owner confirm needed.
        val core = coreArtifact("core-9.zip")
        val counters = File(tmp.root, "counters.json").apply { writeText("""{"passed":5,"failed":0}""") }
        val noBinding = s.createProposal("u", "core", "Счётчики без привязки", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = core.absolutePath, testReportPath = counters.absolutePath, now = now)
        assertFalse(noBinding.first.ok); assertEquals("test_report_not_bound_to_artifact", noBinding.first.errorCode)
        val badManifest = File(tmp.root, "bad-core.zip")
        ZipOutputStream(badManifest.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("build-manifest.json"))
            z.write("""{"kind":"core","version":"0.7.32","sourceCommit":"","modulesCompatible":true,"artifactSha256":"deadbeef"}""".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("core.apk")); z.write("not-the-hash".toByteArray()); z.closeEntry()
        }
        val badCore = s.createProposal("u", "core", "Поддельный манифест", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = badManifest.absolutePath, testReportPath = report("bad-core.json", artifact = badManifest).absolutePath, now = now)
        assertFalse(badCore.first.ok)
        val goodReport = report("core-9-report.json", artifact = core)
        val (_, proposal) = s.createProposal("u", "core", "Проверяемая сборка", "0.7.32", "0.7.31", "изм", listOf("unit"),
            rollbackPlan = "план", artifactRef = core.absolutePath, testReportPath = goodReport.absolutePath, now = now)
        val pr = proposal!!
        val beforeVersions = s.workingVersions("u")
        // Even viewed, programmatic approval without the Core owner-confirmation flag is refused.
        assertTrue(s.ownerDecision("u", pr.id, "покажи", now = now).ok)
        val notOwner = s.ownerDecision("u", pr.id, "approve", pr.contentHash, now = now, ownerConfirmed = false)
        assertFalse(notOwner.ok); assertEquals("owner_confirmation_required", notOwner.errorCode)
        val approved = s.ownerDecision("u", pr.id, "установить_согласовано", pr.contentHash, now = now, ownerConfirmed = true)
        assertTrue(approved.ok)
        assertEquals("approved_not_installed", s.proposals("u").single { it.id == pr.id }.status)
        assertEquals(beforeVersions, s.workingVersions("u"))
        // Substituting the artifact after approval revokes consent.
        core.writeBytes("substituted-core-bytes".toByteArray())
        assertFalse(s.ownerDecision("u", pr.id, "approve", pr.contentHash, now = now + 1, ownerConfirmed = true).ok)
        assertEquals("changes_requested", s.proposals("u").single { it.id == pr.id }.status)
        assertFalse(s.installByLab("u", pr.id).ok)
    }

    @Test fun stage10_selfChoiceLookupScrubRealExecutorProvenanceRecoveryAndSharePayload() {
        val store = MemoryStore(); val s = svc(store)
        // Athena chooses her own topic with no owner input; seed carries a public lookup hint.
        val (cr, topic) = s.selfChooseTopic("u", now)
        assertTrue(cr.ok); assertNotNull(topic)
        assertEquals("free_choice", topic!!.originType)
        assertTrue(topic.title.contains("птиц", ignoreCase = true))
        assertTrue(cr.message.contains("собственный интерес"))
        val (cr2, topic2) = s.selfChooseTopic("u", now)
        assertTrue(cr2.ok); assertNotEquals(topic.id, topic2!!.id)
        // Closed detail is scrubbed from the seed lookup query and fallback title.
        val secret = "ЗАКРЫТЫЙ-ЗАПРОС-10"
        val (_, st) = s.createTopic("u", "Тема $secret", "free_choice", "", lookupQuery = "public hint $secret", now = now)
        s.addPrivateBoundary("u", st!!.id, secret, now)
        val q = s.cloudSearchQuery("u", st.id, "", now)
        assertFalse(q.contains(secret)); assertTrue(q.contains("public hint"))
        val q2 = s.cloudSearchQuery("u", st.id, secret, now)
        assertFalse(q2.contains(secret))
        // Real executor connection state + verified result with provenance and single budget charge.
        assertTrue(s.configureLab("u", researchEnabled = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 64, budgetUnits = 20, now = now).ok)
        val pin = "a".repeat(64)
        assertTrue(s.saveExecutorConnection("u", "https://192.168.31.231:8444", "secret-token", pin, "docker", now).ok)
        val cfg = s.labConfig("u")
        assertFalse(cfg.executorSimulated); assertEquals("docker", cfg.executorBackend)
        assertEquals(1, cfg.allowedCpu); assertEquals(256, cfg.allowedMemoryMb); assertEquals(32, cfg.allowedDiskMb)
        val (_, proj) = s.createProject("u", topic.id, "Как птицы учатся петь?", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val pid = proj!!.id
        val (ar, att) = s.startAttempt("u", pid, "Синтетический опыт", listOf("synthetic_sequences.json"), 20,
            "python pause_experiment.py", 1, 256, 20, 32, "real-key-1", now = now)
        assertTrue(ar.ok); assertNotNull(att)
        val used = s.labConfig("u").usedUnits
        assertTrue(s.startLabJob("u", att!!.jobId, now).ok)
        val fp = "f".repeat(64)
        assertTrue(s.recordExecutorAccepted("u", att.jobId, fp, "s".repeat(64), "i".repeat(64), "docker", now).ok)
        // Network failure marks unknown; repeat attemptKey does not charge again.
        assertTrue(s.markJobUnknown("u", att.jobId, "connection_lost", now + 1).ok)
        assertEquals("unknown", s.project("u", pid)!!.attempts.single { it.id == att.id }.status)
        assertTrue(s.recoverStaleRunning("u", now + 100, now + 100) == 0)
        // Reconcile with changed fingerprint is rejected.
        val badFp = s.recordExecutorResult("u", att.jobId, "falsified", "obs", "out", "s".repeat(64), "i".repeat(64),
            "r".repeat(64), "e".repeat(64), "docker", 0.9, now = now + 2)
        assertFalse(badFp.first.ok); assertEquals("fingerprint_mismatch", badFp.first.errorCode)
        // Matching verified result resolves unknown exactly once, revises hypothesis, keeps old result.
        val revised = s.recordExecutorResult("u", att.jobId, "falsified",
            "Отложенные примеры: baseline 3 обрыва, ожидание 350 мс — 0 обрывов ценой задержки.",
            "output", "s".repeat(64), "i".repeat(64), "r".repeat(64), fp, "docker", 0.9,
            newHypothesis = "Компромисс: ожидание уменьшает обрывы, но увеличивает задержку.", now = now + 3)
        assertTrue(revised.first.ok)
        val after = s.project("u", pid)!!
        assertEquals(2, after.hypothesisVersion)
        assertEquals("falsified", after.attempts.single { it.id == att.id }.status)
        assertEquals(1, after.revisions.count { it.status == "superseded" })
        assertEquals(used, s.labConfig("u").usedUnits)
        val jobAfter = s.labJobs("u").single { it.id == att.jobId }
        assertEquals("falsified", jobAfter.outcome); assertEquals("docker", jobAfter.isolation)
        assertEquals("r".repeat(64), jobAfter.resultSha256); assertEquals(fp, jobAfter.requestFingerprint)
        // Duplicate result record is idempotent.
        val again = s.recordExecutorResult("u", att.jobId, "falsified", "obs", "out", "s".repeat(64), "i".repeat(64),
            "r".repeat(64), fp, "docker", 0.9, now = now + 4)
        assertTrue(again.first.ok); assertEquals(2, s.project("u", pid)!!.hypothesisVersion)
        assertEquals(1, s.project("u", pid)!!.attempts.size)
        // Share payload only after verified analysis, mentions tradeoff and silences after mark/no_tell.
        val analyzed = s.recordAnalysis("u", pid, att.id, "tradeoff", "Отложенные примеры: baseline 3 обрыва, ожидание 350 мс — 0 обрывов ценой задержки.",
            "revise_hypothesis", null, "Проверить на телефоне", now + 4, audit = sampleAudit(false))
        assertTrue(analyzed.first.ok)
        val payload = s.sharePayload("u", pid, now + 5)!!
        assertEquals("curiosity:${topic.id}", payload["sourceRef"])
        assertTrue(payload["text"]!!.contains("опровергнуто") || payload["text"]!!.contains("компромисс"))
        assertTrue(s.markUpdateShared("u", pid, now + 5) != null)
        assertNull(s.sharePayload("u", pid, now + 6))
        // Repeating the same attemptKey returns the same attempt/job and never recharges.
        val (dup, attDup) = s.startAttempt("u", pid, "Синтетический опыт", listOf("synthetic_sequences.json"), 20,
            "python pause_experiment.py", 1, 256, 20, 32, "real-key-1", now = now + 7)
        assertTrue(dup.ok); assertEquals(att.id, attDup!!.id); assertEquals(used, s.labConfig("u").usedUnits)
        // Owner forbid-tell makes the payload silent; stop marks stopped.
        assertTrue(s.ownerFeedback("u", st.id, "не рассказывай", now = now + 8).ok)
        assertNull(s.sharePayload("u", pid, now + 8))
        // Stale running recovery only touches jobs older than process creation, once.
        val (_, p2) = s.createProject("u", topic2.id, "Второй вопрос", "мотив", "гипотеза", "критерий", "стоп", now = now)
        val (_, a2) = s.startAttempt("u", p2!!.id, "Шаг", listOf("synthetic_sequences.json"), 20,
            "python pause_experiment.py", 1, 256, 20, 32, "real-key-2", now = now + 20)
        s.startLabJob("u", a2!!.jobId, now + 20)
        assertEquals(1, s.recoverStaleRunning("u", now + 21, now + 21))
        assertEquals(0, s.recoverStaleRunning("u", now + 21, now + 22))
        assertEquals("unknown", s.labJobs("u").single { it.id == a2.jobId }.status)
        assertEquals("unknown", s.project("u", p2.id)!!.attempts.single().status)
    }

    @Test fun stage10_partialCrashRecordIsFinalizedOnceWithoutLosingProvenance() {
        val store = MemoryStore(); val s = svc(store)
        assertTrue(s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 1, allowedMemoryMb = 256,
            allowedTimeoutSec = 30, allowedDiskMb = 32, budgetUnits = 20, now = now).ok)
        val (_, topic) = s.selfChooseTopic("u", now)
        val (_, project) = s.createProject("u", topic!!.id, "Вопрос о сбое", "м", "исходная гипотеза", "к", "с", now = now)
        val (_, att) = s.startAttempt("u", project!!.id, "Шаг", listOf("synthetic_sequences.json"), 20,
            "python pause_experiment.py", 1, 256, 20, 32, "partial-key", now = now)
        s.startLabJob("u", att!!.jobId, now)
        val fp = "a".repeat(64); val ss = "b".repeat(64); val ins = "c".repeat(64); val rs = "d".repeat(64)
        s.recordExecutorAccepted("u", att.jobId, fp, ss, ins, "docker", now)
        // Simulate a kill between the old two saves: job is done, attempt is still running/queued.
        val st = store.load("u")
        val ji = st.jobs.indexOfFirst { it.id == att.jobId }
        st.jobs[ji] = st.jobs[ji].copy(status = "done", outcome = "falsified", output = "saved result", updatedAt = now + 1)
        store.save("u", st)
        assertEquals("queued", s.project("u", project.id)!!.attempts.single().status)
        val used = s.labConfig("u").usedUnits
        val res = s.recordExecutorResult("u", att.jobId, "falsified", "obs", "result",
            ss, ins, rs, fp, "docker", 0.5, newHypothesis = "новая гипотеза", now = now + 2)
        assertTrue(res.first.ok)
        assertEquals(2, s.project("u", project.id)!!.hypothesisVersion)
        assertEquals("falsified", s.project("u", project.id)!!.attempts.single().status)
        assertEquals(rs, s.labJobs("u").single { it.id == att.jobId }.resultSha256)
        assertEquals(used, s.labConfig("u").usedUnits)
        // Repeating after finalization is idempotent.
        val again = s.recordExecutorResult("u", att.jobId, "falsified", "obs", "result",
            ss, ins, rs, fp, "docker", 0.5, newHypothesis = "не должна примениться", now = now + 3)
        assertTrue(again.first.ok)
        assertEquals(2, s.project("u", project.id)!!.hypothesisVersion)
        assertEquals(1, s.project("u", project.id)!!.attempts.size)
    }

    @Test fun stage11_exclusionBlankReimportReopenRemoteOpsGenerationResumeAndExperiments() {
        val store = MemoryStore(); val s = svc(store)
        // Blank/absent exclusion reference is rejected before any change and leaves independent topics intact.
        val (_, t1) = s.selfChooseTopic("u", now)
        val (_, t2) = s.selfChooseTopic("u", now)
        assertTrue(t1 != null && t2 != null)
        assertEquals(0, s.applyMemoryExclusion("u", "", now + 1))
        assertEquals(0, s.applyMemoryExclusion("u", "   ", now + 1))
        assertEquals("active", s.topic("u", t1!!.id)!!.status)
        assertEquals("active", s.topic("u", t2!!.id)!!.status)
        assertTrue(store.load("u").exclusions.isEmpty())

        // Exclusion of one memory source revokes only dependent topic and blocks re-import across service reopen.
        val (_, dep) = s.createTopic("u", "Зависимая тема", "conversation", "из беседы", originSourceRef = "conv:secret", now = now)
        assertTrue(s.applyMemoryExclusion("u", "conv:secret", now + 2) > 0)
        assertEquals("deleted", s.topic("u", dep!!.id)!!.status)
        val reopened = svc(store)
        // Same excluded source under a new title must not create a topic or publication.
        val (blockedTopic, _) = reopened.createTopic("u", "Новое название", "conversation", "переименовано", originSourceRef = "conv:secret", now = now + 3)
        assertFalse(blockedTopic.ok); assertEquals("source_excluded", blockedTopic.errorCode)
        val (okTopic, topic3) = reopened.createTopic("u", "Новая тема", "free_choice", "", now = now + 4)
        assertTrue(okTopic.ok)
        val (blockedSource, _) = reopened.addSource("u", topic3!!.id, "publication", "Переименованная публикация",
            "https://x.test/new", sourceRef = "conv:secret", note = "метка", now = now + 5)
        assertFalse(blockedSource.ok); assertEquals("source_excluded", blockedSource.errorCode)
        // Defense in depth: even a legacy row with excluded sourceRef is never in cloud digest.
        val legacy = store.load("u")
        legacy.sources += ResearchSource("src_legacy", "u", topic3.id, "publication", "Старый заголовок",
            url = "https://x.test/old", retrievedAt = now, note = "утечка", sourceRef = "conv:secret")
        store.save("u", legacy)
        assertFalse(reopened.cloudDigest("u", topic3.id, now + 6).contains("утечка"))
        assertFalse(reopened.cloudDigest("u", topic3.id, now + 6).contains("Старый заголовок"))

        // Provider hook: fifth sequential self-choice generates a new question outside the four seeds.
        val freshStore = MemoryStore(); val gs = svc(freshStore)
        repeat(4) { assertTrue(gs.selfChooseTopic("u", now + it).first.ok) }
        val unavailable = gs.selfChooseTopic("u", now + 5)
        assertFalse(unavailable.first.ok); assertEquals("no_available_interest", unavailable.first.errorCode)
        gs.questionPlanProvider = {
            QuestionPlan("Почему городские птицы меняют песню", "Как шум города влияет на песню птиц?",
                "Собственный вопрос после наблюдения за городскими записями", "Городской шум сдвигает частоту песни и снижает разборчивость.",
                "Сравнить частоты и долю искажённых песен в двух условиях", "Если данных о частоте недостаточно", "urban birdsong noise frequency",
                "Вернуться, когда появятся независимые измерения в тихих и шумных районах.", "test-model", "fake-model",
                "reqsha", "respsha", "{}")
        }
        val (genRes, genTopic) = gs.selfChooseTopic("u", now + 6)
        assertTrue(genRes.ok); assertTrue(genTopic!!.generated)
        assertEquals("test-model", genTopic.generationProvider)
        assertEquals("Как шум города влияет на песню птиц?", genTopic.question)
        val genProject = freshStore.load("u").projects.firstOrNull { it.topicId == genTopic.id }
        assertNotNull(genProject); assertEquals("Городской шум сдвигает частоту песни и снижает разборчивость.", genProject!!.hypothesis)
        // Pause with an explicit return condition resumes only when the condition time arrives.
        assertTrue(gs.pauseProject("u", genProject.id, "мало данных", "появились новые измерения", now + 10, resumeAt = now + 100).ok)
        assertTrue(gs.processDueResumes("u", now + 50).isEmpty())
        val resumed = gs.processDueResumes("u", now + 100)
        assertEquals(1, resumed.size)
        assertEquals("active", gs.project("u", genProject.id)!!.status)
        assertTrue(gs.projectJournal("u", genProject.id).any { it.kind == "resumed" && it.text.contains("по условию возврата") })

        // Remote intent durability: stop/cancel/forget queue pending operations and preserve job ids until executor confirms.
        assertTrue(s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 1, allowedMemoryMb = 256,
            allowedTimeoutSec = 30, allowedDiskMb = 32, budgetUnits = 30, now = now).ok)
        val (_, pA) = s.createProject("u", t1.id, "Независимый проект A", "м", "г", "к", "с", now = now)
        val (_, pB) = s.createProject("u", t2.id, "Зависимый проект B", "м", "г", "к", "с", now = now)
        val (_, aA) = s.startAttempt("u", pA!!.id, "шаг A", listOf("synthetic_sequences.json"), 20, "python pause_experiment.py", 1, 256, 20, 32, "kA", now = now)
        val (_, aB) = s.startAttempt("u", pB!!.id, "шаг B", listOf("synthetic_sequences.json"), 20, "python pause_experiment.py", 1, 256, 20, 32, "kB", now = now)
        s.startLabJob("u", aA!!.jobId, now); s.startLabJob("u", aB!!.jobId, now)
        assertTrue(s.stopProject("u", pB.id, now + 1).ok)
        val jobB = s.labJobs("u").single { it.id == aB.jobId }
        assertEquals("cancelled", jobB.status); assertEquals("pending", jobB.remoteState); assertEquals("cancel", jobB.remoteAction)
        assertTrue(s.pendingRemoteOps("u").any { it.jobId == aB.jobId && it.action == "cancel" })
        assertEquals("running", s.labJobs("u").single { it.id == aA.jobId }.status)
        // Stop-all queues cancel for the independent active job too and suspends research.
        assertTrue(s.stopAllResearch("u", now + 2) >= 1)
        val jobA = s.labJobs("u").single { it.id == aA.jobId }
        assertEquals("cancelled", jobA.status); assertEquals("pending", jobA.remoteState)
        val pendingA = s.pendingRemoteOps("u").first { it.jobId == aA.jobId }
        assertTrue(s.recordRemoteOp("u", pendingA.id, "confirmed", "http_200", now + 3).ok)
        assertEquals("confirmed", s.labJobs("u").single { it.id == aA.jobId }.remoteState)
        // Experiment draft/provenance + analysis revision with honest record.
        val (_, pC) = s.createProject("u", t2.id, "Эксперимент Афины", "м", "гипотеза 1", "критерий", "стоп", now = now)
        val code = "import json\nprint('ok')\nopen('inputs/experiment_input.json')\n"
        val input = "{\"n\": 10}"
        val (er, exp) = s.addExperiment("u", pC!!.id, "sample_exp", "план", "метод", code, input, "prov", "model", 1, "", now = now)
        assertTrue(er.ok)
        assertEquals(64, exp!!.scriptSha256.length)
        assertTrue(exp.code.contains("inputs/${exp.inputName}"))
        assertFalse(exp.code.contains("inputs/experiment_input.json"))
        assertTrue(s.markExperimentRegistered("u", exp.id, "", "").ok)
        assertEquals("registered", s.experiment("u", exp.id)!!.status)
        assertEquals("experiment_hash_mismatch", s.markExperimentRegistered("u", exp.id, "wronghash", "").errorCode)
        val (ar, updated) = s.recordAnalysis("u", pC.id, "att_missing", "review", "obs", "revise_hypothesis", "гипотеза 2", "шаг 2", now + 4)
        assertFalse(ar.ok) // no attempt yet, must not invent one
        assertEquals("гипотеза 1", s.project("u", pC.id)!!.hypothesis)
    }
}
