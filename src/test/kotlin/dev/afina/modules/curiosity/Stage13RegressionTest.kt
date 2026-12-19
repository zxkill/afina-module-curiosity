package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage13RegressionTest {
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()
        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
        fun raw(userId: String): String = rows[userId].orEmpty()
    }

    private var now = 1_800_000_000_000L
    private fun svc(store: CuriosityStore) = CuriosityService(store, clock = { now })

    private fun assertScrubbed(t: InterestTopic) {
        assertEquals("deleted", t.status)
        assertEquals("[удалённая тема]", t.title)
        assertEquals("", t.originNote)
        assertEquals("", t.originSourceRef)
        assertEquals("", t.lookupQuery)
        assertEquals("", t.seedKey)
        assertEquals("", t.question)
        assertEquals("", t.motivation)
        assertEquals("", t.hypothesis)
        assertEquals("", t.successCriteria)
        assertEquals("", t.stopCondition)
        assertEquals("", t.resumeCondition)
        assertTrue(t.privateTerms.isEmpty())
        assertFalse(t.generated)
        assertEquals("", t.generationProvider)
        assertEquals("", t.generationModel)
        assertEquals("", t.generationRequestSha256)
        assertEquals("", t.generationResponseSha256)
        assertEquals("", t.generationTraceJson)
    }

    @Test fun stage13_forgetAndExclusionScrubTopicFieldsAndDerivedData() {
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val forgetSecret = "СИНТЕТИЧЕСКАЯ-МЕТКА-ЗАБЫТЬ-13"
        val (_, ft) = s.createTopic(
            "u", "Тема $forgetSecret", "free_choice", "заметка $forgetSecret",
            originSourceRef = "ref-forget", now = now,
            lookupQuery = "lookup $forgetSecret", seedKey = "seed-$forgetSecret",
            question = "Вопрос $forgetSecret?", motivation = "Мотив $forgetSecret",
            hypothesis = "Гипотеза $forgetSecret", successCriteria = "Критерий $forgetSecret",
            stopCondition = "Стоп $forgetSecret", resumeCondition = "Возврат $forgetSecret",
            generated = true, generationProvider = "prov", generationModel = "model",
            generationRequestSha256 = "a".repeat(64), generationResponseSha256 = "b".repeat(64),
            generationTraceJson = "{\"label\":\"$forgetSecret\"}",
        )
        val topicId = ft!!.id
        s.addPrivateBoundary("u", topicId, forgetSecret, now = now)
        s.addSource("u", topicId, "publication", "Источник $forgetSecret", "https://forget.test",
            note = "заметка $forgetSecret", sourceRef = "ref-forget", now = now)
        val (_, fp) = s.createProject("u", topicId, "Проект $forgetSecret", "мотив $forgetSecret",
            "гипотеза $forgetSecret", "критерий $forgetSecret", "стоп $forgetSecret", now = now)
        val pid = fp!!.id
        s.addExperiment("u", pid, "forget_exp", "план $forgetSecret", "метод $forgetSecret",
            "print('$forgetSecret')", "{}", "prov", "model", 1, "", now = now)
        val (_, att) = s.startAttempt("u", pid, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "fkey", now = now)
        s.recordAttemptOutcome("u", pid, att!!.id, "success", "наблюдение", output = "output $forgetSecret", now = now)
        assertTrue(s.ownerFeedback("u", topicId, "забудь", reason = "ref-forget", now = now + 1).ok)

        val exSecret = "СИНТЕТИЧЕСКАЯ-МЕТКА-ИСКЛЮЧЕНИЯ-13"
        val (_, et) = s.createTopic(
            "u", "Тема $exSecret", "conversation", "заметка $exSecret",
            originSourceRef = " r2 ", now = now + 2,
            lookupQuery = "lookup $exSecret", seedKey = "seed-$exSecret",
            question = "Вопрос $exSecret?", motivation = "Мотив $exSecret",
            hypothesis = "Гипотеза $exSecret", successCriteria = "Критерий $exSecret",
            stopCondition = "Стоп $exSecret", resumeCondition = "Возврат $exSecret",
            generated = true, generationProvider = "prov", generationModel = "model",
            generationRequestSha256 = "c".repeat(64), generationResponseSha256 = "d".repeat(64),
            generationTraceJson = "{\"label\":\"$exSecret\"}",
        )
        val exTopicId = et!!.id
        s.addPrivateBoundary("u", exTopicId, exSecret, now = now + 2)
        s.addSource("u", exTopicId, "publication", "Источник $exSecret", "https://exclude.test",
            note = "заметка $exSecret", sourceRef = "r2", now = now + 2)
        val (_, ep) = s.createProject("u", exTopicId, "Проект $exSecret", "мотив $exSecret",
            "гипотеза $exSecret", "критерий $exSecret", "стоп $exSecret", now = now + 2)
        val epId = ep!!.id
        s.addExperiment("u", epId, "exclude_exp", "план $exSecret", "метод $exSecret",
            "print('$exSecret')", "{}", "prov", "model", 1, "", now = now + 2)
        val (_, eatt) = s.startAttempt("u", epId, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "ekey", now = now + 2)
        s.recordAttemptOutcome("u", epId, eatt!!.id, "success", "наблюдение", output = "output $exSecret", now = now + 2)
        assertTrue(s.applyMemoryExclusion("u", " r2 ", now + 3) > 0)

        val reopened = svc(store)
        val reloaded = store.load("u")
        assertScrubbed(reopened.topic("u", topicId)!!)
        assertScrubbed(reopened.topic("u", exTopicId)!!)
        assertNull(reopened.project("u", pid))
        assertNull(reopened.project("u", epId))
        assertTrue(reloaded.sources.none { it.topicId == topicId || it.topicId == exTopicId || it.sourceRef == "r2" })
        assertTrue(reloaded.experiments.none { it.projectId == pid || it.projectId == epId })
        val allState = store.raw("u")
        assertFalse("forget label leaked: $allState", allState.contains(forgetSecret))
        assertFalse("exclusion label leaked: $allState", allState.contains(exSecret))
        // Other users are isolated.
        assertTrue(reopened.listTopics("other").isEmpty())
    }

    @Test fun stage13_sourceRefIsNormalizedAndOrphanRetellingIsNotPromoted() {
        val store = MemoryStore(); val s = svc(store)
        val (_, topic) = s.createTopic("u", "Тема с источником", "conversation", "", originSourceRef = "r2", now = now)
        assertTrue(s.applyMemoryExclusion("u", " r2 ", now + 1) > 0)
        val reopened = svc(store)
        val (blockedTopic, _) = reopened.createTopic("u", "Переименованная тема", "conversation", "",
            originSourceRef = " r2 ", now = now + 2)
        assertFalse(blockedTopic.ok)
        assertEquals("source_excluded", blockedTopic.errorCode)
        val (_, freeTopic) = reopened.createTopic("u", "Свободная тема", "free_choice", "", now = now + 3)
        val (blockedSource, _) = reopened.addSource("u", freeTopic!!.id, "publication", "Новая публикация",
            "https://new.test", sourceRef = " r2 ", now = now + 4)
        assertFalse(blockedSource.ok)
        assertEquals("source_excluded", blockedSource.errorCode)
        assertTrue(reopened.isSourceExcluded("u", " r2 "))

        // Original and retelling have different sourceRefs; retelling must not become canonical after original removal.
        val (_, t2) = reopened.createTopic("u", "Тема с пересказом", "free_choice", "", now = now + 5)
        val tid = t2!!.id
        val (_, original) = reopened.addSource("u", tid, "publication", "Оригинал", "https://orig.test",
            sourceRef = "orig-ref", now = now + 5)
        val (_, retelling) = reopened.addSource("u", tid, "retelling", "Пересказ", "https://retell.test",
            retellsSourceId = original!!.id, sourceRef = "retell-ref", now = now + 5)
        val (_, independent) = reopened.addSource("u", tid, "publication", "Независимая", "https://ind.test",
            sourceRef = "ind-ref", now = now + 5)
        val (_, tOther) = reopened.createTopic("u", "Другая тема с пересказом", "free_choice", "", now = now + 5)
        val (_, crossRetelling) = reopened.addSource("u", tOther!!.id, "summary", "Сводка в другой теме",
            "https://cross.test", retellsSourceId = original.id, sourceRef = "cross-ref", now = now + 5)
        val (_, crossIndependent) = reopened.addSource("u", tOther.id, "publication", "Независимая в другой теме",
            "https://cross-ind.test", sourceRef = "cross-ind-ref", now = now + 5)
        assertTrue(reopened.applyMemoryExclusion("u", " orig-ref ", now + 6) > 0)
        val after = svc(store)
        assertNull(after.openSource("u", original.id))
        assertNull("retelling must not be returned as canonical", after.openSource("u", retelling!!.id))
        assertNull("cross-topic retelling of excluded original must be revoked", after.openSource("u", crossRetelling!!.id))
        assertNotNull(after.openSource("u", independent!!.id))
        assertNotNull(after.openSource("u", crossIndependent!!.id))
        val digest = after.cloudDigest("u", tid, now + 7)
        assertFalse(digest.contains("Пересказ"))
        assertTrue(digest.contains("Независимая"))
        assertTrue(store.load("u").sources.none { it.id == retelling.id || it.id == crossRetelling.id })
        // A legacy orphan retelling whose canonical row is already gone is never exposed as a new original.
        val legacyState = store.load("u")
        legacyState.sources += ResearchSource(
            "src_orphan_legacy", "u", tid, "retelling", "Сиротский пересказ", "https://orphan.test",
            retrievedAt = now, canonicalSourceId = "src_missing_parent", sourceRef = "orphan-ref",
        )
        store.save("u", legacyState)
        assertNull(after.openSource("u", "src_orphan_legacy"))
        assertFalse(after.cloudDigest("u", tid, now + 8).contains("Сиротский пересказ"))
    }

    @Test fun stage13_requestPreparationAfterReopenUsesTestProviderAndExcludesClosedData() {
        val store = MemoryStore(); val s = svc(store)
        val forgotLabel = "ЗАКРЫТАЯ-МЕТКА-ЗАПРОС-ЗАБЫТЬ"
        val excludedLabel = "ЗАКРЫТАЯ-МЕТКА-ЗАПРОС-ИСКЛЮЧИТЬ"
        val boundarySecret = "ЛИЧНАЯ-ДЕТАЛЬ-ГРАНИЦЫ-13"
        val (_, ft) = s.createTopic(
            "u", "Тема $forgotLabel", "conversation", "заметка $forgotLabel",
            question = "Вопрос $forgotLabel?", motivation = "Мотив $forgotLabel",
            hypothesis = "Гипотеза $forgotLabel", successCriteria = "Критерий $forgotLabel",
            now = now,
        )
        val (_, fp) = s.createProject("u", ft!!.id, "Проект $forgotLabel", "мотив $forgotLabel",
            "гипотеза $forgotLabel", "критерий $forgotLabel", "стоп", now = now)
        assertNotNull(fp)
        assertTrue(s.ownerFeedback("u", ft.id, "забудь", now = now + 1).ok)

        val (_, et) = s.createTopic(
            "u", "Тема $excludedLabel", "conversation", "заметка $excludedLabel",
            originSourceRef = "conv:secret-13", question = "Вопрос $excludedLabel?",
            hypothesis = "Гипотеза $excludedLabel", successCriteria = "Критерий $excludedLabel", now = now + 2,
        )
        assertTrue(s.applyMemoryExclusion("u", " conv:secret-13 ", now = now + 3) > 0)
        assertEquals("deleted", s.topic("u", et!!.id)!!.status)

        val (_, safeTopic) = s.createTopic("u", "Открытая тема для запроса", "free_choice", "",
            question = "Как проверить перенос на синтетике?", hypothesis = "Синтетика выявляет ошибку.",
            successCriteria = "Есть числовой критерий.", now = now + 4)
        assertTrue(s.addPrivateBoundary("u", safeTopic!!.id, boundarySecret, now = now + 5).ok)

        val reopened = svc(store)
        val ctx = reopened.questionRequestContext("u")
        assertTrue(ctx.existingQuestions.any { it.contains("Как проверить перенос") })
        assertTrue(ctx.existingQuestions.none { it.contains(forgotLabel) || it.contains(excludedLabel) })
        assertTrue(ctx.existingTitles.none { it.contains(forgotLabel) || it.contains(excludedLabel) })
        assertTrue(ctx.journal.none { it.contains(forgotLabel) || it.contains(excludedLabel) })
        val observations = listOf("наблюдение памяти: $boundarySecret важно")
            .map { reopened.sanitizeForRequest("u", it) }
        // Deterministic test provider captures the complete constructed request instead of calling any network model.
        var capturedSystem = ""; var capturedUser = ""; var providerCalls = 0
        val testProvider: (PromptText) -> GeneratedQuestion = { prompt ->
            providerCalls++
            capturedSystem = prompt.system; capturedUser = prompt.user
            GeneratedQuestion(
                "Синтетический вопрос после перезапуска", "Как перепроверить синтетический порог?",
                "Проверка тестовым провайдером", "Порог можно проверить на независимых данных.",
                "Сравнить recall и задержку", "Если данных мало", "synthetic threshold validation",
                "Вернуться после независимых данных.",
            )
        }
        val prompt = AthenaAgent.buildQuestionPrompt(ctx.existingTitles, ctx.existingQuestions, observations, ctx.journal)
        val plan = testProvider(prompt)
        assertEquals(1, providerCalls)
        assertEquals("Синтетический вопрос после перезапуска", plan.title)
        val fullRequest = capturedSystem + "\n---\n" + capturedUser
        assertFalse(fullRequest.contains(forgotLabel))
        assertFalse(fullRequest.contains(excludedLabel))
        assertFalse(fullRequest.contains(boundarySecret))
        assertTrue(capturedUser.contains("Открытая тема для запроса"))
        assertTrue(capturedUser.contains("Как перепроверить") || capturedUser.contains("Как проверить перенос"))
        // Sources visible for request/UI paths also exclude revoked/orphan rows.
        assertTrue(reopened.listSources("u").none { it.title.contains(forgotLabel) || it.title.contains(excludedLabel) })
    }

    private fun evidenceJson(variants: String, extra: String = ""): String = """
        {
          "outcome": "success",
          "metrics": {"accuracy": 1.0, "latency_ms": 12.5},
          "observation": "synthetic",
          "evidence": {
            "hypothesis_check": "checked against predeclared criterion",
            "metric_definitions": {"accuracy": "(tp+tn)/(positives+negatives)", "latency_ms": "mean measured latency"},
            "units": {"accuracy": "fraction", "latency_ms": "ms"},
            "measurement_protocol": {"feature": "synthetic score", "label": "truth", "split": "fixed holdout",
              "latency_measured_on": "tp", "latency_imputed_on": "fn", "latency_measured_unit": "ms",
              "latency_metric_basis": "detected_only"},
            "variants": $variants,
            "criterion": {"all_of": [{"metric": "accuracy", "op": ">=", "value": 0.9}],
              "success_outcome": "success", "failure_outcome": "falsified"},
            "comparisons": [],
            "label_independence": {"labels_independent_from_feature": false, "note": "labels depend on the feature"},
            "counterexamples": ["an edge case was checked"],
            "applicability": "synthetic data only",
            "tradeoffs": [],
            "claims": ["criterion satisfied"]
            $extra
          }
        }
    """.trimIndent()

    @Test fun stage13_experimentAuditRequiresEvidenceAndBlocksUnsupportedConfirm() {
        // Legacy B-like result: no evidence block; latency_ms_350 equals threshold with positives > 0.
        val legacy = Json.parseToJsonElement("""
            {"ok":true,"metrics":{"outcome":"success","observation":"compromise confirmed",
             "metrics":{"false_stops_200":2216,"false_stops_350":25,"holdout_n":10000,
                        "latency_ms_200":212.27,"latency_ms_350":350.0,"true_stops":195}}}
        """.trimIndent()).jsonObject
        val legacyAudit = ExperimentEvaluator.audit(legacy, "latencies.append(delay if fired else th)", "{}")
        assertFalse(legacyAudit.evidencePresent)
        assertFalse(legacyAudit.canConfirm)
        assertTrue(legacyAudit.blockers.any { it == "evidence_missing" })
        assertTrue(legacyAudit.blockers.any { it.startsWith("missed_events") })
        assertTrue(legacyAudit.notes.any { it.contains("latency_ms_350") && it.contains("350") })
        assertEquals("needs_more_data", legacyAudit.recommendedDecision)

        // B-like evidence with 40/195 tp, 155 fn, all missed latency imputed at threshold, zero recall at 350 and tradeoff.
        val flawedVariants = """
            {
              "200": {"positives":195,"negatives":9805,"tp":40,"fn":155,"fp":2216,"tn":7589,
                      "latency_measured_n":40,"latency_imputed_n":155,"latency_imputation_rule":"threshold for missed"},
              "350": {"positives":195,"negatives":9805,"tp":0,"fn":195,"fp":25,"tn":9780,
                      "latency_measured_n":0,"latency_imputed_n":195,"latency_imputation_rule":"threshold for missed"}
            }
        """.trimIndent()
        val flawedResult = Json.parseToJsonElement("""
            {"metrics":{"outcome":"success","observation":"declared success","metrics":{"false_stops_200":2216,"false_stops_350":25},
             "evidence":{
               "hypothesis_check":"threshold reduces false stops",
               "metric_definitions":{"false_stops":"fp","latency_ms":"mean over all positives"},
               "variants":$flawedVariants,
               "comparisons":[
                 {"metric":"false_stops","baseline":2216,"candidate":25,"better":"lower"},
                 {"metric":"recall","baseline":0.205,"candidate":0.0,"better":"higher"}
               ],
               "label_independence":{"labels_independent_from_feature":true,"note":"labels generated independently of delay"},
               "counterexamples":["true stop with pause below threshold is missed","non-stop with long pause is a false alarm"],
               "applicability":"synthetic only, not Core/phone",
               "tradeoffs":["fewer false stops but zero recall and imputed latency"],
               "claims":["false stops reduced 2216 -> 25"]
             }}}
        """.trimIndent()).jsonObject
        val flawedAudit = ExperimentEvaluator.audit(flawedResult)
        assertFalse(flawedAudit.canConfirm)
        assertTrue(flawedAudit.blockers.any { it.startsWith("zero_recall") })
        assertTrue(flawedAudit.blockers.any { it.startsWith("imputed_latency") })
        assertTrue(flawedAudit.blockers.any { it == "all_latency_imputed:350" })
        assertTrue(flawedAudit.blockers.any { it == "tradeoff_improvement_with_regression" })
        assertTrue(flawedAudit.blockers.any { it == "labels_independent_of_feature" })
        assertEquals(0.0, flawedAudit.derived["recall_350"]!!, 1e-9)
        assertEquals(40.0 / 195.0, flawedAudit.derived["recall_200"]!!, 1e-9)

        // Service refuses confirm even if model returns it, then stores honest revision with audit/analysis fields.
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Проверка доказательств", "free_choice", "", now = now)
        val (_, project) = s.createProject("u", topic!!.id, "Вопрос", "мотив", "гипотеза 1", "критерий", "стоп", now = now)
        val pid = project!!.id
        val (_, attempt) = s.startAttempt("u", pid, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "audit-key", now = now)
        s.recordAttemptOutcome("u", pid, attempt!!.id, "success", "заявленный успех", now = now)
        val blocked = s.recordAnalysis("u", pid, attempt.id, "review", "declared success", "confirm", null, "next",
            now = now + 1, audit = flawedAudit, reviewJson = "{\"decision\":\"confirm\"}")
        assertFalse(blocked.first.ok); assertEquals("confirm_not_supported", blocked.first.errorCode)
        assertEquals("гипотеза 1", s.project("u", pid)!!.hypothesis)
        assertEquals("", s.project("u", pid)!!.attempts.single().analysisDecision)
        val revised = s.recordAnalysis("u", pid, attempt.id, "recall is zero and latency is imputed", "На 350 мс recall=0/195, задержка вменена пропущенным; вывод не подтверждён.",
            "revise_hypothesis", "Порог нужно проверять по recall и измеренной задержке обнаруженных событий, а не по общему среднему с вменёнными значениями.",
            "Собрать независимую разметку и измерить обнаруженные события.", now = now + 2, audit = flawedAudit, reviewJson = "{\"decision\":\"revise_hypothesis\"}")
        assertTrue(revised.first.ok)
        val stored = s.project("u", pid)!!
        assertEquals("revise_hypothesis", stored.attempts.single().analysisDecision)
        assertTrue(stored.attempts.single().analysisAuditJson.contains("zero_recall:350"))
        assertTrue(stored.attempts.single().analysisReviewJson.contains("revise_hypothesis"))
        assertEquals(2, stored.hypothesisVersion)
        assertTrue(stored.hypothesis.contains("recall"))
    }

    @Test fun stage13_experimentAuditTradeoffInconsistentCountsAndConfirmableEvidence() {
        // Complete, consistent, measured evidence can confirm; inconsistent counts cannot.
        val goodVariants = """{"default":{"positives":100,"negatives":900,"tp":100,"fn":0,"fp":0,"tn":900,
            "latency_measured_n":100,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
        val good = Json.parseToJsonElement(evidenceJson(goodVariants)).jsonObject
        val goodAudit = ExperimentEvaluator.audit(good)
        assertTrue(goodAudit.blockers.toString(), goodAudit.canConfirm)
        assertEquals("confirm", goodAudit.recommendedDecision)

        val badVariants = """{"default":{"positives":100,"negatives":900,"tp":95,"fn":10,"fp":10,"tn":890,
            "latency_measured_n":95,"latency_imputed_n":5,"latency_imputation_rule":"missing counted as threshold"}}"""
        val inconsistent = Json.parseToJsonElement(evidenceJson(badVariants)).jsonObject
        val incAudit = ExperimentEvaluator.audit(inconsistent)
        assertFalse(incAudit.canConfirm)
        assertTrue(incAudit.blockers.contains("inconsistent_positives:default"))
        assertTrue(incAudit.blockers.contains("latency_imputed_n_mismatch:default:imputed=5!=fn=10"))

        // Another example where one metric improves while another worsens but counts are otherwise clean.
        val tradeoffText = evidenceJson(goodVariants)
            .replace("\"comparisons\": [],",
                "\"comparisons\": [{\"metric\":\"coverage\",\"baseline\":0.70,\"candidate\":0.90,\"better\":\"higher\"},{\"metric\":\"latency_ms\",\"baseline\":100,\"candidate\":180,\"better\":\"lower\"}],")
            .replace("\"tradeoffs\": [],", "\"tradeoffs\": [\"coverage +0.20, latency +80 ms\"],")
        val tradeoff = Json.parseToJsonElement(tradeoffText).jsonObject
        val tAudit = ExperimentEvaluator.audit(tradeoff)
        assertFalse(tAudit.canConfirm)
        assertTrue(tAudit.tradeoffDetected)
        assertTrue(tAudit.blockers.any { it == "tradeoff_improvement_with_regression" })
        assertTrue(tAudit.tradeoffs.any { it.contains("latency_ms") })
        assertEquals("revise_hypothesis", tAudit.recommendedDecision)

        // Service accepts honest revision for tradeoff and stores it; confirm on good evidence succeeds.
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Компромисс метрик", "free_choice", "", now = now)
        val (_, p) = s.createProject("u", topic!!.id, "Вопрос", "мотив", "гипотеза 1", "критерий", "стоп", now = now)
        val pid = p!!.id
        val (_, att) = s.startAttempt("u", pid, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "tr-key", now = now)
        s.recordAttemptOutcome("u", pid, att!!.id, "success", "исход", now = now)
        val rejected = s.recordAnalysis("u", pid, att.id, "review", "obs", "confirm", null, "next", now = now + 1, audit = tAudit)
        assertFalse(rejected.first.ok)
        val fixed = s.recordAnalysis("u", pid, att.id, "tradeoff", "Покрытие выросло, но задержка ухудшилась: это компромисс.", "revise_hypothesis",
            "Гипотеза о бесплатном улучшении опровергнута компромиссом: покрытие растёт ценой задержки.", "Проверить приемлемость задержки на устройстве.",
            now = now + 2, audit = tAudit)
        assertTrue(fixed.first.ok)
        assertTrue(s.project("u", pid)!!.hypothesis.contains("компромисс"))
        val (_, att2) = s.startAttempt("u", pid, "шаг 2", emptyList(), 20, "python exp2.py", 1, 256, 20, 32, "tr-key-2", now = now + 3)
        s.recordAttemptOutcome("u", pid, att2!!.id, "success", "ок", now = now + 3)
        val conf = s.recordAnalysis("u", pid, att2.id, "good evidence", "Метрики согласованы, ошибки и задержка измерены.", "confirm", null, "Закрыть.", now = now + 4, audit = goodAudit)
        assertTrue(conf.first.ok)
        assertEquals("confirm", s.project("u", pid)!!.attempts.first { it.id == att2.id }.analysisDecision)
    }

    @Test fun stage13_promptsRequestEvidenceCounterexamplesAndSelfCritique() {
        val author = AthenaAgent.buildAuthorExperimentPrompt("Q", "H", "C", "S", emptyList(), emptyList(), "")
        assertTrue(author.user.contains("evidence"))
        assertTrue(author.user.contains("variants"))
        assertTrue(author.user.contains("label_independence"))
        assertTrue(author.user.contains("counterexamples"))
        assertTrue(author.user.contains("tradeoffs"))
        assertTrue(author.user.contains("latency_measured_n"))
        assertTrue(author.user.contains("latency_imputed_n"))
        val audit = ExperimentEvaluator.audit(Json.parseToJsonElement("""{"metrics":{"outcome":"success"}}""").jsonObject)
        val analysis = AthenaAgent.buildExperimentAnalysisPrompt("Q", "H", "C", "P", "M", "CODE_MARKER_13", "{\"seed\":1}", "{\"outcome\":\"success\"}", audit.summary())
        assertTrue(analysis.user.contains("CODE_MARKER_13"))
        assertTrue(analysis.user.contains("\"seed\":1"))
        assertTrue(analysis.user.contains("аудит"))
        assertTrue(analysis.user.contains("пропущенные"))
        assertTrue(analysis.user.contains("вменённ"))
        assertTrue(analysis.user.contains("независимы"))
        assertTrue(analysis.user.contains("контрпример"))
        assertTrue(analysis.user.contains("компромисс"))
        val revision = AthenaAgent.buildPatchRevisionPrompt(
            "P", "C", "StopPhrase.kt", "BASELINE_SOURCE_13", "{\"rationale\":\"prev\"}", "known regression diagnostics",
        )
        assertTrue(revision.user.contains("BASELINE_SOURCE_13"))
        assertTrue(revision.user.contains("контрпример"))
        assertTrue(revision.user.contains("4 новых"))
    }
}
