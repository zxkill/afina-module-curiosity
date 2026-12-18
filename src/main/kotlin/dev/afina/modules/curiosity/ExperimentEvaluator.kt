package dev.afina.modules.curiosity

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ExperimentAudit(
    val evidencePresent: Boolean,
    val blockers: List<String>,
    val notes: List<String>,
    val missingEvidence: List<String>,
    val metrics: Map<String, Double>,
    val derived: Map<String, Double>,
    val missedEvents: Map<String, Double>,
    val imputedLatency: Map<String, Double>,
    val tradeoffDetected: Boolean,
    val tradeoffs: List<String>,
    val labelIndependentOfFeature: Boolean?,
) {
    val canConfirm: Boolean get() = blockers.isEmpty()
    val recommendedDecision: String
        get() = when {
            blockers.any { it.startsWith("zero_recall") || it == "missed_events_with_success" } -> "close_falsified"
            tradeoffDetected -> "revise_hypothesis"
            blockers.isNotEmpty() -> "needs_more_data"
            else -> "confirm"
        }

    fun summary(): String = buildString {
        append("evidence=").append(if (evidencePresent) "present" else "missing")
        if (metrics.isNotEmpty()) append("; metrics=").append(metrics.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (derived.isNotEmpty()) append("; derived=").append(derived.entries.joinToString(", ") { "${it.key}=${rounded(it.value)}" })
        if (missedEvents.isNotEmpty()) append("; missed=").append(missedEvents.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (imputedLatency.isNotEmpty()) append("; imputed_latency=").append(imputedLatency.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (blockers.isNotEmpty()) append("; blockers=").append(blockers.joinToString(", "))
        if (notes.isNotEmpty()) append("; notes=").append(notes.joinToString(" | "))
        append("; recommended=").append(recommendedDecision)
    }

    fun toJson(): String = buildJsonObject {
        put("evidence_present", evidencePresent)
        put("can_confirm", canConfirm)
        put("recommended_decision", recommendedDecision)
        put("tradeoff_detected", tradeoffDetected)
        put("blockers", buildJsonArray { blockers.forEach { add(JsonPrimitive(it)) } })
        put("notes", buildJsonArray { notes.forEach { add(JsonPrimitive(it)) } })
        put("missing_evidence", buildJsonArray { missingEvidence.forEach { add(JsonPrimitive(it)) } })
        put("metrics", buildJsonObject { metrics.forEach { (k, v) -> put(k, v) } })
        put("derived", buildJsonObject { derived.forEach { (k, v) -> put(k, v) } })
        put("missed_events", buildJsonObject { missedEvents.forEach { (k, v) -> put(k, v) } })
        put("imputed_latency", buildJsonObject { imputedLatency.forEach { (k, v) -> put(k, v) } })
        put("tradeoffs", buildJsonArray { tradeoffs.forEach { add(JsonPrimitive(it)) } })
        put("label_independent_of_feature", labelIndependentOfFeature)
    }.toString()

    private fun rounded(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.4f".format(v)
}

object ExperimentEvaluator {
    private val latencyThresholdMetric = Regex("^latency_ms_([0-9]+(?:\\.[0-9]+)?)$", RegexOption.IGNORE_CASE)

    fun audit(result: JsonObject, code: String = "", inputJson: String = ""): ExperimentAudit {
        val scriptResult = extractScriptResult(result)
        val declaredOutcome = str(scriptResult, "outcome")
        val metrics = extractMetrics(scriptResult)
        val evidence = scriptResult["evidence"] as? JsonObject
        val blockers = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val derived = linkedMapOf<String, Double>()
        val missed = linkedMapOf<String, Double>()
        val imputed = linkedMapOf<String, Double>()
        var tradeoffDetected = false
        val tradeoffLines = mutableListOf<String>()
        var labelIndependent: Boolean? = null

        if (evidence == null) {
            blockers += "evidence_missing"
            missing += "evidence"
            notes += "Результат не содержит блока evidence: нельзя проверить полноту метрик, пропущенные события, учёт задержки, независимость меток и компромиссы."
            // Generic sanity checks on legacy metric names (not specific to one experiment).
            val positives = metrics["true_stops"] ?: metrics["positives"] ?: metrics["positive_n"]
            for ((key, value) in metrics) {
                val m = latencyThresholdMetric.matchEntire(key) ?: continue
                val threshold = m.groupValues[1].toDoubleOrNull() ?: continue
                if (positives != null && positives > 0 && kotlin.math.abs(value - threshold) < 1e-6) {
                    notes += "$key ровно равно порогу $threshold при positives=${positives.toLong()}: похоже на вменённую задержку для пропущенных событий, а не измеренную задержку обнаруженных."
                }
            }
            if ((positives ?: 0.0) > 0) {
                blockers += "missed_events_unreported"
                missing += "missed_events_or_recall"
            }
            if (declaredOutcome == "success") blockers += "success_without_evidence"
        } else {
            val variants = extractVariants(evidence)
            if (variants.isEmpty()) {
                blockers += "evidence_counts_missing"
                missing += "counts"
            }
            for ((name, v) in variants) {
                val tp = int(v, "tp", "true_positives")
                val fn = int(v, "fn", "false_negatives", "missed_events")
                val fp = int(v, "fp", "false_positives")
                val tn = int(v, "tn", "true_negatives")
                val positives = int(v, "positives", "positive_n", "true_stops") ?: if (tp != null && fn != null) tp + fn else null
                val negatives = int(v, "negatives", "negative_n") ?: if (fp != null && tn != null) fp + tn else null
                if (tp == null || fn == null || fp == null || tn == null || positives == null || negatives == null) {
                    blockers += "evidence_counts_incomplete"
                    missing += "confusion_matrix:$name"
                } else {
                    if (tp + fn != positives) {
                        blockers += "inconsistent_positives:$name"
                        notes += "Вариант $name: tp+fn=${tp + fn} не совпадает с positives=$positives."
                    }
                    if (fp + tn != negatives) {
                        blockers += "inconsistent_negatives:$name"
                        notes += "Вариант $name: fp+tn=${fp + tn} не совпадает с negatives=$negatives."
                    }
                    val total = int(v, "total", "n", "holdout_n")
                    if (total != null && positives + negatives != total) {
                        blockers += "inconsistent_total:$name"
                        notes += "Вариант $name: positives+negatives=${positives + negatives} не совпадает с total=$total."
                    }
                    val declMissed = int(v, "missed", "missed_count") ?: missedCount(v)
                    if (declMissed != null && declMissed != fn) {
                        blockers += "inconsistent_missed_events:$name"
                        notes += "Вариант $name: missed=$declMissed не совпадает с fn=$fn."
                    }
                    missed[name] = fn.toDouble()
                    val recall = if (positives > 0) tp.toDouble() / positives else 1.0
                    val precision = if (tp + fp > 0) tp.toDouble() / (tp + fp) else 0.0
                    val fpr = if (negatives > 0) fp.toDouble() / negatives else 0.0
                    derived["recall_$name"] = recall
                    derived["precision_$name"] = precision
                    derived["false_positive_rate_$name"] = fpr
                    if (positives > 0 && tp == 0) {
                        blockers += "zero_recall:$name"
                        if (declaredOutcome == "success") blockers += "zero_recall_hidden_under_success:$name"
                    }
                    if (fn > 0) {
                        if (declaredOutcome == "success") blockers += "missed_events_with_success:$name"
                    }
                }
                // Latency accounting: measured vs imputed missed events.
                val latencyObj = v["latency"] as? JsonObject
                val measuredN = int(v, "latency_measured_n", "measured_n", "latency_measured_count")
                    ?: latencyObj?.let { int(it, "measured_n", "measured_count", "measured") }
                val imputedN = int(v, "latency_imputed_n", "imputed_n", "latency_imputed_count")
                    ?: latencyObj?.let { int(it, "imputed_n", "imputed_count", "imputed") }
                val rule = str(v, "latency_imputation_rule").ifBlank { str(latencyObj ?: JsonObject(emptyMap()), "imputation_rule", "rule") }
                if (measuredN == null && imputedN == null) {
                    blockers += "latency_accounting_missing:$name"
                    missing += "latency_measured_and_imputed:$name"
                } else {
                    val im = imputedN ?: 0
                    val meas = measuredN ?: 0
                    imputed[name] = im.toDouble()
                    if (im > 0) {
                        blockers += "imputed_latency:$name"
                        notes += "Вариант $name: в средней задержке $im вменённых значений (измерено $meas)" +
                            (if (rule.isNotBlank()) ", правило: $rule" else "") + "; вменённая задержка не является измеренной задержкой обнаруженных событий."
                    }
                    val positives = int(v, "positives", "positive_n", "true_stops")
                    if (positives != null && im > positives) {
                        blockers += "latency_denominator_exceeds_positives:$name"
                    }
                    if (im > 0 && meas == 0) blockers += "all_latency_imputed:$name"
                }
            }
            // Evidence completeness checks (do not allow confirm on bare numbers).
            if (str(evidence, "hypothesis_check").isBlank()) missing += "hypothesis_check"
            if ((evidence["metric_definitions"] as? JsonObject)?.isEmpty() != false) missing += "metric_definitions"
            if (evidence["counterexamples"] !is JsonArray) missing += "counterexamples"
            else {
                val arr = evidence["counterexamples"] as JsonArray
                val hasErrors = variants.values.any { v ->
                    (int(v, "fn", "false_negatives", "missed_events") ?: 0) > 0 || (int(v, "fp", "false_positives") ?: 0) > 0
                }
                if (hasErrors && arr.isEmpty()) blockers += "counterexamples_missing"
            }
            if (str(evidence, "applicability").isBlank()) missing += "applicability"
            if (evidence["tradeoffs"] !is JsonArray) missing += "tradeoffs"
            if (str(evidence, "independence_note").isBlank() && evidence["label_independence"] == null) missing += "label_independence"
            // Tradeoffs declared or computed from comparisons.
            val declaredTradeoffs = (evidence["tradeoffs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotBlank() } ?: emptyList()
            tradeoffLines += declaredTradeoffs
            if (declaredTradeoffs.isNotEmpty()) tradeoffDetected = true
            val comparisons = evidence["comparisons"] as? JsonArray
            if (comparisons != null) {
                var improved = false; var worsened = false
                for (el in comparisons) {
                    val c = el as? JsonObject ?: continue
                    val metric = str(c, "metric")
                    val baseline = num(c, "baseline")
                    val candidate = num(c, "candidate")
                    val better = str(c, "better").lowercase()
                    if (baseline == null || candidate == null || better !in setOf("higher", "lower")) continue
                    val delta = candidate - baseline
                    val good = if (better == "higher") delta > 0 else delta < 0
                    if (kotlin.math.abs(delta) > 1e-12) {
                        if (good) improved = true else worsened = true
                        if (!good) tradeoffLines += "$metric ухудшилась: $baseline → $candidate"
                        else tradeoffLines += "$metric улучшилась: $baseline → $candidate"
                    }
                }
                if (improved && worsened) {
                    tradeoffDetected = true
                    blockers += "tradeoff_improvement_with_regression"
                    notes += "Одна метрика улучшилась, другая ухудшилась: это компромисс, а не чистое подтверждение."
                }
            }
            // Label/method independence.
            val indEl = evidence["label_independence"]
            val indBool = when (indEl) {
                is JsonPrimitive -> indEl.booleanOrNull
                is JsonObject -> (indEl["labels_independent_from_feature"] ?: indEl["independent"] ?: indEl["labels_independent"])?.let { (it as? JsonPrimitive)?.booleanOrNull }
                else -> null
            }
            labelIndependent = indBool
            if (indBool == null) {
                missing += "label_independence_flag"
            } else if (indBool) {
                blockers += "labels_independent_of_feature"
                notes += "Метки/истина независимы от признака или метода: порог по этому признаку не может содержательно обнаруживать метки."
            }
            if (missing.isNotEmpty()) {
                blockers += "evidence_incomplete:" + missing.joinToString(",")
            }
        }
        if (tradeoffDetected && blockers.none { it == "tradeoff_improvement_with_regression" || it == "tradeoff_declared" }) {
            blockers += "tradeoff_declared"
        }
        val uniqBlockers = blockers.distinct()
        val uniqNotes = notes.distinct()
        val uniqMissing = missing.distinct()
        return ExperimentAudit(
            evidencePresent = evidence != null, blockers = uniqBlockers, notes = uniqNotes,
            missingEvidence = uniqMissing, metrics = metrics, derived = derived,
            missedEvents = missed, imputedLatency = imputed, tradeoffDetected = tradeoffDetected,
            tradeoffs = tradeoffLines.distinct(), labelIndependentOfFeature = labelIndependent,
        )
    }

    private fun extractScriptResult(result: JsonObject): JsonObject {
        val wrapped = result["metrics"] as? JsonObject
        if (wrapped != null && (wrapped["outcome"] is JsonPrimitive || wrapped["evidence"] is JsonObject || wrapped["metrics"] is JsonObject)) {
            return wrapped
        }
        return result
    }

    private fun extractMetrics(scriptResult: JsonObject): Map<String, Double> {
        val out = linkedMapOf<String, Double>()
        val candidates = listOfNotNull(scriptResult["metrics"] as? JsonObject, scriptResult)
        for (obj in candidates) {
            for ((k, v) in obj) {
                val p = v as? JsonPrimitive ?: continue
                if (p.isString) continue
                val d = p.doubleOrNull ?: continue
                if (k !in out) out[k] = d
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    private fun extractVariants(evidence: JsonObject): LinkedHashMap<String, JsonObject> {
        val out = linkedMapOf<String, JsonObject>()
        (evidence["variants"] as? JsonObject)?.forEach { (k, v) -> (v as? JsonObject)?.let { out[k] = it } }
        if (out.isEmpty()) {
            (evidence["confusion"] as? JsonObject)?.forEach { (k, v) ->
                (v as? JsonObject)?.let { out[k] = it }
            }
        }
        if (out.isEmpty()) {
            val hasCounts = listOf("tp", "fn", "fp", "tn", "true_positives", "false_negatives", "false_positives", "true_negatives")
                .any { evidence.containsKey(it) }
            if (hasCounts) out["default"] = evidence
        }
        return out
    }

    private fun int(o: JsonObject, vararg names: String): Int? {
        for (n in names) {
            val p = o[n] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.doubleOrNull?.let { if (it == it.toLong().toDouble()) return it.toInt() }
        }
        return null
    }

    private fun num(o: JsonObject, name: String): Double? =
        (o[name] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }

    private fun str(o: JsonObject, vararg names: String): String {
        for (n in names) {
            val p = o[n] as? JsonPrimitive ?: continue
            if (!p.isString) continue
            p.contentOrNull?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    private fun missedCount(v: JsonObject): Int? {
        val m = v["missed_events"] ?: return null
        return when (m) {
            is JsonPrimitive -> m.intOrNull
            is JsonObject -> int(m, "count", "total", "missing", "fn")
            else -> null
        }
    }
}
