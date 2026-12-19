package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Section-20 acceptance: derived metric provenance, publication gating and Athena's scope self-critique. */
class Stage20AcceptanceTest {
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()
        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
        fun raw(userId: String): String = rows.getValue(userId)
        fun putRaw(userId: String, value: String) { rows[userId] = value }
    }

    private var now = 1_806_000_000_000L
    private fun svc(store: CuriosityStore = MemoryStore()) = CuriosityService(store, clock = { now })

    private fun audit(raw: String): ExperimentAudit =
        ExperimentEvaluator.audit(Json.parseToJsonElement(raw).jsonObject, "stage20", "{}")

    private fun baseVariants(
        controlFp: Int = 3, candidateFp: Int = 0,
        controlNeg: Int = 140, candidateNeg: Int = 140,
    ): String = """{
      "control":{"positives":60,"negatives":$controlNeg,"tp":60,"fn":0,"fp":$controlFp,"tn":${controlNeg - controlFp},"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
      "candidate":{"positives":60,"negatives":$candidateNeg,"tp":60,"fn":0,"fp":$candidateFp,"tn":${candidateNeg - candidateFp},"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
    }"""

    private fun derivedResult(
        outcome: String = "success",
        metrics: String,
        variants: String = baseVariants(),
        definitions: String,
        units: String = """{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms","fpr_reduction":"fraction","fpr_mean":"fraction"}""",
        criterion: String,
        protocol: String = """{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}""",
    ): ExperimentAudit = audit("""{
        "outcome":"$outcome","metrics":$metrics,"observation":"stage20 derived case","evidence":{
          "hypothesis_check":"predeclared numeric criterion checked against code and counts",
          "metric_definitions":$definitions,"units":$units,"measurement_protocol":$protocol,
          "variants":$variants,"criterion":$criterion,"comparisons":[],
          "label_independence":{"labels_independent_from_feature":false},
          "counterexamples":["boundary and zero denominator"],"applicability":"synthetic only","tradeoffs":[]}}
    """)

    private val redDefs = """{"fpr":"fp/(fp+tn) fraction","rec":"tp/(tp+fn) fraction","lat":"mean measured ms on tp","fpr_reduction":"(fpr_control - fpr_candidate) / fpr_control"}"""
    private val meanDefs = """{"fpr":"fp/(fp+tn) fraction","rec":"tp/(tp+fn) fraction","lat":"mean measured ms on tp","fpr_mean":"(fpr_control + fpr_candidate) / 2"}"""
    private val redCrit = """{"all_of":[{"metric":"fpr_reduction","op":">=","value":0.15},{"metric":"rec_candidate","op":">=","value":0.95},{"metric":"lat_candidate","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"}"""
    private val meanCrit = """{"all_of":[{"metric":"fpr_mean","op":"<=","value":0.02},{"metric":"rec_candidate","op":">=","value":0.95},{"metric":"lat_candidate","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"}"""

    @Test fun stage20_derived_metrics_are_recomputed_not_trusted_by_name() {
        // Honest reduction 3/140 -> 0/140 is 100% and passes; arbitrary declared value is verified from formula.
        val trueRed = derivedResult(
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0,"lat_candidate":42.5,"fpr_reduction":1.0}""",
            definitions = redDefs, criterion = redCrit,
        )
        assertTrue(trueRed.blockers.toString(), trueRed.canConfirm)
        assertTrue(trueRed.publishable)
        assertEquals(1.0, trueRed.verifiedMetrics["fpr_reduction"]!!, 1e-12)
        assertTrue(trueRed.metricChecks["fpr_reduction"]!!.startsWith("derived;verified="))

        // Same formula, candidate 70/140=0.5, declared improvement 1.0 is false: recomputed reduction is -22.33.
        val falseRed = derivedResult(
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.5,"rec_candidate":1.0,"lat_candidate":42.5,"fpr_reduction":1.0}""",
            variants = baseVariants(controlFp = 3, candidateFp = 70),
            definitions = redDefs, criterion = redCrit,
        )
        assertFalse(falseRed.canConfirm)
        assertFalse(falseRed.publishable)
        assertNull(falseRed.criterionPassed)
        assertTrue(falseRed.conflictDetected)
        assertEquals(-22.333333333333336, falseRed.verifiedMetrics["fpr_reduction"]!!, 1e-9)
        assertTrue(falseRed.blockers.any { it.startsWith("derived_inconsistent_with_declared:fpr_reduction") })
        assertTrue(falseRed.blockers.contains("criterion_failed:fpr_reduction >= 0.15"))
        assertTrue(falseRed.blockers.contains("outcome_contradicts_criterion"))
        assertTrue(falseRed.dataBlockers.isNotEmpty())

        // Mean formula declared 0 instead of (3/140 + 70/140)/2 = 0.2607: blocked, criterion false.
        val falseMean = derivedResult(
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.5,"rec_candidate":1.0,"lat_candidate":42.5,"fpr_mean":0.0}""",
            variants = baseVariants(controlFp = 3, candidateFp = 70),
            definitions = meanDefs, criterion = meanCrit,
        )
        assertFalse(falseMean.canConfirm)
        assertFalse(falseMean.publishable)
        assertNull(falseMean.criterionPassed)
        assertEquals(0.26071428571428573, falseMean.verifiedMetrics["fpr_mean"]!!, 1e-12)
        assertTrue(falseMean.blockers.any { it.startsWith("derived_inconsistent_with_declared:fpr_mean") })
        assertTrue(falseMean.blockers.contains("criterion_failed:fpr_mean <= 0.02"))

        // Correct reduction 3/140 -> 2/140 is 33.33% and passes; honest negative derived reduction stays a valid falsification.
        val honestRed = derivedResult(
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.0143,"rec_candidate":1.0,"lat_candidate":42.5,"fpr_reduction":0.333}""",
            variants = baseVariants(controlFp = 3, candidateFp = 2),
            definitions = redDefs, criterion = redCrit,
        )
        assertTrue(honestRed.blockers.toString(), honestRed.canConfirm)
        assertEquals(1.0 / 3.0, honestRed.verifiedMetrics["fpr_reduction"]!!, 1e-12)
        val honestNegative = derivedResult(
            outcome = "falsified",
            metrics = """{"fpr_control":0.05,"fpr_candidate":0.1,"rec_candidate":1.0,"lat_candidate":42.5,"fpr_reduction":-1.0}""",
            variants = baseVariants(controlFp = 6, candidateFp = 12, controlNeg = 120, candidateNeg = 120),
            definitions = redDefs, criterion = redCrit,
        )
        assertFalse(honestNegative.canConfirm)
        assertTrue(honestNegative.publishable)
        assertTrue(honestNegative.dataBlockers.isEmpty())
        assertFalse(honestNegative.criterionPassed ?: true)
        assertEquals(-1.0, honestNegative.verifiedMetrics["fpr_reduction"]!!, 1e-12)
        assertEquals("revise_hypothesis", honestNegative.recommendedDecision)
    }

    @Test fun stage20_derived_nested_names_rounding_and_both_sides() {
        val vars = """{
          "north":{"positives":12,"negatives":6,"tp":12,"fn":0,"fp":1,"tn":5,"latency_measured_n":12,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
          "south":{"positives":12,"negatives":6,"tp":12,"fn":0,"fp":0,"tn":6,"latency_measured_n":12,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
        }"""
        val defs = """{
          "fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)",
          "score_combined":"(fpr_north + fpr_south) / 2",
          "relative_gap":"(fpr_north - fpr_south) / fpr_north"
        }"""
        val units = """{"fpr_north":"fraction","fpr_south":"fraction","rec_north":"fraction","score_combined":"fraction","relative_gap":"fraction"}"""
        val crit = """{"all_of":[
          {"metric":"score_combined","op":"<=","other_metric":"fpr_north"},
          {"metric":"relative_gap","op":">=","value":0.5},
          {"metric":"rec_north","op":">=","value":0.99}
        ],"success_outcome":"success","failure_outcome":"falsified"}"""
        // Derived metrics listed before their base dependencies; justified 4-digit rounding.
        val ok = derivedResult(
            variants = vars,
            metrics = """{"score_combined":0.0833,"relative_gap":1.0,"fpr_north":0.1667,"fpr_south":0.0,"rec_north":1.0}""",
            definitions = defs, units = units, criterion = crit,
        )
        assertTrue(ok.blockers.toString(), ok.canConfirm)
        assertEquals(1.0 / 6.0, ok.verifiedMetrics["fpr_north"]!!, 1e-12)
        assertEquals(1.0 / 12.0, ok.verifiedMetrics["score_combined"]!!, 1e-12)
        assertEquals(1.0, ok.verifiedMetrics["relative_gap"]!!, 1e-12)

        val badRounding = derivedResult(
            variants = vars,
            metrics = """{"score_combined":0.09,"relative_gap":1.0,"fpr_north":0.1667,"fpr_south":0.0,"rec_north":1.0}""",
            definitions = defs, units = units, criterion = crit,
        )
        assertFalse(badRounding.canConfirm)
        assertFalse(badRounding.publishable)
        assertTrue(badRounding.blockers.any { it.startsWith("derived_inconsistent_with_declared:score_combined") })
    }

    @Test fun stage20_derived_unknown_units_zero_denominator_cycle_and_missing_data_keep_question_open() {
        val baseMetrics = """{"fpr_control":0.0214,"rec_candidate":1.0,"lat_candidate":42.5,"bad":0.5}"""
        val critBad = """{"all_of":[{"metric":"bad","op":">=","value":0.1}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val cases = listOf(
            "unknown operation" to derivedResult(
                metrics = baseMetrics,
                definitions = """{"fpr":"fp/(fp+tn)","bad":"magic(fpr_control)"}""",
                criterion = critBad,
                outcome = "success",
            ),
            "unknown syntax" to derivedResult(
                metrics = baseMetrics,
                definitions = """{"fpr":"fp/(fp+tn)","bad":"fpr_control ** 2"}""",
                criterion = critBad,
            ),
            "zero denominator" to derivedResult(
                metrics = baseMetrics,
                definitions = """{"fpr":"fp/(fp+tn)","bad":"fpr_control / (fpr_control - fpr_control)"}""",
                criterion = critBad,
            ),
            "missing dependency" to derivedResult(
                metrics = baseMetrics,
                definitions = """{"fpr":"fp/(fp+tn)","bad":"fpr_control + missing_value"}""",
                criterion = critBad,
            ),
            "cycle" to derivedResult(
                metrics = """{"fpr_control":0.0214,"rec_candidate":1.0,"lat_candidate":42.5,"bad":0.5,"bad2":0.1}""",
                definitions = """{"fpr":"fp/(fp+tn)","bad":"bad2 + 1","bad2":"bad + 1"}""",
                criterion = critBad,
            ),
            "incompatible formula units" to derivedResult(
                metrics = """{"fpr_control":0.0214,"lat_candidate":42.5,"rec_candidate":1.0,"bad":0.5}""",
                definitions = """{"fpr":"fp/(fp+tn)","bad":"fpr_control + lat_candidate"}""",
                criterion = critBad,
            ),
        )
        for ((label, a) in cases) {
            assertFalse("$label must not confirm: ${a.blockers}", a.canConfirm)
            assertFalse("$label must not publish: ${a.blockers}", a.publishable)
            assertNull("$label criterion must stay undecided: ${a.blockers}", a.criterionPassed)
            assertEquals("$label must stay open: ${a.blockers}", "needs_more_data", a.recommendedDecision)
            assertTrue("$label must name derived provenance blocker: ${a.blockers}", a.blockers.any { it.startsWith("derived_") })
            assertTrue("$label must keep data blockers: ${a.dataBlockers}", a.dataBlockers.isNotEmpty())
        }
        // Same unknown operation with declared outcome falsified must not become a refutation either.
        val falseByUnknown = derivedResult(
            outcome = "falsified", metrics = baseMetrics,
            definitions = """{"fpr":"fp/(fp+tn)","bad":"magic(fpr_control)"}""",
            criterion = critBad,
        )
        assertFalse(falseByUnknown.canConfirm)
        assertFalse(falseByUnknown.publishable)
        assertNull(falseByUnknown.criterionPassed)
        assertEquals("needs_more_data", falseByUnknown.recommendedDecision)
        // Incompatible units across the two sides of a criterion are also unverifiable.
        val critUnits = """{"all_of":[{"metric":"fpr_control","op":"<=","other_metric":"lat_candidate"}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val unitCrit = derivedResult(
            metrics = """{"fpr_control":0.0214,"lat_candidate":42.5,"rec_candidate":1.0}""",
            definitions = """{"fpr":"fp/(fp+tn)","lat":"mean measured ms"}""",
            criterion = critUnits,
        )
        assertFalse(unitCrit.canConfirm)
        assertFalse(unitCrit.publishable)
        assertTrue(unitCrit.blockers.any { it.startsWith("criterion_unit_mismatch:") })
        assertNull(unitCrit.criterionPassed)
        assertEquals("needs_more_data", unitCrit.recommendedDecision)
    }

    @Test fun stage20_publication_gate_blocks_unverified_rejects_reloads_and_repeated_calls() {
        val store = MemoryStore(); var s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Проверка публикации", "free_choice", "", now = now)
        val (_, project) = s.createProject("u", topic!!.id, "Вопрос публикации?", "мотив", "исходная гипотеза", "критерий", "стоп", now = now)
        val pid = project!!.id
        val (_, att) = s.startAttempt("u", pid, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "pub-key", now = now)
        val rawRecord = s.recordAttemptOutcome("u", pid, att!!.id, "success", "заявленный успех", now = now)
        assertTrue(rawRecord.ok)
        assertFalse(rawRecord.message.contains("подтверждено"))
        assertTrue(rawRecord.message.contains("ожидает"))

        // Before analysis: no payload, neutral journal, no owner finding.
        assertNull(s.sharePayload("u", pid, now + 1))
        assertNull(s.shouldShareUpdate("u", pid, now + 1))
        assertTrue(s.projectJournal("u", pid).none { it.kind == "result" && it.text.contains("подтверждено") })

        // Forged success (actual_worse style) is rejected; share stays silent after refusal and after reload.
        val forged = audit("""{
          "outcome":"success","metrics":{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0,"lat_candidate":42.5},
          "observation":"forged","evidence":{
            "hypothesis_check":"criterion","metric_definitions":{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean ms on tp"},
            "units":{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms"},
            "measurement_protocol":{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"},
            "variants":${baseVariants(3, 70)},
            "criterion":{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"}],"success_outcome":"success","failure_outcome":"falsified"},
            "comparisons":[],"label_independence":false,"counterexamples":["x"],"applicability":"synthetic","tradeoffs":[]}}
        """.trimIndent())
        assertFalse(forged.canConfirm)
        val rejected = s.recordAnalysis("u", pid, att.id, "review", "declared success", "confirm", null, "close", now + 2, audit = forged)
        assertFalse(rejected.first.ok)
        assertEquals("confirm_not_supported", rejected.first.errorCode)
        assertNull(s.sharePayload("u", pid, now + 3))
        assertEquals("", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", s.project("u", pid)!!.hypothesis)
        assertNull(s.sharePayload("u", pid, now + 4))
        s = svc(store)
        assertNull(s.sharePayload("u", pid, now + 5))

        // Old/unanalysed record persists as silent even after reopen/repeated share calls.
        val persisted = store.load("u")
        assertTrue(persisted.projects.single { it.id == pid }.attempts.single().analysisAuditJson.isBlank())
        assertNull(s.sharePayload("u", pid, now + 6))

        // Honest revision with a verified publishable audit is shared exactly once, then stays silent after reload.
        val honest = derivedResult(
            outcome = "falsified",
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.5,"rec_candidate":1.0,"lat_candidate":42.5}""",
            variants = baseVariants(3, 70), definitions = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean ms on tp"}""",
            criterion = """{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"}],"success_outcome":"success","failure_outcome":"falsified"}""",
        )
        val revised = s.recordAnalysis("u", pid, att.id, "falsified", "FPR кандидата 0.5 выше контроля 0.0214; критерий не выполнен.",
            "revise_hypothesis", null, "Проверить другую гипотезу", now + 7, audit = honest)
        assertTrue(revised.first.ok)
        val payload = s.sharePayload("u", pid, now + 8)
        assertNotNull(payload)
        assertFalse(payload!!["text"]!!.contains("подтверждено"))
        assertTrue(payload["text"]!!.contains("гипотеза пересмотрена"))
        assertTrue(payload["text"]!!.contains("Проверить другую гипотезу"))
        s.markUpdateShared("u", pid, now + 8)
        assertNull(s.sharePayload("u", pid, now + 9))
        s = svc(store)
        assertNull(s.sharePayload("u", pid, now + 10))
    }

    @Test fun stage20_positive_control_other_project_types_and_open_question_state() {
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Типы проектов", "free_choice", "", now = now)

        // Positive control: verified direct+measured confirm shares as confirmed.
        val (_, pGood) = s.createProject("u", topic!!.id, "Позитивный контроль?", "m", "h", "c", "s", now = now)
        val goodAudit = derivedResult(
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0,"lat_candidate":42.5}""",
            definitions = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean ms on tp"}""",
            criterion = """{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"},{"metric":"rec_candidate","op":">=","value":0.95},{"metric":"lat_candidate","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"}""",
        )
        assertTrue(goodAudit.canConfirm)
        val (_, aGood) = s.startAttempt("u", pGood!!.id, "good", emptyList(), 20, "python good.py", 1, 256, 20, 32, "good-key", now = now)
        s.recordAttemptOutcome("u", pGood.id, aGood!!.id, "success", "claimed", now = now)
        assertTrue(s.recordAnalysis("u", pGood.id, aGood.id, "good", "Метрики согласованы.", "confirm", null, "Закрыть", now + 1, audit = goodAudit).first.ok)
        val goodPayload = s.sharePayload("u", pGood.id, now + 2)
        assertNotNull(goodPayload)
        assertTrue(goodPayload!!["text"]!!.contains("подтверждено"))
        assertTrue(goodPayload["diaryContent"]!!.startsWith("подтверждено."))

        // needs_more_data keeps the original hypothesis open, ignores replacement hypothesis, and publishes a caveat only.
        val (_, pOpen) = s.createProject("u", topic.id, "Открытый вопрос?", "m", "исходная гипотеза", "c", "s", now = now)
        val (_, aOpen) = s.startAttempt("u", pOpen!!.id, "open", emptyList(), 20, "python open.py", 1, 256, 20, 32, "open-key", now = now)
        s.recordAttemptOutcome("u", pOpen.id, aOpen!!.id, "falsified", "сырой исход", now = now)
        val openAudit = audit("""{
          "outcome":"falsified","metrics":{"fpr_control":0.5,"fpr_candidate":0.5833,"rec_candidate":1.0,"lat_candidate":42.5},
          "observation":"simulation","evidence":{
            "hypothesis_check":"criterion","metric_definitions":{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean ms on tp"},
            "units":{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms"},
            "measurement_protocol":{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"},
            "variants":{"control":{"positives":60,"negatives":120,"tp":60,"fn":0,"fp":60,"tn":60,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},"candidate":{"positives":60,"negatives":120,"tp":60,"fn":0,"fp":70,"tn":50,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}},
            "criterion":{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"}],"success_outcome":"success","failure_outcome":"falsified"},
            "comparisons":[],"label_independence":false,"counterexamples":["x"],"applicability":"synthetic","tradeoffs":[]}}
        """.trimIndent())
        assertTrue(openAudit.publishable)
        val needs = s.recordAnalysis("u", pOpen.id, aOpen.id, "ограниченная имитация", "Имитация не проверяет исходный вопрос; вопрос остаётся открытым.",
            "needs_more_data", "не должна примениться", "Проверить исходные условия", now + 3, audit = openAudit, reviewJson = "{\"flaws\":[\"нет двух говорящих\",\"константы\"]}")
        assertTrue(needs.first.ok)
        val openProject = s.project("u", pOpen.id)!!
        assertEquals("исходная гипотеза", openProject.hypothesis)
        assertEquals(1, openProject.hypothesisVersion)
        assertEquals("active", openProject.status)
        assertEquals("needs_more_data", openProject.attempts.single().analysisDecision)
        val openPayload = s.sharePayload("u", pOpen.id, now + 4)
        assertNotNull(openPayload)
        assertTrue(openPayload!!["text"]!!.contains("недостаточно оснований"))
        assertFalse(openPayload["text"]!!.contains("опровергнуто"))
        assertTrue(openPayload["text"]!!.contains("Ограничения: нет двух говорящих; константы"))
        assertTrue(openPayload["initiativeReason"]!!.contains("Ограничения: нет двух говорящих; константы"))
        assertTrue(openPayload["diaryContent"]!!.startsWith("недостаточно оснований для вывода по исходному вопросу."))
        assertTrue(openPayload["diaryContent"]!!.contains("Ограничения: нет двух говорящих; константы"))
        val ex = s.explainPosition("u", pOpen.id)!!
        assertEquals("needs_more_data", ex["lastAnalysisDecision"])
        assertTrue((ex["lastAnalysisFlaws"] as List<*>).contains("нет двух говорящих"))

        // Other project type: deterministic literature review can still be shared without model analysis.
        val (_, pLit) = s.createProject("u", topic.id, "Литературный вопрос?", "m", "h", "c", "s", now = now)
        val (lr, litAttempt) = s.recordLiteratureReview("u", pLit!!.id, "Литературный обзор", "Найдено 2 пересказа и 1 оригинал; данных мало.", now = now + 5)
        assertTrue(lr.ok && litAttempt != null)
        val litPayload = s.sharePayload("u", pLit.id, now + 6)
        assertNotNull(litPayload)
        assertTrue(litPayload!!["text"]!!.contains("недостаточно данных"))
        s.markUpdateShared("u", pLit.id, now + 6)
        assertNull(s.sharePayload("u", pLit.id, now + 7))
    }

    @Test fun stage20_constant_legacy_and_decision_gates() {
        // A "derived" metric that is just a constant (no verified dependency) has no data provenance.
        val critBad = """{"all_of":[{"metric":"bad_gain","op":">=","value":0.1}],"success_outcome":"success","failure_outcome":"falsified"}"""
        for (def in listOf("0.5", "min(0.2, 0.9)", "+0.7", "abs(-0.5)")) {
            val a = derivedResult(
                metrics = """{"fpr_control":0.0214,"rec_candidate":1.0,"lat_candidate":42.5,"bad_gain":0.5}""",
                definitions = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp","bad_gain":"$def"}""",
                units = """{"fpr_control":"fraction","rec_candidate":"fraction","lat_candidate":"ms","bad_gain":"fraction"}""",
                criterion = critBad,
            )
            assertFalse("constant $def must not confirm: ${a.blockers}", a.canConfirm)
            assertFalse("constant $def must not publish: ${a.blockers}", a.publishable)
            assertNull("constant $def must stay undecided: ${a.blockers}", a.criterionPassed)
            assertEquals("needs_more_data", a.recommendedDecision)
            assertTrue("constant $def must name blocker: ${a.blockers}", a.blockers.any { it.startsWith("derived_constant_expression:bad_gain") })
        }

        // Constant-styled definition under a rate-like name (fpr-like) is also blocked.
        val constRate = derivedResult(
            metrics = """{"fpr_control":0.0214,"rec_candidate":1.0,"lat_candidate":42.5,"gain_rate":0.5}""",
            definitions = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp","gain_rate":"0.5"}""",
            units = """{"fpr_control":"fraction","rec_candidate":"fraction","lat_candidate":"ms","gain_rate":"fraction"}""",
            criterion = """{"all_of":[{"metric":"gain_rate","op":">=","value":0.1}],"success_outcome":"success","failure_outcome":"falsified"}""",
        )
        assertFalse(constRate.canConfirm); assertNull(constRate.criterionPassed)

        // Legacy stored audit (no versioned schema marker) must not be shared, even if it looks publishable.
        val store = MemoryStore(); val s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Legacy audit", "free_choice", "", now = now)
        val (_, proj) = s.createProject("u", topic!!.id, "Legacy question?", "m", "hypothesis", "crit", "stop", now = now)
        val pid = proj!!.id
        val (_, att) = s.startAttempt("u", pid, "step", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "legacy-key", now = now)
        s.recordAttemptOutcome("u", pid, att!!.id, "falsified", "raw", now = now)
        val honest = derivedResult(
            outcome = "falsified",
            metrics = """{"fpr_control":0.0214,"fpr_candidate":0.5,"rec_candidate":1.0,"lat_candidate":42.5}""",
            variants = baseVariants(3, 70), definitions = redDefs,
            units = """{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms","fpr_reduction":"fraction"}""",
            criterion = redCrit,
        )
        assertTrue(s.recordAnalysis("u", pid, att.id, "rev", "honest", "revise_hypothesis", null, "next", now + 1, audit = honest).first.ok)
        assertNotNull(s.sharePayload("u", pid, now + 2))
        val cleaned = store.raw("u").replace("\\\"audit_schema\\\":3,", "")
        assertTrue("schema marker must be present in raw state", cleaned.length < store.raw("u").length)
        store.putRaw("u", cleaned)
        val reopened = svc(store)
        assertNull(reopened.sharePayload("u", pid, now + 3))
        assertNull(reopened.shouldShareUpdate("u", pid, now + 3))
        assertEquals(false, reopened.explainPosition("u", pid)!!["lastAnalysisPublishable"])
        @Suppress("UNCHECKED_CAST")
        val attemptView = (reopened.explainPosition("u", pid)!!["attempts"] as List<*>).first() as Map<String, Any?>
        assertEquals(false, attemptView["analysisPublishable"])

        // Decision validation: unknown decision, unverifiable close_falsified and criteria-less confirm are refused.
        val p2store = MemoryStore(); val s2 = svc(p2store)
        s2.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, t2) = s2.createTopic("u", "Gates", "free_choice", "", now = now)
        val (_, pr2) = s2.createProject("u", t2!!.id, "Gates?", "m", "h", "c", "s", now = now)
        val pid2 = pr2!!.id
        val (_, a2) = s2.startAttempt("u", pid2, "step", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "gate-key", now = now)
        s2.recordAttemptOutcome("u", pid2, a2!!.id, "success", "raw", now = now)
        assertFalse(s2.recordAnalysis("u", pid2, a2.id, "x", "obs", "auto_confirm", null, "n", now + 1, audit = honest).first.ok)
        assertEquals("bad_decision", s2.recordAnalysis("u", pid2, a2.id, "x", "obs", "auto_confirm", null, "n", now + 1, audit = honest).first.errorCode)
        // forgedByConstant has criterionPassed=null and is not publishable
        val constAudit = derivedResult(
            metrics = """{"fpr_control":0.0214,"rec_candidate":1.0,"lat_candidate":42.5,"bad_gain":0.5}""",
            definitions = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp","bad_gain":"0.5"}""",
            units = """{"fpr_control":"fraction","rec_candidate":"fraction","lat_candidate":"ms","bad_gain":"fraction"}""",
            criterion = critBad,
        )
        assertFalse(s2.recordAnalysis("u", pid2, a2.id, "x", "obs", "close_falsified", null, "n", now + 2, audit = constAudit).first.ok)
        assertFalse(s2.recordAnalysis("u", pid2, a2.id, "x", "obs", "confirm", null, "n", now + 3, audit = constAudit).first.ok)
        assertEquals("", s2.project("u", pid2)!!.attempts.single().analysisDecision)
        assertNull(s2.sharePayload("u", pid2, now + 4))
    }

    @Test fun stage20_scope_self_critique_guard_and_prompt_contract() {
        val partial = ExperimentAnalysis("Гипотеза опровергнута", "FPR не изменился", "close_falsified",
            "новая гипотеза", "закрыть", "", hypothesisVerdict = "refuted", methodFit = "mismatch", measurementSource = "assigned", flaws = listOf("константы"))
        val gated = AthenaAgent.enforceAnalysisScope(partial)
        assertEquals("needs_more_data", gated.decision)
        assertEquals("inconclusive", gated.hypothesisVerdict)
        assertEquals("", gated.newHypothesis)
        assertEquals("mismatch", gated.methodFit)
        assertEquals("assigned", gated.measurementSource)
        assertEquals(listOf("константы"), gated.flaws)
        val missingFields = AthenaAgent.enforceAnalysisScope(partial.copy(methodFit = "", measurementSource = ""))
        assertEquals("unclear", missingFields.methodFit)
        assertEquals("unclear", missingFields.measurementSource)
        assertEquals("needs_more_data", missingFields.decision)
        val validLimited = AthenaAgent.enforceAnalysisScope(ExperimentAnalysis("Ограниченный вывод", "Критерий выполнен на синтетической модели вопроса",
            "confirm", "", "Проверить границы", "", hypothesisVerdict = "supported", methodFit = "direct", measurementSource = "measured"))
        assertEquals("confirm", validLimited.decision)
        assertEquals("supported", validLimited.hypothesisVerdict)
        val prompt = AthenaAgent.buildExperimentAnalysisPrompt("Q", "H", "C", "P", "M", "code", "{}", "{}", "audit")
        assertTrue(prompt.user.contains("method_fit"))
        assertTrue(prompt.user.contains("meas_source"))
        assertTrue(prompt.user.contains("исходн", ignoreCase = true))
        assertTrue(prompt.user.contains("имитац", ignoreCase = true))
        assertTrue(prompt.user.contains("needs_more_data"))
        assertTrue(prompt.user.contains("независимы"))
        assertTrue(prompt.user.contains("Общий генератор случайных чисел"))
        assertTrue(prompt.user.contains("time_origin"))
        assertTrue(prompt.user.contains("label_dependency"))
        assertTrue(prompt.user.contains("code_evidence"))
        assertTrue(prompt.user.contains("verified_part"))
        val author = AthenaAgent.buildAuthorExperimentPrompt("Q", "H", "C", "S", emptyList(), emptyList(), "")
        assertTrue(author.user.contains("не генерируй метку независимо от признака"))
        assertTrue(author.user.contains("lm=tp, li=fn"))
    }
}
