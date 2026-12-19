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

/** Section-18 acceptance: linked metric recomputation, rounding, ambiguity, honest outcomes and recordAnalysis path. */
class Stage18AcceptanceTest {
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()

        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
    }

    private var now = 1_805_000_000_000L

    private fun audit(
        outcome: String, metrics: String, variants: String, units: String, protocol: String,
        criterion: String, definitions: String, comparisons: String = "[]",
    ): ExperimentAudit {
        val obj = Json.parseToJsonElement(
            """{"outcome":"$outcome","metrics":$metrics,"observation":"fresh synthetic case","evidence":{
              "hypothesis_check":"checked against predeclared criterion",
              "metric_definitions":$definitions,"units":$units,"measurement_protocol":$protocol,
              "variants":$variants,"criterion":$criterion,"comparisons":$comparisons,
              "label_independence":{"labels_independent_from_feature":false,"note":"labels from synthetic generator"},
              "counterexamples":["edge values and missed events checked"],"applicability":"synthetic only","tradeoffs":[]}}"""
        ).jsonObject
        return ExperimentEvaluator.audit(obj)
    }

    private val warm = """{"positives":80,"negatives":120,"tp":64,"fn":16,"fp":6,"tn":114,"latency_measured_n":64,"latency_imputed_n":16,"latency_imputation_rule":"measured tp only"}"""
    private val cold = """{"positives":80,"negatives":120,"tp":72,"fn":8,"fp":18,"tn":102,"latency_measured_n":72,"latency_imputed_n":8,"latency_imputation_rule":"measured tp only"}"""
    private val warmOk = """{"positives":80,"negatives":120,"tp":80,"fn":0,"fp":6,"tn":114,"latency_measured_n":80,"latency_imputed_n":0,"latency_imputation_rule":"measured tp only"}"""
    private val coldOk = """{"positives":80,"negatives":120,"tp":80,"fn":0,"fp":6,"tn":114,"latency_measured_n":80,"latency_imputed_n":0,"latency_imputation_rule":"measured tp only"}"""
    private val variants = """{"warm_batch":$warm,"cold_batch":$cold}"""
    private val units = """{"fpr_warm_batch":"fraction","fpr_cold_batch":"fraction","recall_cold_batch":"fraction","latency_cold_batch":"ms"}"""
    private val protocol = """{"feature":"spectral contrast","label":"synthetic truth","split":"fresh holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}"""
    private val definitions = """{"fpr":"fp/(fp+tn) fraction","recall":"tp/(tp+fn) fraction","latency":"mean measured ms on tp"}"""
    private val goodMetrics = """{"fpr_warm_batch":0.0500,"fpr_cold_batch":0.15,"recall_cold_batch":0.900,"latency_cold_batch":30.0}"""
    private val goodCriterion = """{"all_of":[{"metric":"fpr_cold_batch","op":"<=","other_metric":"fpr_warm_batch"},{"metric":"recall_cold_batch","op":">=","value":0.85},{"metric":"latency_cold_batch","op":"<=","value":55}],"success_outcome":"success","failure_outcome":"falsified"}"""

    @Test fun stage18_links_metrics_to_variants_recomputes_and_checks_both_sides() {
        // Honest falsification: counts give fpr 18/120=0.15 > 6/120=0.05; declared rounded values match.
        val honestFail = audit("falsified", goodMetrics, variants, units, protocol, goodCriterion, definitions)
        assertFalse(honestFail.canConfirm)
        assertFalse("honest falsified criterion must be evaluated as false", honestFail.criterionPassed ?: true)
        assertTrue(honestFail.blockers.contains("criterion_failed:fpr_cold_batch <= fpr_warm_batch"))
        assertTrue(honestFail.blockers.contains("outcome_not_success:falsified"))
        assertEquals(0.15, honestFail.verifiedMetrics["fpr_cold_batch"]!!, 1e-12)
        assertEquals(0.05, honestFail.verifiedMetrics["fpr_warm_batch"]!!, 1e-12)
        assertTrue("honest falsified result has no data consistency blockers: ${honestFail.dataBlockers}", honestFail.dataBlockers.isEmpty())
        assertTrue("honest falsified finding may be shared", honestFail.publishable)

        // Same counts but top-level review claims zero FPR for cold_batch -> must not confirm and must use computed 0.15.
        val lie = audit("success", goodMetrics.replace("\"fpr_cold_batch\":0.15", "\"fpr_cold_batch\":0.0"),
            variants, units, protocol, goodCriterion, definitions)
        assertFalse(lie.canConfirm)
        assertNull("contradictory data cannot yield a verdict", lie.criterionPassed)
        assertTrue(lie.conflictDetected)
        assertTrue(lie.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_cold_batch:cold_batch:0.15") })
        assertTrue(lie.blockers.contains("criterion_failed:fpr_cold_batch <= fpr_warm_batch"))
        assertTrue(lie.dataBlockers.isNotEmpty())
        assertFalse(lie.publishable)
        assertEquals(0.15, lie.verifiedMetrics["fpr_cold_batch"]!!, 1e-12)

        // Other side of the comparison is linked too: tamper the baseline declared value.
        val baseVariants = """{"warm_batch":{"positives":40,"negatives":120,"tp":40,"fn":0,"fp":24,"tn":96,"latency_measured_n":40,"latency_imputed_n":0},"cold_batch":{"positives":40,"negatives":120,"tp":40,"fn":0,"fp":12,"tn":108,"latency_measured_n":40,"latency_imputed_n":0}}"""
        val baseUnits = """{"fpr_warm_batch":"fraction","fpr_cold_batch":"fraction","recall_cold_batch":"fraction","latency_cold_batch":"ms"}"""
        val baseCrit = """{"all_of":[{"metric":"fpr_cold_batch","op":"<=","other_metric":"fpr_warm_batch"}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val goodBase = audit("success", """{"fpr_warm_batch":0.2,"fpr_cold_batch":0.1,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            baseVariants, baseUnits, protocol, baseCrit, definitions)
        assertTrue("computed 0.1 <= 0.2 must confirm: ${goodBase.blockers}", goodBase.canConfirm)
        val tamperBase = audit("success", """{"fpr_warm_batch":0.02,"fpr_cold_batch":0.1,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            baseVariants, baseUnits, protocol, baseCrit, definitions)
        assertFalse(tamperBase.canConfirm)
        assertTrue(tamperBase.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_warm_batch:warm_batch:0.2") })
        assertEquals(0.2, tamperBase.verifiedMetrics["fpr_warm_batch"]!!, 1e-12)
        assertTrue(tamperBase.conflictDetected)
        assertNull("contradictory declared baseline cannot yield a verdict", tamperBase.criterionPassed)
        assertTrue("computed comparison still evaluates 0.1 <= 0.2", tamperBase.criterionFailures.isEmpty())

        val candVariants = """{"warm_batch":{"positives":40,"negatives":120,"tp":40,"fn":0,"fp":6,"tn":114,"latency_measured_n":40,"latency_imputed_n":0},"cold_batch":{"positives":40,"negatives":120,"tp":40,"fn":0,"fp":18,"tn":102,"latency_measured_n":40,"latency_imputed_n":0}}"""
        val tamperCand = audit("success", """{"fpr_warm_batch":0.05,"fpr_cold_batch":0.0,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            candVariants, baseUnits, protocol, baseCrit, definitions)
        assertFalse(tamperCand.canConfirm)
        assertTrue(tamperCand.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_cold_batch:cold_batch:0.15") })
        assertTrue(tamperCand.conflictDetected)
        assertNull("contradictory declared candidate cannot yield a verdict", tamperCand.criterionPassed)
        assertTrue(tamperCand.blockers.contains("criterion_failed:fpr_cold_batch <= fpr_warm_batch"))

        // Criterion with other_metric supports explicit factor/offset and rejects ambiguous om+value.
        val scaledCrit = """{"all":[{"m":"fpr_cold_batch","o":"<=","om":"fpr_warm_batch","fc":0.8}],"so":"success","fo":"falsified"}"""
        val scaled = audit("success", """{"fpr_warm_batch":0.2,"fpr_cold_batch":0.1,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            baseVariants, baseUnits, protocol, scaledCrit, definitions)
        assertTrue("0.1 <= 0.8*0.2 must confirm: ${scaled.blockers}", scaled.canConfirm)
        val ambiguousCond = audit("success", """{"fpr_warm_batch":0.2,"fpr_cold_batch":0.1,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            baseVariants, baseUnits, protocol,
            """{"all":[{"m":"fpr_cold_batch","o":"<=","om":"fpr_warm_batch","v":0.8}],"so":"success","fo":"falsified"}""", definitions)
        assertFalse(ambiguousCond.canConfirm)
        assertTrue(ambiguousCond.blockers.any { it.startsWith("criterion_condition_ambiguous:fpr_cold_batch") })
    }

    @Test fun stage18_accepts_justified_rounding_and_rejects_ambiguity_missing_link_or_definition() {
        // 1/7 = 0.142857... declared 0.143 (3 decimals) is justified; 0.15 (2 decimals) is not.
        val roundedVars = """{"base_a":{"positives":10,"negatives":7,"tp":10,"fn":0,"fp":1,"tn":6,"latency_measured_n":10,"latency_imputed_n":0},"alt_a":{"positives":10,"negatives":7,"tp":10,"fn":0,"fp":0,"tn":7,"latency_measured_n":10,"latency_imputed_n":0}}"""
        val roundedUnits = """{"fpr_base_a":"fraction","fpr_alt_a":"fraction","recall_alt_a":"fraction","latency_alt_a":"ms"}"""
        val roundedCrit = """{"all_of":[{"metric":"fpr_alt_a","op":"<=","other_metric":"fpr_base_a"},{"metric":"recall_alt_a","op":">=","value":0.9},{"metric":"latency_alt_a","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val okRound = audit("success", """{"fpr_base_a":0.143,"fpr_alt_a":0.0,"recall_alt_a":1.0,"latency_alt_a":25}""",
            roundedVars, roundedUnits, protocol, roundedCrit, definitions)
        assertTrue("rounded 1/7 must be accepted: ${okRound.blockers}", okRound.canConfirm)
        assertEquals(1.0 / 7.0, okRound.verifiedMetrics["fpr_base_a"]!!, 1e-12)
        val badRound = audit("success", """{"fpr_base_a":0.15,"fpr_alt_a":0.0,"recall_alt_a":1.0,"latency_alt_a":25}""",
            roundedVars, roundedUnits, protocol, roundedCrit, definitions)
        assertFalse(badRound.canConfirm)
        assertTrue(badRound.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_base_a:base_a") })

        // Ambiguous metric name fits both variants -> no confirm.
        val ambiguous = audit("success", """{"fpr_base_a_alt_a":0.1,"recall_alt_a":1.0,"latency_alt_a":25}""",
            roundedVars, roundedUnits, protocol, roundedCrit.replace("fpr_alt_a", "fpr_base_a_alt_a"), definitions)
        assertFalse(ambiguous.canConfirm)
        assertTrue(ambiguous.blockers.any { it.startsWith("metric_variant_ambiguous:fpr_base_a_alt_a") })
        assertTrue(ambiguous.blockers.any { it.startsWith("criterion_metric_unverifiable:fpr_base_a_alt_a") })

        // Metric name without any variant token when there are two variants -> ambiguous/unlinked.
        val unlinked = audit("success", """{"fpr_unrelated":0.1,"recall_alt_a":1.0,"latency_alt_a":25}""",
            roundedVars, roundedUnits, protocol, roundedCrit.replace("fpr_alt_a", "fpr_unrelated"), definitions)
        assertFalse(unlinked.canConfirm)
        assertTrue(unlinked.blockers.any { it.startsWith("metric_variant_missing:fpr_unrelated") })

        // No definition for the criterion's rate -> must not confirm even when numbers match.
        val noDef = audit("success", """{"fpr_base_a":0.143,"fpr_alt_a":0.0,"recall_alt_a":1.0,"latency_alt_a":25}""",
            roundedVars, roundedUnits, protocol, roundedCrit, """{"latency":"mean measured ms on tp"}""")
        assertFalse(noDef.canConfirm)
        assertTrue(noDef.blockers.any { it.startsWith("metric_definition_missing:fpr_alt_a") })
    }

    @Test fun stage18_honest_success_insufficient_data_and_record_analysis_criteria_versions() {
        val honestSuccess = audit("success", """{"fpr_warm_batch":0.05,"fpr_cold_batch":0.05,"recall_cold_batch":1.0,"latency_cold_batch":30}""",
            """{"warm_batch":$warmOk,"cold_batch":$coldOk}""",
            units, protocol,
            """{"all_of":[{"metric":"fpr_cold_batch","op":"<=","other_metric":"fpr_warm_batch"},{"metric":"recall_cold_batch","op":">=","value":0.95},{"metric":"latency_cold_batch","op":"<=","value":40}],"success_outcome":"success","failure_outcome":"falsified"}""",
            definitions)
        assertTrue("honest success must confirm: ${honestSuccess.blockers}", honestSuccess.canConfirm)
        assertTrue(honestSuccess.publishable)

        val empty = audit("insufficient_data", """{"fpr_warm_batch":0.0,"fpr_cold_batch":0.0,"recall_cold_batch":0.0,"latency_cold_batch":0.0}""",
            """{"warm_batch":{"positives":0,"negatives":0,"tp":0,"fn":0,"fp":0,"tn":0,"latency_measured_n":0,"latency_imputed_n":0},"cold_batch":{"positives":0,"negatives":0,"tp":0,"fn":0,"fp":0,"tn":0,"latency_measured_n":0,"latency_imputed_n":0}}""",
            units, protocol, goodCriterion, definitions)
        assertFalse(empty.canConfirm)
        assertTrue(empty.criterionPassed != true)
        assertTrue(empty.blockers.any { it.startsWith("no_observations:warm_batch") })
        assertFalse(empty.publishable)

        // recordAnalysis path: forged confirm is rejected and leaves the project/hypothesis/attempt untouched.
        val store = MemoryStore(); val s = CuriosityService(store, clock = { now })
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Связь метрик", "free_choice", "", now = now)
        val (_, project) = s.createProject("u", topic!!.id, "Вопрос", "мотив", "гипотеза 1", "критерий 1", "стоп", now = now)
        val pid = project!!.id
        val (_, att) = s.startAttempt("u", pid, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "k18", now = now)
        s.recordAttemptOutcome("u", pid, att!!.id, "success", "заявленный успех", now = now)
        val forged = audit("success", goodMetrics.replace("\"fpr_cold_batch\":0.15", "\"fpr_cold_batch\":0.0"),
            variants, units, protocol, goodCriterion, definitions)
        val rejected = s.recordAnalysis("u", pid, att.id, "заявлено success", "fpr_cold_batch=0.0", "confirm", null, "закрыть",
            now = now + 1, audit = forged)
        assertFalse(rejected.first.ok)
        assertEquals("confirm_not_supported", rejected.first.errorCode)
        assertEquals("гипотеза 1", s.project("u", pid)!!.hypothesis)
        assertEquals("", s.project("u", pid)!!.attempts.single().analysisDecision)

        // Honest revision is stored with audit JSON and explicitly versioned criteria change with reason.
        val fixed = audit("falsified", goodMetrics, variants, units, protocol, goodCriterion, definitions)
        val revised = s.recordAnalysis("u", pid, att.id,
            "критерий не выполнен: fpr_cold_batch 0.15 > fpr_warm_batch 0.05",
            "FPR cold_batch 18/120=0.15 (измерено 72 tp, 8 пропусков вне среднего), warm_batch 6/120=0.05; критерий FPR не выполнен, гипотеза для этого варианта опровергнута.",
            "revise_hypothesis", "гипотеза 2", "Сменить критерий и проверить заново", now = now + 3, audit = fixed,
            reviewJson = "{\"decision\":\"revise_hypothesis\"}")
        assertTrue(revised.first.ok)
        val stored = s.project("u", pid)!!
        assertEquals("revise_hypothesis", stored.attempts.single().analysisDecision)
        assertFalse(stored.attempts.single().analysisAuditJson.contains("metric_inconsistent"))
        assertTrue(stored.attempts.single().analysisAuditJson.contains("\"publishable\":true"))
        assertEquals(2, stored.hypothesisVersion)

        // Non-confirm analysis with inconsistent audit is saved for revision, but derived diary/initiative payload is suppressed.
        val s2 = CuriosityService(MemoryStore(), clock = { now })
        s2.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, t2) = s2.createTopic("u", "Второй проект", "free_choice", "", now = now)
        val (_, p2) = s2.createProject("u", t2!!.id, "Вопрос 2", "мотив", "гипотеза 1", "критерий 1", "стоп", now = now)
        val pid2 = p2!!.id
        val (_, a2) = s2.startAttempt("u", pid2, "шаг", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "k18c", now = now)
        s2.recordAttemptOutcome("u", pid2, a2!!.id, "success", "заявленный успех", now = now)
        val forgedRev = s2.recordAnalysis("u", pid2, a2.id, "revision", "заявка не подтверждена", "revise_hypothesis",
            "гипотеза 2", "перепроверить", now = now + 1, audit = forged,
            reviewJson = "{\"decision\":\"revise_hypothesis\"}")
        assertTrue(forgedRev.first.ok)
        assertTrue(s2.project("u", pid2)!!.attempts.single().analysisAuditJson.contains("\"publishable\":false"))
        assertTrue("publishable=false must suppress sharing", s2.sharePayload("u", pid2, now + 2) == null)

        // Next attempt changes criteria with an explicit reason; old criteria stay in criteriaRevisions.
        val (_, att2) = s.startAttempt("u", pid, "шаг 2", emptyList(), 20, "python exp2.py", 1, 256, 20, 32, "k18b", now = now + 4)
        s.recordAttemptOutcome("u", pid, att2!!.id, "falsified", "нужны другие данные", newHypothesis = "гипотеза 3",
            newSuccessCriteria = "критерий 2: проверять два уровня", now = now + 5)
        val stored2 = s.project("u", pid)!!
        assertEquals("критерий 2: проверять два уровня", stored2.successCriteria)
        assertEquals(2, stored2.criteriaVersion)
        assertEquals(1, stored2.criteriaRevisions.size)
        assertEquals("критерий 1", stored2.criteriaRevisions.single().oldCriteria)
        assertEquals("критерий 2: проверять два уровня", stored2.criteriaRevisions.single().newCriteria)
        assertEquals("нужны другие данные", stored2.criteriaRevisions.single().reason)
        assertEquals(att2.id, stored2.criteriaRevisions.single().attemptId)
        assertTrue(s.projectJournal("u", pid).any { it.kind == "criteria_changed" && it.text.contains("критерий 1") && it.text.contains("критерий 2") })
        val explain = s.explainPosition("u", pid)!!
        assertEquals(2, explain["criteriaVersion"])
        assertNotNull(explain["criteriaRevisions"])

        // Old live4-style metadata: incomplete latency basis is not publishable and cannot confirm.
        val legacyResult = Json.parseToJsonElement(
            """{"ok":true,"metrics":{"outcome":"falsified","observation":"old","metrics":{"fpr_b":0.13,"fpr_n":0.075,"lat_n":39.268421052631574,"rec_b":0.89,"rec_n":0.76},"evidence":{"hypothesis_check":"checked","metric_definitions":{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp"},"units":{"fpr_b":"fraction","fpr_n":"fraction","rec_b":"fraction","rec_n":"fraction","lat_n":"ms"},"measurement_protocol":{"feature":"score","label":"y","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms"},"variants":{"b":{"positives":200,"negatives":200,"tp":178,"fn":22,"fp":26,"tn":174,"latency_measured_n":178,"latency_imputed_n":22},"n":{"positives":200,"negatives":200,"tp":152,"fn":48,"fp":15,"tn":185,"latency_measured_n":152,"latency_imputed_n":48}},"criterion":{"all_of":[{"metric":"fpr_n","op":"<=","other_metric":"fpr_b"},{"metric":"rec_n","op":">=","other_metric":"rec_b"},{"metric":"lat_n","op":"<=","value":100}],"success_outcome":"success","failure_outcome":"falsified"},"label_independence":false,"counterexamples":["edge"],"applicability":"synthetic","tradeoffs":[]}}}"""
        ).jsonObject
        val oldAudit = ExperimentEvaluator.audit(legacyResult)
        assertFalse(oldAudit.canConfirm)
        assertFalse(oldAudit.publishable)
        assertTrue(oldAudit.blockers.any { it.startsWith("measurement_protocol_incomplete:latency_metric_basis") })
        assertTrue(oldAudit.latencyChecks["n"].orEmpty().contains("measured_n=152") && oldAudit.latencyChecks["n"].orEmpty().contains("imputed_n=48"))
        assertEquals(0.075, oldAudit.verifiedMetrics["fpr_n"]!!, 1e-12)
    }

    @Test fun stage18_prompts_require_original_criteria_denominator_and_limitations() {
        val author = AthenaAgent.buildAuthorExperimentPrompt("Q", "H", "C", "S", emptyList(), emptyList(), "")
        for (needle in listOf("исходные критерии проекта", "имя варианта", "совпадать с расчётом по счётчикам", "не выдавай за опровержение всей гипотезы")) {
            assertTrue("author prompt missing: $needle", author.user.contains(needle, ignoreCase = true))
        }
        val audit = ExperimentEvaluator.audit(Json.parseToJsonElement(
            """{"outcome":"falsified","metrics":{"fpr_warm_batch":0.05,"fpr_cold_batch":0.15,"recall_cold_batch":0.9,"latency_cold_batch":30},"evidence":{"hypothesis_check":"x","metric_definitions":$definitions,"units":$units,"measurement_protocol":$protocol,"variants":$variants,"criterion":$goodCriterion,"comparisons":[],"label_independence":{"labels_independent_from_feature":false},"counterexamples":["edge"],"applicability":"synthetic","tradeoffs":[]}}""").jsonObject)
        val analysis = AthenaAgent.buildExperimentAnalysisPrompt("Q", "H", "C", "P", "M", "code", "{}", "{}", audit.summary())
        for (needle in listOf("исходные критерии проекта", "знаменатель", "не проверены", "опровержением всей гипотезы", "вменённые")) {
            assertTrue("analysis prompt missing: $needle", analysis.user.contains(needle, ignoreCase = true))
        }
    }
}
