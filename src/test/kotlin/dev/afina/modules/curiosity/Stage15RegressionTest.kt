package dev.afina.modules.curiosity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Section-15 regressions: reject fabricated/inconsistent experiment evidence and
 * verify declared units, measurement protocol, success criterion and metric meaning.
 */
class Stage15RegressionTest {
    private val goodVariants = """{"default":{"positives":100,"negatives":900,"tp":100,"fn":0,"fp":0,"tn":900,"latency_measured_n":100,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
    private val goodUnits = """{"accuracy":"fraction","latency_ms":"ms"}"""
    private val goodProtocol = """{"feature":"predictor score","label":"binary truth","split":"fixed holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}"""
    private val goodCriterion = """{"all_of":[{"metric":"accuracy","op":">=","value":0.9}],"success_outcome":"success","failure_outcome":"falsified"}"""
    private val goodMetrics = """{"accuracy":1.0,"latency_ms":12.5}"""
    private val goodDefinitions = """{"accuracy":"(tp+tn)/(positives+negatives) over holdout","latency_ms":"mean measured detection delay"}"""

    private fun result(
        outcome: String = "success",
        metrics: String = goodMetrics,
        variants: String = goodVariants,
        units: String = goodUnits,
        protocol: String = goodProtocol,
        criterion: String = goodCriterion,
        definitions: String = goodDefinitions,
        comparisons: String = "[]",
        tradeoffs: String = "[]",
        labelIndependence: String = """{"labels_independent_from_feature":false,"note":"labels depend on the feature"}""",
        counterexamples: String = """["checked borderline and missed-event cases"]""",
        applicability: String = "synthetic holdout only",
        hypothesisCheck: String = "criterion checked against truth labels",
    ): JsonObject = Json.parseToJsonElement(
        """{"outcome":"$outcome","metrics":$metrics,"observation":"synthetic audit case","evidence":{
          "hypothesis_check":"$hypothesisCheck","metric_definitions":$definitions,"units":$units,
          "measurement_protocol":$protocol,"variants":$variants,"criterion":$criterion,
          "comparisons":$comparisons,"label_independence":$labelIndependence,"counterexamples":$counterexamples,
          "applicability":"$applicability","tradeoffs":$tradeoffs}}"""
    ).jsonObject

    @Test fun stage15_rejectsNoObservationsNegativeCountsRangeViolationAndLatencyCountMismatch() {
        // 1. All four counters zero is not evidence of anything.
        val zeroVariants = """{"default":{"positives":0,"negatives":0,"tp":0,"fn":0,"fp":0,"tn":0,"latency_measured_n":0,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
        val zero = ExperimentEvaluator.audit(result(
            metrics = """{"accuracy":0.0,"latency_ms":0.0}""", variants = zeroVariants,
            criterion = """{"all_of":[{"metric":"accuracy","op":">=","value":0.0}],"success_outcome":"success","failure_outcome":"falsified"}""",
        ))
        assertFalse("zero observations must not allow confirm: ${zero.blockers}", zero.canConfirm)
        assertTrue(zero.blockers.any { it.startsWith("no_observations") })

        // 2. TP=11, FN=-1, positives=10: negative counters and impossible confusion matrix.
        val negativeVariants = """{"default":{"positives":10,"negatives":10,"tp":11,"fn":-1,"fp":0,"tn":10,"latency_measured_n":11,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
        val negative = ExperimentEvaluator.audit(result(
            variants = negativeVariants,
            metrics = """{"accuracy":1.0}""", units = """{"accuracy":"fraction"}""",
        ))
        assertFalse("negative counters must block confirm: ${negative.blockers}", negative.canConfirm)
        assertTrue(negative.blockers.any { it.startsWith("negative_counter") })

        // 3. TP greater than positives cannot be rescued by arithmetic or formula.
        val tooManyPositives = """{"default":{"positives":10,"negatives":10,"tp":11,"fn":0,"fp":0,"tn":10,"latency_measured_n":11,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
        val tpOver = ExperimentEvaluator.audit(result(
            variants = tooManyPositives, metrics = """{"accuracy":1.0}""", units = """{"accuracy":"fraction"}"""))
        assertFalse(tpOver.canConfirm)
        assertTrue(tpOver.blockers.any { it.startsWith("inconsistent_positives") || it.startsWith("tp_exceeds_positives") })

        // 4. TP=10, FN=0, but 500 latency measurements for one detection per event is inconsistent.
        val measured500 = """{"default":{"positives":10,"negatives":10,"tp":10,"fn":0,"fp":0,"tn":10,"latency_measured_n":500,"latency_imputed_n":0,"latency_imputation_rule":"none"}}"""
        val latencyCount = ExperimentEvaluator.audit(result(
            variants = measured500, metrics = """{"accuracy":1.0}""", units = """{"accuracy":"fraction"}"""))
        assertFalse("latency measured count must match detections: ${latencyCount.blockers}", latencyCount.canConfirm)
        assertTrue(latencyCount.blockers.any { it.startsWith("latency_measured_n_mismatch") })

        // 5. Declared fraction above 1 (recall=1.2) and negative count metrics are invalid.
        val badRate = ExperimentEvaluator.audit(result(
            metrics = """{"accuracy":1.0,"recall":1.2}""", units = """{"accuracy":"fraction","recall":"fraction"}"""))
        assertFalse(badRate.canConfirm)
        assertTrue(badRate.blockers.any { it.contains("recall") && (it.startsWith("metric_out_of_range") || it.startsWith("rate_out_of_range")) })

        val negativeMetric = ExperimentEvaluator.audit(result(
            metrics = """{"accuracy":1.0,"false_stops":-3}""", units = """{"accuracy":"fraction","false_stops":"count"}"""))
        assertFalse(negativeMetric.canConfirm)
        assertTrue(negativeMetric.blockers.any { it.contains("false_stops") })

        // 6. Positive control: complete, consistent evidence may confirm.
        val good = ExperimentEvaluator.audit(result())
        assertTrue("valid positive control must confirm: ${good.blockers}", good.canConfirm)
    }

    @Test fun stage15_verifiesSuccessCriterionUnitsProtocolAndOldCycleMeaning() {
        val cycVariants = """{
          "a":{"positives":60,"negatives":100,"tp":60,"fn":0,"fp":20,"tn":80,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
          "b":{"positives":60,"negatives":100,"tp":60,"fn":0,"fp":30,"tn":70,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
        }"""
        val cycFailVariants = """{
          "a":{"positives":60,"negatives":100,"tp":60,"fn":0,"fp":40,"tn":60,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
          "b":{"positives":60,"negatives":100,"tp":60,"fn":0,"fp":30,"tn":70,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
        }"""
        val cycMetrics = """{"fpr_a":0.2,"fpr_b":0.3,"latency_a":50,"latency_b":60}"""
        val cycUnits = """{"fpr_a":"fraction","fpr_b":"fraction","latency_a":"ms","latency_b":"ms"}"""
        val cycProtocol = """{"feature":"noise band condition","label":"intelligibility outcome","split":"fixed holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}"""
        val cycCriterion = """{"all_of":[{"metric":"fpr_a","op":"<","other_metric":"fpr_b"},{"metric":"latency_a","op":"<=","other_metric":"latency_b"}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val cycDefs = """{"fpr":"fp/negatives fraction","latency_a":"mean measured latency ms for a","latency_b":"mean measured latency ms for b"}"""

        val pass = ExperimentEvaluator.audit(result(variants = cycVariants, metrics = cycMetrics, units = cycUnits, protocol = cycProtocol, criterion = cycCriterion, definitions = cycDefs))
        assertTrue("all parts of criterion pass: ${pass.blockers}", pass.canConfirm)

        // Failure of each criterion part while code/outcome still says success must be blocked.
        val failError = ExperimentEvaluator.audit(result(
            outcome = "success", variants = cycFailVariants, metrics = """{"fpr_a":0.4,"fpr_b":0.3,"latency_a":50,"latency_b":60}""",
            units = cycUnits, protocol = cycProtocol, criterion = cycCriterion, definitions = cycDefs))
        assertFalse(failError.canConfirm)
        assertTrue(failError.blockers.any { it == "success_without_meeting_criterion" || it == "outcome_contradicts_criterion" })
        assertTrue(failError.blockers.contains("criterion_failed:fpr_a < fpr_b"))

        val failLatency = ExperimentEvaluator.audit(result(
            outcome = "success", variants = cycVariants, metrics = """{"fpr_a":0.2,"fpr_b":0.3,"latency_a":70,"latency_b":60}""",
            units = cycUnits, protocol = cycProtocol, criterion = cycCriterion, definitions = cycDefs))
        assertFalse(failLatency.canConfirm)
        assertTrue(failLatency.blockers.any { it == "success_without_meeting_criterion" || it == "outcome_contradicts_criterion" })
        assertTrue(failLatency.blockers.contains("criterion_failed:latency_a <= latency_b"))

        val missingMetric = ExperimentEvaluator.audit(result(
            outcome = "success", variants = cycVariants, metrics = """{"fpr_a":0.2,"fpr_b":0.3,"latency_a":50}""",
            units = cycUnits, protocol = cycProtocol, criterion = cycCriterion, definitions = cycDefs))
        assertFalse(missingMetric.canConfirm)
        assertTrue(missingMetric.blockers.any { it.startsWith("criterion_metric_missing") })

        // Passing criterion with outcome falsified is inconsistent too.
        val wrongOutcome = ExperimentEvaluator.audit(result(
            outcome = "falsified", variants = cycVariants, metrics = cycMetrics, units = cycUnits, protocol = cycProtocol,
            criterion = cycCriterion, definitions = cycDefs))
        assertFalse(wrongOutcome.canConfirm)
        assertTrue(wrongOutcome.blockers.any { it == "outcome_contradicts_criterion" || it == "outcome_not_success" })

        // Old cycle pattern: no units/protocol/criterion and latency described as abs(y-s) noise amplitude.
        val oldCycle = ExperimentEvaluator.audit(result(
            outcome = "falsified",
            metrics = """{"error_a":0.326,"error_b":0.351,"latency_a":0.944,"latency_b":0.717}""",
            units = "{}", protocol = "{}", criterion = "{}",
            definitions = """{"error_a":"fn/positives","error_b":"fn/positives","latency_a":"mean(abs(y-s)) over tp","latency_b":"mean(abs(y-s)) over tp"}""",
        ))
        assertFalse(oldCycle.canConfirm)
        assertTrue(oldCycle.blockers.any { it == "units_missing" || it.startsWith("unit_missing") })
        assertTrue(oldCycle.blockers.any { it == "measurement_protocol_missing" || it.startsWith("measurement_protocol") })
        assertTrue(oldCycle.blockers.any { it == "criterion_missing" })

        val withMiss = """{"default":{"positives":100,"negatives":900,"tp":90,"fn":10,"fp":0,"tn":900,"latency_measured_n":90,"latency_imputed_n":10,"latency_imputation_rule":"separate"}}"""
        val failCrit = """{"all_of":[{"metric":"accuracy","op":">=","value":0.95}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val detectedOnly = ExperimentEvaluator.audit(result(
            outcome = "falsified", variants = withMiss,
            protocol = """{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}""",
            criterion = failCrit))
        assertFalse(detectedOnly.blockers.any { it.startsWith("imputed_latency") })
        assertTrue(detectedOnly.notes.any { it.contains("не входят") })
        val allPos = ExperimentEvaluator.audit(result(
            outcome = "falsified", variants = withMiss,
            protocol = """{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"all_positives_with_imputed"}""",
            criterion = failCrit))
        assertTrue(allPos.blockers.any { it.startsWith("imputed_latency") })
        val missingMeasure = """{"default":{"positives":100,"negatives":900,"tp":90,"fn":10,"fp":0,"tn":900,"latency_measured_n":90}}"""
        val noImputedCount = ExperimentEvaluator.audit(result(outcome = "falsified", variants = missingMeasure, criterion = failCrit))
        assertTrue(noImputedCount.blockers.any { it.startsWith("latency_accounting_missing") })

        // Wrong unit kind, missing protocol latency basis, and inconsistent protocol are blocked.
        val wrongUnit = ExperimentEvaluator.audit(result(
            variants = cycVariants, metrics = cycMetrics, units = """{"fpr_a":"fraction","fpr_b":"fraction","latency_a":"count","latency_b":"ms"}""",
            protocol = cycProtocol, criterion = cycCriterion, definitions = cycDefs))
        assertFalse(wrongUnit.canConfirm)
        assertTrue(wrongUnit.blockers.any { it.contains("latency_a") && (it.contains("unit") || it.contains("metric_out_of_range")) })

        val wrongProtocol = ExperimentEvaluator.audit(result(
            variants = cycVariants, metrics = cycMetrics, units = cycUnits,
            protocol = """{"feature":"noise band","label":"truth","split":"holdout","latency_measured_on":"fp","latency_imputed_on":"fn","latency_measured_unit":"ms"}""",
            criterion = cycCriterion, definitions = cycDefs))
        assertFalse(wrongProtocol.canConfirm)
        assertTrue(wrongProtocol.blockers.any { it.startsWith("protocol_latency_measured_on") || it.contains("protocol") })
    }

    @Test fun stage16_promptsDemandUnitsProtocolCriterionAndMetricSemantics() {
        val author = AthenaAgent.buildAuthorExperimentPrompt("Q", "H", "C", "S", emptyList(), emptyList(), "")
        for (needle in listOf("units", "measurement_protocol", "criterion", "latency_measured_on", "latency_imputed_on", "latency_measured_unit", "latency_metric_basis", "what the metric measures", "abs(")) {
            assertTrue("author prompt missing $needle", author.user.contains(needle, ignoreCase = true))
        }
        val audit = ExperimentEvaluator.audit(result())
        assertTrue(audit.canConfirm)
        val analysis = AthenaAgent.buildExperimentAnalysisPrompt(
            "Q", "H", "C", "P", "M", "code marker", "{}", "{}", audit.summary())
        for (needle in listOf("units", "measurement_protocol", "criterion", "abs(", "meaning", "criterion", "latency_measured_on")) {
            assertTrue("analysis prompt missing $needle", analysis.user.contains(needle, ignoreCase = true))
        }
    }
}

