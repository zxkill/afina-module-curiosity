package dev.afina.modules.curiosity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fresh independent acceptance cases derived from AFINA-004/§15, not from earlier fixtures. */
class Stage16IndependentAcceptanceTest {
    private fun eval(
        outcome: String,
        metrics: String,
        variants: String,
        units: String,
        protocol: String,
        criterion: String,
        definitions: String = """{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp"}""",
        comparisons: String = "[]",
        tradeoffs: String = "[]",
        independence: String = "false",
        counterexamples: String = """["fresh boundary case"]""",
    ): ExperimentAudit {
        val obj = Json.parseToJsonElement(
            """{"outcome":"$outcome","metrics":$metrics,"observation":"independent synthetic case","evidence":{
              "hypothesis_check":"independent 3-part criterion","metric_definitions":$definitions,"units":$units,
              "measurement_protocol":$protocol,"variants":$variants,"criterion":$criterion,
              "comparisons":$comparisons,"label_independence":$independence,"counterexamples":$counterexamples,
              "applicability":"synthetic independent check","tradeoffs":$tradeoffs}}"""
        ).jsonObject
        return ExperimentEvaluator.audit(obj, "independent-code", "{}")
    }

    private val goodVariants = """{
      "control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},
      "candidate":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":0,"tn":140,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}
    }"""
    private val goodUnits = """{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"ms"}"""
    private val goodProtocol = """{"feature":"spectral score","label":"synthetic truth","split":"fresh holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"}"""
    private val goodMetrics = """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0,"lat_candidate":42.5}"""
    private val goodCriterion = """{"all_of":[{"metric":"fpr_candidate","op":"<=","other_metric":"fpr_control"},{"metric":"rec_candidate","op":">=","value":0.95},{"metric":"lat_candidate","op":"<=","value":50}],"success_outcome":"success","failure_outcome":"falsified"}"""

    @Test fun stage16_independentPositiveControlAndRawNumberRejections() {
        val good = eval("success", goodMetrics, goodVariants, goodUnits, goodProtocol, goodCriterion)
        assertTrue("fresh positive control: ${good.blockers}", good.canConfirm)

        // No observations.
        val empty = eval("success", goodMetrics,
            """{"control":{"positives":0,"negatives":0,"tp":0,"fn":0,"fp":0,"tn":0,"latency_measured_n":0,"latency_imputed_n":0},"candidate":{"positives":0,"negatives":0,"tp":0,"fn":0,"fp":0,"tn":0,"latency_measured_n":0,"latency_imputed_n":0}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(empty.canConfirm)
        assertTrue(empty.blockers.any { it.startsWith("no_observations") })

        // TP exceeds positives and negative FN.
        val badTp = eval("success", goodMetrics,
            """{"control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0},"candidate":{"positives":60,"negatives":140,"tp":61,"fn":-1,"fp":0,"tn":140,"latency_measured_n":61,"latency_imputed_n":0}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(badTp.canConfirm)
        assertTrue(badTp.blockers.any { it.startsWith("negative_counter") })
        assertTrue(badTp.blockers.any { it.startsWith("tp_exceeds_positives") })

        // Fraction above 1 and negative count metric.
        val badNumbers = eval("success", """{"fpr_control":1.5,"fpr_candidate":-0.1,"rec_candidate":1.0,"lat_candidate":42.5}""",
            goodVariants, goodUnits, goodProtocol, goodCriterion)
        assertFalse(badNumbers.canConfirm)
        assertTrue(badNumbers.blockers.any { it.startsWith("metric_out_of_range:fpr_control") })
        assertTrue(badNumbers.blockers.any { it.startsWith("metric_out_of_range:fpr_candidate") })

        // One latency measurement per detected positive; 61 measurements against tp=60 is inconsistent.
        val badMeasured = eval("success", goodMetrics,
            """{"control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0},"candidate":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":0,"tn":140,"latency_measured_n":61,"latency_imputed_n":0}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(badMeasured.canConfirm)
        assertTrue(badMeasured.blockers.any { it.startsWith("latency_measured_n_mismatch") })

        // Missing latency count is not a zero measurement.
        val missingLatency = eval("success", goodMetrics,
            """{"control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0},"candidate":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":0,"tn":140,"latency_imputed_n":0}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(missingLatency.canConfirm)
        assertTrue(missingLatency.blockers.any { it.startsWith("latency_accounting_missing") })
    }

    @Test fun stage16_independentCriterionPartsProtocolAndUnits() {
        // Every single criterion component can fail; success is never accepted then.
        val failLatency = eval("success", """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0,"lat_candidate":55.0}""",
            goodVariants, goodUnits, goodProtocol, goodCriterion)
        assertFalse(failLatency.canConfirm)
        assertTrue(failLatency.blockers.contains("criterion_failed:lat_candidate <= 50"))
        assertTrue(failLatency.blockers.contains("success_without_meeting_criterion"))

        val failRecall = eval("success", """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":0.90,"lat_candidate":42.5}""",
            """{"control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},"candidate":{"positives":60,"negatives":140,"tp":54,"fn":6,"fp":0,"tn":140,"latency_measured_n":54,"latency_imputed_n":6,"latency_imputation_rule":"measured tp only"}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(failRecall.canConfirm)
        assertTrue(failRecall.blockers.contains("criterion_failed:rec_candidate >= 0.95"))
        assertTrue(failRecall.blockers.none { it.startsWith("rec_inconsistent") || it.startsWith("metric_inconsistent") })

        val failFpr = eval("success", """{"fpr_control":0.0214,"fpr_candidate":0.5,"rec_candidate":1.0,"lat_candidate":42.5}""",
            """{"control":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":3,"tn":137,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"},"candidate":{"positives":60,"negatives":140,"tp":60,"fn":0,"fp":70,"tn":70,"latency_measured_n":60,"latency_imputed_n":0,"latency_imputation_rule":"measured only"}}""",
            goodUnits, goodProtocol, goodCriterion)
        assertFalse(failFpr.canConfirm)
        assertTrue(failFpr.blockers.contains("criterion_failed:fpr_candidate <= fpr_control"))
        assertTrue(failFpr.blockers.none { it.startsWith("metric_inconsistent") })

        // Missing metric referenced by criterion cannot be silently treated as zero.
        val missingCritMetric = eval("success", """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":1.0}""",
            goodVariants, goodUnits, goodProtocol, goodCriterion)
        assertFalse(missingCritMetric.canConfirm)
        assertTrue(missingCritMetric.blockers.any { it.startsWith("criterion_metric_missing:lat_candidate") })

        // Wrong latency unit or unsupported protocol basis.
        val wrongUnit = eval("success", goodMetrics, goodVariants,
            """{"fpr_control":"fraction","fpr_candidate":"fraction","rec_candidate":"fraction","lat_candidate":"count"}""",
            goodProtocol, goodCriterion)
        assertFalse(wrongUnit.canConfirm)
        assertTrue(wrongUnit.blockers.any { it.contains("lat_candidate") && it.startsWith("unit_kind_mismatch") })

        val missVariants = """{"control":{"positives":60,"negatives":140,"tp":57,"fn":3,"fp":3,"tn":137,"latency_measured_n":57,"latency_imputed_n":3},"candidate":{"positives":60,"negatives":140,"tp":57,"fn":3,"fp":0,"tn":140,"latency_measured_n":57,"latency_imputed_n":3}}"""
        val missCriterion = """{"all_of":[{"metric":"rec_candidate","op":">","value":0.95}],"success_outcome":"success","failure_outcome":"falsified"}"""
        val allPosBasis = eval("falsified", """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":0.95,"lat_candidate":42.5}""",
            missVariants, goodUnits,
            """{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"all_positives_with_imputed"}""",
            missCriterion)
        assertTrue(allPosBasis.blockers.any { it.startsWith("imputed_latency") })
        val detectedOnlyBasis = eval("falsified", """{"fpr_control":0.0214,"fpr_candidate":0.0,"rec_candidate":0.95,"lat_candidate":42.5}""",
            missVariants, goodUnits, goodProtocol, missCriterion)
        assertFalse(detectedOnlyBasis.blockers.any { it.startsWith("imputed_latency") })
        assertFalse(detectedOnlyBasis.blockers.any { it.startsWith("latency_measured_n_mismatch") })
        assertTrue(detectedOnlyBasis.blockers.any { it == "outcome_not_success:falsified" })

        // Missing units/protocol/criterion on legacy-shaped evidence.
        val legacy = eval("falsified", """{"err_a":0.31,"err_b":0.29}""", goodVariants, "{}", "{}", "{}")
        assertFalse(legacy.canConfirm)
        assertTrue(legacy.blockers.contains("units_missing"))
        assertTrue(legacy.blockers.contains("measurement_protocol_missing"))
        assertTrue(legacy.blockers.contains("criterion_missing"))
    }
}
