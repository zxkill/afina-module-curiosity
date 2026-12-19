package dev.afina.modules.curiosity

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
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
    val criterionPassed: Boolean? = null,
    val criterionFailures: List<String> = emptyList(),
    val worsenedComparisons: List<String> = emptyList(),
    val units: Map<String, String> = emptyMap(),
    val metricChecks: Map<String, String> = emptyMap(),
    val latencyChecks: Map<String, String> = emptyMap(),
    val verifiedMetrics: Map<String, Double> = emptyMap(),
) {
    val canConfirm: Boolean get() = blockers.isEmpty()
    /** Blockers that make a finding unreliable, as opposed to a valid negative/tradeoff outcome. */
    val dataBlockers: List<String> get() = blockers.filter { isDataBlocker(it) }
    /** Whether this result may be shared as a finding without propagating broken/ambiguous metadata. */
    val publishable: Boolean get() = evidencePresent && dataBlockers.isEmpty()
    val recommendedDecision: String
        get() = when {
            criterionPassed == null && blockers.any { isEvaluabilityBlocker(it) } -> "needs_more_data"
            blockers.any { it.startsWith("zero_recall") || it == "missed_events_with_success" } -> "close_falsified"
            tradeoffDetected || criterionPassed == false -> "revise_hypothesis"
            blockers.isNotEmpty() -> "needs_more_data"
            else -> "confirm"
        }

    fun summary(): String = buildString {
        append("evidence=").append(if (evidencePresent) "present" else "missing")
        if (metrics.isNotEmpty()) append("; metrics=").append(metrics.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (derived.isNotEmpty()) append("; derived=").append(derived.entries.joinToString(", ") { "${it.key}=${rounded(it.value)}" })
        if (missedEvents.isNotEmpty()) append("; missed=").append(missedEvents.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (imputedLatency.isNotEmpty()) append("; imputed_latency=").append(imputedLatency.entries.joinToString(", ") { "${it.key}=${it.value}" })
        if (metricChecks.isNotEmpty()) append("; metric_checks=").append(metricChecks.entries.joinToString(", ") { "${it.key}:${it.value}" })
        if (latencyChecks.isNotEmpty()) append("; latency_checks=").append(latencyChecks.entries.joinToString(", ") { "${it.key}:${it.value}" })
        append("; criterion=").append(criterionPassed ?: "unknown")
        if (criterionFailures.isNotEmpty()) append("; criterion_failures=").append(criterionFailures.joinToString(" | "))
        if (worsenedComparisons.isNotEmpty()) append("; worsened=").append(worsenedComparisons.joinToString(" | "))
        if (blockers.isNotEmpty()) append("; blockers=").append(blockers.joinToString(", "))
        if (notes.isNotEmpty()) append("; notes=").append(notes.joinToString(" | "))
        append("; publishable=").append(publishable)
        append("; recommended=").append(recommendedDecision)
    }

    fun toJson(): String = buildJsonObject {
        put("audit_schema", AUDIT_SCHEMA_VERSION)
        put("evidence_present", evidencePresent)
        put("can_confirm", canConfirm)
        put("publishable", publishable)
        put("recommended_decision", recommendedDecision)
        put("tradeoff_detected", tradeoffDetected)
        put("criterion_passed", criterionPassed)
        put("criterion_failures", buildJsonArray { criterionFailures.forEach { add(JsonPrimitive(it)) } })
        put("worsened_comparisons", buildJsonArray { worsenedComparisons.forEach { add(JsonPrimitive(it)) } })
        put("units", buildJsonObject { units.forEach { (k, v) -> put(k, v) } })
        put("blockers", buildJsonArray { blockers.forEach { add(JsonPrimitive(it)) } })
        put("data_blockers", buildJsonArray { dataBlockers.forEach { add(JsonPrimitive(it)) } })
        put("notes", buildJsonArray { notes.forEach { add(JsonPrimitive(it)) } })
        put("missing_evidence", buildJsonArray { missingEvidence.forEach { add(JsonPrimitive(it)) } })
        put("metrics", buildJsonObject { metrics.forEach { (k, v) -> put(k, v) } })
        put("verified_metrics", buildJsonObject { verifiedMetrics.forEach { (k, v) -> put(k, v) } })
        put("derived", buildJsonObject { derived.forEach { (k, v) -> put(k, v) } })
        put("missed_events", buildJsonObject { missedEvents.forEach { (k, v) -> put(k, v) } })
        put("imputed_latency", buildJsonObject { imputedLatency.forEach { (k, v) -> put(k, v) } })
        put("metric_checks", buildJsonObject { metricChecks.forEach { (k, v) -> put(k, v) } })
        put("latency_checks", buildJsonObject { latencyChecks.forEach { (k, v) -> put(k, v) } })
        put("tradeoffs", buildJsonArray { tradeoffs.forEach { add(JsonPrimitive(it)) } })
        put("label_independent_of_feature", labelIndependentOfFeature)
    }.toString()

    private fun rounded(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.4f".format(v)

    companion object {
        /** Versioned audit JSON schema; gates publication of legacy/unverified stored audits. */
        const val AUDIT_SCHEMA_VERSION = 2
    }
}

private fun isDataBlocker(blocker: String): Boolean {
    // Failure to meet the declared criterion (falsified/tradeoff) is a valid scientific result.
    // These prefixes mean instead that the evidence itself is missing, malformed or contradicts the declared numbers.
    val allowedNegative = blocker.startsWith("criterion_failed:") ||
        blocker.startsWith("zero_recall:") ||
        blocker.startsWith("imputed_latency:") ||
        blocker == "success_without_meeting_criterion" ||
        blocker.startsWith("outcome_not_success:falsified") ||
        blocker.startsWith("tradeoff") ||
        blocker == "regression_with_success"
    if (allowedNegative) return false
    return true
}

private fun isEvaluabilityBlocker(blocker: String): Boolean =
    blocker.startsWith("criterion_metric_unverifiable:") ||
        blocker.startsWith("criterion_metric_missing:") ||
        blocker.startsWith("criterion_incomplete") ||
        blocker.startsWith("criterion_condition_") ||
        blocker == "criterion_missing" ||
        blocker.startsWith("metric_definition_missing:") ||
        blocker.startsWith("metric_not_computable:") ||
        blocker.startsWith("metric_variant_") ||
        blocker.startsWith("derived_") ||
        blocker.startsWith("metric_provenance_") ||
        blocker.startsWith("metric_unit_") ||
        blocker.startsWith("unit_missing:") ||
        blocker.startsWith("unit_invalid:") ||
        blocker == "units_missing"

object ExperimentEvaluator {
    private val latencyThresholdMetric = Regex("^latency_ms_([0-9]+(?:\\.[0-9]+)?)$", RegexOption.IGNORE_CASE)
    private val fractionName = Regex("(^|_)(recall|precision|accuracy|fpr|false_positive_rate|false_stops_rate|error_rate|rate|fraction|proportion|error)($|_)")
    private val countName = Regex("(^|_)(tp|fn|fp|tn|positives|negatives|false_stops|true_stops|holdout_n|total_n|missed_events|events_n)($|_)")
    private val latencyName = Regex("(^|_)(lat|latency)($|_)")
    private val countUnits = setOf("count", "counts", "event", "events", "case", "cases", "шт", "штук", "число", "количество")
    private val fractionUnits = setOf("fraction", "ratio", "rate", "proportion", "доля", "доли", "0..1", "unitless")
    private val msUnits = setOf("ms", "msec", "millisecond", "milliseconds", "мс", "миллисекунда", "миллисекунды")
    private val secUnits = setOf("s", "sec", "secs", "second", "seconds", "с", "сек", "секунда", "секунды")

    fun audit(result: JsonObject, code: String = "", inputJson: String = ""): ExperimentAudit {
        val scriptResult = extractScriptResult(result)
        val declaredOutcome = str(scriptResult, "outcome")
        val metrics = extractMetrics(scriptResult)
        val metricTokens = extractMetricTokens(scriptResult)
        val effectiveMetrics = metrics.toMutableMap()
        val evidence = (scriptResult["evidence"] as? JsonObject)?.let { normalizeEvidence(it) }
        val blockers = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val missing = mutableListOf<String>()
        val derived = linkedMapOf<String, Double>()
        val missed = linkedMapOf<String, Double>()
        val imputed = linkedMapOf<String, Double>()
        val metricChecks = linkedMapOf<String, String>()
        val latencyChecks = linkedMapOf<String, String>()
        val variantRates = linkedMapOf<String, MutableMap<String, Double>>()
        val invalidVariants = mutableSetOf<String>()
        val unverifiableMetrics = mutableSetOf<String>()
        val tradeoffLines = mutableListOf<String>()
        val criterionFailures = mutableListOf<String>()
        val worsenedComparisons = mutableListOf<String>()
        val parsedUnits = linkedMapOf<String, String>()
        var tradeoffDetected = false
        var labelIndependent: Boolean? = null
        var criterionPassed: Boolean? = null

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
            // ---- units + raw top-level metric sanity (values, ranges, units)
            val unitsObj = evidence["units"] as? JsonObject
            if (unitsObj == null || unitsObj.isEmpty()) {
                blockers += "units_missing"
                missing += "units"
            } else {
                for ((k, v) in unitsObj) {
                    val s = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    if (s.isNotBlank()) parsedUnits[k] = s else {
                        blockers += "unit_invalid:$k"
                        missing += "unit:$k"
                    }
                }
                if (parsedUnits.isEmpty()) {
                    blockers += "units_missing"
                    missing += "units"
                }
            }
            val earlyDefs = evidence["metric_definitions"] as? JsonObject
            val derivedLike = metrics.keys.filter { key ->
                val text = (earlyDefs?.get(key) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                text.isNotBlank() && parseExpression(text) is ExprParseResult.Ok
            }.toSet()
            validateTopLevelMetrics(metrics, parsedUnits, unitsObj != null && parsedUnits.isNotEmpty(), blockers, notes, missing, derivedLike)

            // ---- measurement protocol
            val proto = evidence["measurement_protocol"] as? JsonObject
            var protocolLatencyUnit = ""
            var protocolLatencyBasis = ""
            if (proto == null || proto.isEmpty()) {
                blockers += "measurement_protocol_missing"
                missing += "measurement_protocol"
            } else {
                val required = listOf("feature", "label", "split", "latency_measured_on", "latency_imputed_on", "latency_measured_unit", "latency_metric_basis")
                val absent = required.filter { str(proto, it).isBlank() }
                if (absent.isNotEmpty()) {
                    blockers += "measurement_protocol_incomplete:" + absent.joinToString(",")
                    missing += absent.map { "measurement_protocol.$it" }
                }
                protocolLatencyBasis = normalizeLatencyBasis(str(proto, "latency_metric_basis"))
                if (str(proto, "latency_metric_basis").isNotBlank() && protocolLatencyBasis.isBlank()) {
                    blockers += "protocol_latency_basis_unsupported:" + str(proto, "latency_metric_basis")
                }
                val measuredOn = normUnit(str(proto, "latency_measured_on"))
                if (measuredOn.isNotBlank() && measuredOn !in setOf("tp", "true_positives", "detected", "detected_positives", "tp_events")) {
                    blockers += "protocol_latency_measured_on:$measuredOn"
                    notes += "Протокол говорит, что задержка измеряется на $measuredOn, а не на обнаруженных истинных положительных событиях (tp)."
                }
                val imputedOn = normUnit(str(proto, "latency_imputed_on"))
                if (imputedOn.isNotBlank() && imputedOn !in setOf("fn", "false_negatives", "missed", "missed_positives", "missed_events")) {
                    blockers += "protocol_latency_imputed_on:$imputedOn"
                    notes += "Протокол говорит, что задержка вменяется $imputedOn, а не пропущенным истинным положительным событиям (fn)."
                }
                protocolLatencyUnit = normalizeTimeUnit(str(proto, "latency_measured_unit"))
                if (str(proto, "latency_measured_unit").isNotBlank() && protocolLatencyUnit.isBlank()) {
                    blockers += "protocol_latency_unit_unsupported:" + str(proto, "latency_measured_unit")
                }
                if (protocolLatencyUnit.isNotBlank()) {
                    val latencyMetricNames = metrics.keys.filter { latencyName.containsMatchIn(it.lowercase()) || it.endsWith("_ms", ignoreCase = true) || it.endsWith("_sec", ignoreCase = true) }
                    for (name in latencyMetricNames) {
                        val u = parsedUnits[name] ?: resolveUnit(name, parsedUnits)
                        val tu = normalizeTimeUnit(u ?: "")
                        if (u != null && tu.isNotBlank() && tu != protocolLatencyUnit) {
                            blockers += "protocol_latency_unit_mismatch:$name:$u!=${str(proto, "latency_measured_unit")}"
                        }
                    }
                }
            }

            // ---- per-variant confusion matrix, denominators, ranges and latency accounting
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
                val positives = int(v, "positives", "positive_n", "true_stops", "pos")
                val negatives = int(v, "negatives", "negative_n", "neg")
                val allCounts = tp != null && fn != null && fp != null && tn != null && positives != null && negatives != null
                if (!allCounts) {
                    blockers += "evidence_counts_incomplete"
                    missing += "confusion_matrix:$name"
                    invalidVariants += name
                } else {
                    val negativeNames = listOf("tp" to tp, "fn" to fn, "fp" to fp, "tn" to tn, "positives" to positives, "negatives" to negatives)
                        .filter { it.second != null && it.second!! < 0 }.map { it.first }
                    if (negativeNames.isNotEmpty()) {
                        blockers += "negative_counter:$name:${negativeNames.joinToString("+")}"
                        notes += "Вариант $name: отрицательные счётчики $negativeNames недопустимы."
                    }
                    val tpv = tp!!; val fnv = fn!!; val fpv = fp!!; val tnv = tn!!; val posv = positives!!; val negv = negatives!!
                    if (tpv + fnv != posv) {
                        blockers += "inconsistent_positives:$name"
                        notes += "Вариант $name: tp+fn=${tpv + fnv} не совпадает с positives=$posv."
                    }
                    if (tpv > posv) blockers += "tp_exceeds_positives:$name"
                    if (fnv > posv) blockers += "fn_exceeds_positives:$name"
                    if (fpv + tnv != negv) {
                        blockers += "inconsistent_negatives:$name"
                        notes += "Вариант $name: fp+tn=${fpv + tnv} не совпадает с negatives=$negv."
                    }
                    if (fpv > negv) blockers += "fp_exceeds_negatives:$name"
                    if (tnv > negv) blockers += "tn_exceeds_negatives:$name"
                    val total = int(v, "total", "n", "holdout_n")
                    if (total != null && posv + negv != total) {
                        blockers += "inconsistent_total:$name"
                        notes += "Вариант $name: positives+negatives=${posv + negv} не совпадает с total=$total."
                    }
                    if (posv + negv <= 0) {
                        blockers += "no_observations:$name"
                        notes += "Вариант $name: нет ни одного наблюдения/события."
                    }
                    if (posv >= 0 && posv == 0) {
                        blockers += "no_positive_events:$name"
                        notes += "Вариант $name: positives=0, полноту/recall вычислить нельзя."
                    }
                    if (negv >= 0 && negv == 0) {
                        blockers += "no_negative_events:$name"
                        notes += "Вариант $name: negatives=0, долю ложных срабатываний вычислить нельзя."
                    }
                    val declMissed = int(v, "missed", "missed_count") ?: missedCount(v)
                    if (declMissed != null && declMissed != fnv) {
                        blockers += "inconsistent_missed_events:$name"
                        notes += "Вариант $name: missed=$declMissed не совпадает с fn=$fnv."
                    }
                    if (negativeNames.isNotEmpty() || tpv + fnv != posv || tpv > posv || fnv > posv ||
                        fpv + tnv != negv || fpv > negv || tnv > negv ||
                        (total != null && posv + negv != total) || posv + negv <= 0 ||
                        (posv >= 0 && posv == 0) || (negv >= 0 && negv == 0) ||
                        (declMissed != null && declMissed != fnv)) {
                        invalidVariants += name
                    }
                    if (fnv >= 0) missed[name] = fnv.toDouble()
                    val rates = linkedMapOf<String, Double>()
                    if (tpv >= 0 && fnv >= 0 && fpv >= 0 && tnv >= 0 && posv > 0) {
                        val recall = tpv.toDouble() / posv
                        val precision = if (tpv + fpv > 0) tpv.toDouble() / (tpv + fpv) else 0.0
                        val fpr = if (negv > 0) fpv.toDouble() / negv else 0.0
                        val accuracy = if (posv + negv > 0) (tpv + tnv).toDouble() / (posv + negv) else 0.0
                        val specificity = if (negv > 0) tnv.toDouble() / negv else 0.0
                        val fnr = fnv.toDouble() / posv
                        derived["recall_$name"] = recall
                        derived["precision_$name"] = precision
                        derived["false_positive_rate_$name"] = fpr
                        derived["accuracy_$name"] = accuracy
                        derived["specificity_$name"] = specificity
                        derived["false_negative_rate_$name"] = fnr
                        rates["recall"] = recall
                        rates["precision"] = precision
                        if (negv > 0) rates["fpr"] = fpr
                        rates["accuracy"] = accuracy
                        if (negv > 0) rates["specificity"] = specificity
                        rates["fnr"] = fnr
                        if (tpv == 0) {
                            blockers += "zero_recall:$name"
                            if (declaredOutcome == "success") blockers += "zero_recall_hidden_under_success:$name"
                        }
                        if (fnv > 0 && declaredOutcome == "success") blockers += "missed_events_with_success:$name"
                        validateDeclaredRates(v, name, rates, blockers, notes)
                    } else if (fnv > 0 && declaredOutcome == "success") {
                        blockers += "missed_events_with_success:$name"
                    }
                    variantRates[name] = rates
                }
                // Latency accounting: measured vs imputed missed events, must be present and match counts.
                val latencyObj = v["latency"] as? JsonObject
                val measuredN = int(v, "latency_measured_n", "measured_n", "latency_measured_count", "lm")
                    ?: latencyObj?.let { int(it, "measured_n", "measured_count", "measured") }
                val imputedN = int(v, "latency_imputed_n", "imputed_n", "latency_imputed_count", "li")
                    ?: latencyObj?.let { int(it, "imputed_n", "imputed_count", "imputed") }
                val rule = str(v, "latency_imputation_rule").ifBlank { str(latencyObj ?: JsonObject(emptyMap()), "imputation_rule", "rule") }
                val variantBasis = normalizeLatencyBasis(str(v, "latency_metric_basis", "latency_basis", "latency_scope")).ifBlank { protocolLatencyBasis }
                latencyChecks[name] = "measured_n=${measuredN ?: "missing"};imputed_n=${imputedN ?: "missing"};positives=${positives ?: "missing"};tp=${tp ?: "missing"};fn=${fn ?: "missing"};basis=${variantBasis.ifBlank { "missing" }}"
                if (measuredN == null || imputedN == null) {
                    blockers += "latency_accounting_missing:$name"
                    missing += "latency_measured_and_imputed:$name"
                } else {
                    if (measuredN < 0 || imputedN < 0) {
                        val bad = listOfNotNull("measured".takeIf { measuredN < 0 }, "imputed".takeIf { imputedN < 0 })
                        blockers += "negative_counter:$name:latency_${bad.joinToString("+")}"
                    }
                    imputed[name] = imputedN.toDouble()
                    if (imputedN > 0) {
                        when (variantBasis) {
                            "detected_only" -> {
                                notes += "Вариант $name: средняя задержка измерена только по $measuredN обнаруженным tp; $imputedN пропущенных fn в неё не входят (учтены отдельно)."
                            }
                            "all_positives" -> {
                                blockers += "imputed_latency:$name"
                                notes += "Вариант $name: в средней задержке $imputedN вменённых значений (измерено $measuredN)" +
                                    (if (rule.isNotBlank()) ", правило: $rule" else "") + "; вменённая задержка делит среднее на все positives."
                            }
                            else -> {
                                blockers += "imputed_latency:$name"
                                blockers += "latency_metric_basis_missing:$name"
                                notes += "Вариант $name: $imputedN вменённых значений (измерено $measuredN), но базис средней задержки не подтверждён как detected_only; нельзя считать, что вменённых значений нет в среднем."
                            }
                        }
                    } else if (variantBasis.isBlank() && str(proto ?: JsonObject(emptyMap()), "latency_metric_basis").isBlank()) {
                        blockers += "latency_metric_basis_missing:$name"
                    }
                    if (tp != null && measuredN != tp) {
                        blockers += "latency_measured_n_mismatch:$name:measured=$measuredN!=tp=$tp"
                        notes += "Вариант $name: число измерений задержки $measuredN не совпадает с числом обнаруженных событий tp=$tp (одно измерение на обнаружение)."
                    }
                    if (fn != null && imputedN != fn) {
                        blockers += "latency_imputed_n_mismatch:$name:imputed=$imputedN!=fn=$fn"
                        notes += "Вариант $name: число вменённых задержек $imputedN не совпадает с числом пропусков fn=$fn."
                    }
                    if (positives != null && measuredN + imputedN != positives) {
                        blockers += "latency_denominator_mismatch:$name"
                    }
                    if (positives != null && imputedN > positives) {
                        blockers += "latency_denominator_exceeds_positives:$name"
                    }
                    if (imputedN > 0 && measuredN == 0) blockers += "all_latency_imputed:$name"
                }
            }

            // ---- link every top-level rate / derived quantity / primary measurement to verified provenance
            val variantNames = variants.keys.toList()
            val definitions = evidence["metric_definitions"] as? JsonObject
            val criterionMetricRefs = mutableSetOf<String>()
            ((evidence["criterion"] as? JsonObject)?.get("all_of") as? JsonArray)?.forEach { el ->
                val c = el as? JsonObject ?: return@forEach
                str(c, "metric").takeIf { it.isNotBlank() }?.let { criterionMetricRefs += it }
                str(c, "other_metric").takeIf { it.isNotBlank() }?.let { criterionMetricRefs += it }
            }
            val directValues = mutableMapOf<String, Double>()
            val directBad = mutableSetOf<String>()
            val directProcessed = mutableSetOf<String>()
            val metricDims = mutableMapOf<String, Dim>()
            for ((metricName, declared) in metrics) {
                val kind = measureKind(metricName) ?: continue
                val link = resolveMetricVariant(metricName, variantNames)
                if (link.ambiguous) {
                    blockers += "metric_variant_ambiguous:$metricName"
                    metricChecks[metricName] = "ambiguous_variant"
                    unverifiableMetrics += metricName
                    directProcessed += metricName
                    continue
                }
                if (link.variant == null) continue // derived expression or explicit missing-variant blocker handled below
                directProcessed += metricName
                val computed = variantRates[link.variant]?.get(kind)
                if (computed == null) {
                    blockers += "metric_not_computable:$metricName"
                    metricChecks[metricName] = "variant=${link.variant};not_computable_for_$kind"
                    unverifiableMetrics += metricName
                    continue
                }
                if (!roundedMatch(declared, metricTokens[metricName], computed)) {
                    blockers += "metric_inconsistent_with_counts:$metricName:${link.variant}:$computed"
                    notes += "Метрика $metricName заявлена $declared, но по счётчикам варианта ${link.variant} даёт $computed."
                    metricChecks[metricName] = "variant=${link.variant};inconsistent:declared=$declared,computed=$computed"
                } else {
                    metricChecks[metricName] = "variant=${link.variant};verified=$computed"
                }
                effectiveMetrics[metricName] = computed
                directValues[metricName] = computed
                metricDims[metricName] = Dim.FRACTION
                if (link.variant in invalidVariants) directBad += metricName
            }

            val primaryValues = mutableMapOf<String, Qty>()
            val derivedResolver = DerivedResolver(
                metrics, definitions, parsedUnits, directValues, directBad, primaryValues,
            )
            // Pre-resolve primary measurements (protocol-validated latency/count values, not arithmetic formulas)
            // so derived expressions can reference them regardless of JSON field order.
            for ((metricName, declared) in metrics) {
                if (metricName in directProcessed || measureKind(metricName) != null) continue
                val defText = derivedResolver.exactDefinition(metricName)
                val parsed = defText?.let { derivedResolver.parseExpressionCached(metricName, it) }
                if (parsed !is ExprParseResult.Ok) {
                    val pd = classifyPrimaryMetric(metricName, parsedUnits)
                    if (pd != null && declared.isFinite()) {
                        primaryValues[metricName] = Qty(declared, pd)
                        metricDims[metricName] = pd
                    }
                }
            }
            val derivedApplied = mutableSetOf<String>()
            val allCandidateNames = (metrics.keys + criterionMetricRefs).distinct()
            for (metricName in allCandidateNames) {
                if (metricName in directProcessed || metricName in derivedApplied) continue
                val declared = metrics[metricName]
                val kind = measureKind(metricName)
                val exactDef = derivedResolver.exactDefinition(metricName)
                val parsedDef = exactDef?.let { derivedResolver.parseExpressionCached(metricName, it) }
                val hasParsedExpression = parsedDef is ExprParseResult.Ok
                val primaryDim = if (kind == null) classifyPrimaryMetric(metricName, parsedUnits) else null
                if (hasParsedExpression || (exactDef != null && primaryDim == null && (kind != null || looksLikeExpression(exactDef)))) {
                    // A metric with an explicit arithmetic definition is verified only by evaluating it
                    // with the closed arithmetic contract; free-form text is never executed.
                    derivedApplied += metricName
                    if (parsedDef is ExprParseResult.Fail) {
                        blockers += "derived_expression_invalid:$metricName:${parsedDef.detail}"
                        metricChecks[metricName] = "derived_invalid_expression"
                        unverifiableMetrics += metricName
                        continue
                    }
                    val outcome = derivedResolver.resolve(metricName)
                    when (outcome) {
                        is QuantityOutcome.Fail -> {
                            addDerivedBlocker(blockers, metricName, outcome)
                            metricChecks[metricName] = "derived_unverifiable:${outcome.reason}"
                            unverifiableMetrics += metricName
                            notes += "Производная метрика $metricName не проверена: ${outcome.reason}${if (outcome.detail.isNotBlank()) " (${outcome.detail})" else ""}."
                        }
                        is QuantityOutcome.Ok -> {
                            val qty = outcome.qty
                            val unitRaw = parsedUnits[metricName] ?: resolveUnit(metricName, parsedUnits)
                            val unit = unitRaw?.trim().orEmpty()
                            if (unit.isBlank()) {
                                blockers += "derived_unit_unverifiable:$metricName"
                                metricChecks[metricName] = "derived_unverifiable:unit_missing"
                                unverifiableMetrics += metricName
                            } else if (!dimMatchesUnit(qty.dim, unit)) {
                                blockers += "derived_unit_mismatch:$metricName:declared=$unit,computed=${qty.dim}"
                                metricChecks[metricName] = "derived_unit_mismatch"
                                unverifiableMetrics += metricName
                            } else if (declared != null) {
                                val match = roundedMatch(declared, metricTokens[metricName], qty.value)
                                if (!match) {
                                    blockers += "derived_inconsistent_with_declared:$metricName:declared=$declared,computed=${qty.value}"
                                    notes += "Производная метрика $metricName заявлена $declared, но по формуле от проверенных данных равна ${qty.value}."
                                    metricChecks[metricName] = "derived;inconsistent:declared=$declared,computed=${qty.value}"
                                } else {
                                    metricChecks[metricName] = "derived;verified=${qty.value}"
                                }
                                effectiveMetrics[metricName] = qty.value
                                metricDims[metricName] = qty.dim
                            } else {
                                // Derived quantity referenced by the criterion but not separately declared:
                                // still verified from its formula and verified dependencies.
                                metricChecks[metricName] = "derived;verified=${qty.value}"
                                effectiveMetrics[metricName] = qty.value
                                metricDims[metricName] = qty.dim
                            }
                        }
                    }
                    continue
                }
                if (kind != null) {
                    // Unlinked rate-like metric without a supported arithmetic definition.
                    unverifiableMetrics += metricName
                    if (isAggregateMetricName(metricName)) {
                        blockers += if (exactDef != null) "derived_expression_invalid:$metricName" else "derived_definition_missing:$metricName"
                        metricChecks[metricName] = if (exactDef != null) "derived_invalid_expression" else "derived_definition_missing"
                    } else {
                        blockers += "metric_variant_missing:$metricName"
                        metricChecks[metricName] = "variant_missing"
                    }
                    continue
                }
                if (primaryDim != null && declared != null && declared.isFinite()) {
                    primaryValues[metricName] = Qty(declared, primaryDim)
                    metricDims[metricName] = primaryDim
                    continue
                }
                if (metricName in metrics.keys && metricName in criterionMetricRefs) {
                    blockers += "metric_provenance_unverified:$metricName"
                    metricChecks[metricName] = "unverified_primary"
                    unverifiableMetrics += metricName
                }
            }

            // ---- evidence completeness (do not allow confirm on bare numbers).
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

            // ---- declared success criterion checked against raw metric values and outcome
            val criterion = evidence["criterion"] as? JsonObject
            if (criterion == null || criterion.isEmpty()) {
                blockers += "criterion_missing"
                missing += "criterion"
                if (declaredOutcome == "success") blockers += "success_without_criterion"
            } else {
                val conditions = criterion["all_of"] as? JsonArray
                val successOut = str(criterion, "success_outcome")
                val failureOut = str(criterion, "failure_outcome")
                if (conditions == null || conditions.isEmpty() || successOut.isBlank() || failureOut.isBlank()) {
                    blockers += "criterion_incomplete"
                    missing += "criterion_all_of/outcomes"
                    if (declaredOutcome == "success") blockers += "success_without_criterion"
                } else {
                    val definitions = evidence["metric_definitions"] as? JsonObject
                    val checkedDefs = mutableSetOf<String>()
                    fun definitionOk(name: String): Boolean {
                        if (!checkedDefs.add(name)) return true
                        if (hasMetricDefinition(definitions, name)) return true
                        blockers += "metric_definition_missing:$name"
                        missing += "metric_definition:$name"
                        return false
                    }
                    var evaluable = true
                    var allPass = true
                    for (el in conditions) {
                        val c = el as? JsonObject
                        if (c == null) { blockers += "criterion_incomplete"; evaluable = false; continue }
                        val leftName = str(c, "metric")
                        val op = str(c, "op")
                        val rightName = str(c, "other_metric")
                        val rightValue = num(c, "value")
                        val factorRaw = num(c, "factor")
                        val offsetRaw = num(c, "offset")
                        val factor = factorRaw ?: 1.0
                        val offset = offsetRaw ?: 0.0
                        if (leftName.isBlank() || op !in setOf("<", "<=", ">", ">=", "==", "!=") ||
                            (rightName.isBlank() && rightValue == null)) {
                            blockers += "criterion_incomplete"
                            evaluable = false
                            continue
                        }
                        if (rightName.isNotBlank() && rightValue != null) {
                            blockers += "criterion_condition_ambiguous:$leftName"
                            evaluable = false
                            continue
                        }
                        if (rightName.isBlank() && (factorRaw != null || offsetRaw != null)) {
                            blockers += "criterion_condition_ambiguous:$leftName"
                            evaluable = false
                            continue
                        }
                        if (!factor.isFinite() || !offset.isFinite()) {
                            blockers += "criterion_condition_non_finite:$leftName"
                            evaluable = false
                            continue
                        }
                        val leftDefOk = definitionOk(leftName)
                        val rightDefOk = if (rightName.isNotBlank()) definitionOk(rightName) else true
                        if (!leftDefOk || !rightDefOk) {
                            evaluable = false
                            continue
                        }
                        if (leftName in unverifiableMetrics) {
                            blockers += "criterion_metric_unverifiable:$leftName"
                            evaluable = false
                            continue
                        }
                        if (rightName.isNotBlank() && rightName in unverifiableMetrics) {
                            blockers += "criterion_metric_unverifiable:$rightName"
                            evaluable = false
                            continue
                        }
                        val left = effectiveMetrics[leftName]
                        val baseRight = if (rightName.isNotBlank()) effectiveMetrics[rightName] else rightValue
                        if (left == null || !left.isFinite()) {
                            blockers += "criterion_metric_missing:$leftName"
                            evaluable = false
                            continue
                        }
                        if (baseRight == null || !baseRight.isFinite()) {
                            blockers += "criterion_metric_missing:${rightName.ifBlank { "value" }}"
                            evaluable = false
                            continue
                        }
                        val leftDim = metricDims[leftName]
                        val rightDim = if (rightName.isNotBlank()) metricDims[rightName] else null
                        if (leftDim != null && rightDim != null && !dimsCompatible(leftDim, rightDim)) {
                            blockers += "criterion_unit_mismatch:$leftName:$op:$rightName:$leftDim!=${rightDim}"
                            evaluable = false
                            continue
                        }
                        val right = baseRight * factor + offset
                        val pass = when (op) {
                            "<" -> left < right
                            "<=" -> left <= right
                            ">" -> left > right
                            ">=" -> left >= right
                            "==" -> kotlin.math.abs(left - right) < 1e-12
                            "!=" -> kotlin.math.abs(left - right) >= 1e-12
                            else -> false
                        }
                        if (!pass) {
                            allPass = false
                            val rightLabel = if (rightName.isNotBlank()) rightName else fmtNumber(right)
                            val desc = "$leftName $op $rightLabel ($left vs $right)"
                            criterionFailures += desc
                            blockers += "criterion_failed:$leftName $op $rightLabel"
                        }
                    }
                    if (evaluable) {
                        criterionPassed = allPass
                        val expectedOutcome = if (allPass) successOut else failureOut
                        if (declaredOutcome.isBlank()) {
                            blockers += "outcome_missing"
                        } else if (declaredOutcome != expectedOutcome) {
                            blockers += "outcome_contradicts_criterion"
                            notes += "Объявленный outcome=$declaredOutcome не соответствует критерию: ожидается $expectedOutcome."
                        }
                        if (declaredOutcome == "success" && !allPass) {
                            blockers += "success_without_meeting_criterion"
                            notes += "Критерий успеха не выполнен: ${criterionFailures.joinToString("; ")}."
                        }
                    } else if (declaredOutcome == "success") {
                        blockers += "success_without_verifiable_criterion"
                    }
                }
            }

            // ---- tradeoffs and comparisons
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
                    if (baseline == null || candidate == null || !baseline.isFinite() || !candidate.isFinite() || better !in setOf("higher", "lower")) {
                        blockers += "comparison_incomplete:${metric.ifBlank { "?" }}"
                        continue
                    }
                    val delta = candidate - baseline
                    val good = if (better == "higher") delta > 0 else delta < 0
                    if (kotlin.math.abs(delta) > 1e-12) {
                        if (good) improved = true else {
                            worsened = true
                            worsenedComparisons += "$metric: $baseline → $candidate (хуже)"
                        }
                        if (!good) tradeoffLines += "$metric ухудшилась: $baseline → $candidate"
                        else tradeoffLines += "$metric улучшилась: $baseline → $candidate"
                    }
                }
                if (improved && worsened) {
                    tradeoffDetected = true
                    blockers += "tradeoff_improvement_with_regression"
                    notes += "Одна метрика улучшилась, другая ухудшилась: это компромисс, а не чистое подтверждение."
                }
                if (worsened && declaredOutcome == "success") {
                    blockers += "regression_with_success"
                    notes += "При объявленном success одна из метрик ухудшилась: ${worsenedComparisons.joinToString("; ")}."
                }
            }

            // ---- label/method independence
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
                blockers += "evidence_incomplete:" + missing.distinct().joinToString(",")
            }
        }

        if (tradeoffDetected && blockers.none { it == "tradeoff_improvement_with_regression" || it == "tradeoff_declared" }) {
            blockers += "tradeoff_declared"
        }
        if (declaredOutcome.isNotBlank() && declaredOutcome != "success") {
            blockers += "outcome_not_success:$declaredOutcome"
        }
        val uniqBlockers = blockers.distinct()
        val uniqNotes = notes.distinct()
        val uniqMissing = missing.distinct()
        return ExperimentAudit(
            evidencePresent = evidence != null, blockers = uniqBlockers, notes = uniqNotes,
            missingEvidence = uniqMissing, metrics = metrics, derived = derived,
            missedEvents = missed, imputedLatency = imputed, tradeoffDetected = tradeoffDetected,
            tradeoffs = tradeoffLines.distinct(), labelIndependentOfFeature = labelIndependent,
            criterionPassed = criterionPassed, criterionFailures = criterionFailures.distinct(),
            worsenedComparisons = worsenedComparisons.distinct(), units = parsedUnits,
            metricChecks = metricChecks, latencyChecks = latencyChecks,
            verifiedMetrics = effectiveMetrics,
        )
    }

    private fun validateTopLevelMetrics(
        metrics: Map<String, Double>, units: Map<String, String>, hasUnits: Boolean,
        blockers: MutableList<String>, notes: MutableList<String>, missing: MutableList<String>,
        derivedLike: Set<String> = emptySet(),
    ) {
        for ((key, value) in metrics) {
            if (!value.isFinite()) {
                blockers += "non_finite_metric:$key"
                continue
            }
            if (!hasUnits) continue
            val rawUnit = units[key] ?: resolveUnit(key, units)
            if (rawUnit.isNullOrBlank()) {
                blockers += "unit_missing:$key"
                missing += "unit:$key"
                continue
            }
            val unit = normUnit(rawUnit)
            val expectedKind = expectedKind(key, rawUnit)
            if (expectedKind != null && !unitFitsKind(unit, expectedKind)) {
                blockers += "unit_kind_mismatch:$key:$rawUnit"
                notes += "Метрика $key имеет единицу «$rawUnit», несовместимую с ожидаемым типом $expectedKind."
                continue
            }
            if (key in derivedLike) continue // derived ratios may legitimately lie outside 0..1
            val effectiveKind = expectedKind ?: unitKind(unit)
            when (effectiveKind) {
                "fraction" -> if (value < 0.0 || value > 1.0) blockers += "metric_out_of_range:$key"
                "count" -> {
                    if (value < 0.0) blockers += "negative_metric:$key"
                    if (value != value.toLong().toDouble()) blockers += "metric_not_integer:$key"
                }
                "time_ms", "time_sec", "time" -> if (value < 0.0) blockers += "negative_metric:$key"
            }
        }
    }

    private fun validateDeclaredRates(
        v: JsonObject, name: String, rates: Map<String, Double>,
        blockers: MutableList<String>, notes: MutableList<String>,
    ) {
        val fields = listOf(
            "recall" to rates["recall"], "precision" to rates["precision"],
            "fpr" to rates["fpr"], "false_positive_rate" to rates["fpr"],
            "accuracy" to rates["accuracy"], "specificity" to rates["specificity"],
            "false_negative_rate" to rates["fnr"], "fnr" to rates["fnr"],
        )
        for ((key, computed) in fields) {
            if (computed == null) continue
            val raw = num(v, key) ?: continue
            val token = rawNumber(v, key)
            if (!raw.isFinite() || raw < 0.0 || raw > 1.0) {
                blockers += "rate_out_of_range:$name:$key"
            } else if (!roundedMatch(raw, token, computed)) {
                blockers += "rate_inconsistent_with_counts:$name:$key"
                notes += "Вариант $name: $key=$raw не совпадает с расчётом по счётчикам $computed."
            }
        }
        for (key in listOf("error_rate", "false_stops_rate")) {
            val raw = num(v, key) ?: continue
            if (!raw.isFinite() || raw < 0.0 || raw > 1.0) blockers += "rate_out_of_range:$name:$key"
        }
    }

    private fun expectedKind(metric: String, rawUnit: String): String? {
        val lower = metric.lowercase()
        if (latencyName.containsMatchIn(lower) || lower.endsWith("_ms") || lower.endsWith("_sec")) {
            if (rawUnit.isBlank()) return "time"
            return when (normalizeTimeUnit(rawUnit).ifBlank { unitKind(normUnit(rawUnit)) }) {
                "ms" -> "time_ms"; "sec" -> "time_sec"; "time" -> "time"; else -> "time"
            }
        }
        if (countName.containsMatchIn(lower)) return "count"
        if (measureKind(metric) != null || fractionName.containsMatchIn(lower)) return "fraction"
        return null
    }

    private fun resolveUnit(metric: String, units: Map<String, String>): String? {
        units[metric]?.let { return it }
        return units.entries
            .sortedByDescending { it.key.length }
            .firstOrNull { (k, _) ->
                val key = k.lowercase()
                val m = metric.lowercase()
                m.startsWith("${key}_") || m.startsWith("$key.") || key.startsWith("${m}_")
            }?.value
    }

    private fun unitFitsKind(unit: String, kind: String): Boolean = when (kind) {
        "fraction" -> unit in fractionUnits
        "count" -> unit in countUnits
        "time_ms" -> unit in msUnits
        "time_sec" -> unit in secUnits
        "time" -> unit in msUnits || unit in secUnits
        else -> true
    }

    private fun unitKind(unit: String): String? = when {
        unit in fractionUnits -> "fraction"
        unit in countUnits -> "count"
        unit in msUnits || unit in secUnits -> "time"
        else -> null
    }

    private fun normalizeTimeUnit(raw: String): String {
        val u = normUnit(raw)
        return when {
            u in msUnits -> "ms"
            u in secUnits -> "sec"
            else -> ""
        }
    }

    private fun normalizeLatencyBasis(raw: String): String {
        val u = normUnit(raw).replace('-', '_').replace(' ', '_')
        return when {
            u in setOf("detected_only", "tp_only", "measured_only", "tp", "detected", "measured_tp_only") -> "detected_only"
            u in setOf("all_positives", "all_positives_with_imputed", "all", "includes_imputed", "with_imputed") -> "all_positives"
            else -> ""
        }
    }

    private fun fmtNumber(v: Double): String =
        if (v.isFinite() && v == v.toLong().toDouble()) v.toLong().toString() else v.toString()

    private fun normUnit(raw: String): String = raw.trim().lowercase().replace('ё', 'е').replace(Regex("\\s+"), " ")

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

    private fun normalizeEvidence(raw: JsonObject): JsonObject {
        val mapping = listOf(
            "hypothesis_check" to listOf("hypothesis_check", "hc"),
            "metric_definitions" to listOf("metric_definitions", "md"),
            "units" to listOf("units", "un"),
            "measurement_protocol" to listOf("measurement_protocol", "mp"),
            "variants" to listOf("variants", "v"),
            "criterion" to listOf("criterion", "cr"),
            "comparisons" to listOf("comparisons", "cp"),
            "label_independence" to listOf("label_independence", "li"),
            "counterexamples" to listOf("counterexamples", "ce"),
            "applicability" to listOf("applicability", "ap"),
            "tradeoffs" to listOf("tradeoffs", "tr"),
        )
        val out = linkedMapOf<String, JsonElement>()
        val used = mutableSetOf<String>()
        for ((canon, aliases) in mapping) {
            val found = aliases.firstNotNullOfOrNull { raw[it] }
            if (found != null) { out[canon] = found; used += aliases }
        }
        for ((k, v) in raw) if (k !in used) out[k] = v
        (out["measurement_protocol"] as? JsonObject)?.let { out["measurement_protocol"] = normalizeProtocol(it) }
        (out["criterion"] as? JsonObject)?.let { out["criterion"] = normalizeCriterion(it) }
        return JsonObject(out)
    }

    private fun normalizeProtocol(raw: JsonObject): JsonObject {
        val mapping = listOf(
            "feature" to listOf("feature", "f"),
            "label" to listOf("label", "l"),
            "split" to listOf("split", "s"),
            "latency_measured_on" to listOf("latency_measured_on", "mo"),
            "latency_imputed_on" to listOf("latency_imputed_on", "io"),
            "latency_measured_unit" to listOf("latency_measured_unit", "mu"),
            "latency_metric_basis" to listOf("latency_metric_basis", "b"),
        )
        val out = linkedMapOf<String, JsonElement>()
        val used = mutableSetOf<String>()
        for ((canon, aliases) in mapping) {
            val found = aliases.firstNotNullOfOrNull { raw[it] }
            if (found != null) { out[canon] = found; used += aliases }
        }
        for ((k, v) in raw) if (k !in used) out[k] = v
        return JsonObject(out)
    }

    private fun normalizeCriterion(raw: JsonObject): JsonObject {
        val out = linkedMapOf<String, JsonElement>()
        val conditionEl = raw["all_of"] ?: raw["all"]
        if (conditionEl is JsonArray) {
            out["all_of"] = JsonArray(conditionEl.map { el ->
                val c = el as? JsonObject ?: return@map el
                val co = linkedMapOf<String, JsonElement>()
                (c["metric"] ?: c["m"])?.let { co["metric"] = it }
                (c["op"] ?: c["o"])?.let { co["op"] = it }
                (c["other_metric"] ?: c["om"])?.let { co["other_metric"] = it }
                (c["value"] ?: c["v"])?.let { co["value"] = it }
                (c["factor"] ?: c["fc"])?.let { co["factor"] = it }
                (c["offset"] ?: c["of"])?.let { co["offset"] = it }
                (c["right"] as? JsonObject)?.let { right ->
                    if (co["other_metric"] == null) (right["other_metric"] ?: right["metric"])?.let { co["other_metric"] = it }
                    if (co["factor"] == null) (right["factor"] ?: right["fc"])?.let { co["factor"] = it }
                    if (co["offset"] == null) (right["offset"] ?: right["of"])?.let { co["offset"] = it }
                    if (co["value"] == null) right["value"]?.let { co["value"] = it }
                }
                JsonObject(co)
            })
        }
        (raw["success_outcome"] ?: raw["so"])?.let { out["success_outcome"] = it }
        (raw["failure_outcome"] ?: raw["fo"])?.let { out["failure_outcome"] = it }
        for ((k, v) in raw) if (k !in setOf("all_of", "all", "success_outcome", "so", "failure_outcome", "fo")) out[k] = v
        return JsonObject(out)
    }

    private fun extractMetricTokens(scriptResult: JsonObject): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val candidates = listOfNotNull(scriptResult["metrics"] as? JsonObject, scriptResult)
        for (obj in candidates) {
            for ((k, v) in obj) {
                val p = v as? JsonPrimitive ?: continue
                if (p.isString) continue
                if (p.doubleOrNull == null) continue
                if (k !in out) out[k] = p.content
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    private fun rawNumber(o: JsonObject, name: String): String? {
        val p = o[name] as? JsonPrimitive ?: return null
        if (p.isString) return null
        if (p.doubleOrNull == null) return null
        return p.content
    }

    private fun tokenize(raw: String): List<String> {
        val spaced = raw.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").lowercase()
        return spaced.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }
    }

    private fun containsContiguous(hay: List<String>, needle: List<String>): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        for (i in 0..hay.size - needle.size) {
            var ok = true
            for (j in needle.indices) {
                if (hay[i + j] != needle[j]) { ok = false; break }
            }
            if (ok) return true
        }
        return false
    }

    private fun measureKind(metric: String): String? {
        val toks = tokenize(metric)
        if (toks.isEmpty()) return null
        fun hasSeq(vararg seq: String): Boolean = containsContiguous(toks, seq.toList())
        val set = toks.toSet()
        return when {
            hasSeq("false", "positive", "rate") || hasSeq("false", "positive", "fraction") ||
                hasSeq("false", "positive", "ratio") || "fpr" in set -> "fpr"
            hasSeq("false", "negative", "rate") || hasSeq("false", "negative", "fraction") ||
                "fnr" in set || hasSeq("miss", "rate") -> "fnr"
            hasSeq("true", "positive", "rate") || hasSeq("true", "positive", "fraction") ||
                "tpr" in set || "recall" in set || "rec" in set || "sensitivity" in set -> "recall"
            hasSeq("true", "negative", "rate") || "tnr" in set || "specificity" in set -> "specificity"
            "precision" in set || "ppv" in set -> "precision"
            "accuracy" in set || "acc" in set -> "accuracy"
            else -> null
        }
    }

    private data class VariantLink(val variant: String?, val ambiguous: Boolean = false)

    private fun resolveMetricVariant(metric: String, variantNames: List<String>): VariantLink {
        if (variantNames.isEmpty()) return VariantLink(null)
        val mTokens = tokenize(metric)
        val matches = variantNames.mapNotNull { name ->
            val vTokens = tokenize(name)
            if (vTokens.isNotEmpty() && containsContiguous(mTokens, vTokens)) name to vTokens.size else null
        }
        if (matches.isEmpty()) {
            return if (variantNames.size == 1) VariantLink(variantNames.single()) else VariantLink(null)
        }
        val maxLen = matches.maxOf { it.second }
        val best = matches.filter { it.second == maxLen }.map { it.first }.distinct()
        return if (best.size == 1) VariantLink(best.single()) else VariantLink(null, ambiguous = true)
    }

    private fun isAggregateMetricName(metric: String): Boolean {
        val aggregate = setOf(
            "min", "max", "red", "reduction", "inc", "increase", "delta", "diff", "difference",
            "ratio", "mean", "avg", "sum", "total", "best", "worst", "gap", "change", "gain", "drop",
        )
        return tokenize(metric).any { it in aggregate }
    }

    private fun looksLikeExpression(text: String): Boolean =
        Regex("[+*/()]|[0-9]|\\s-\\s|^-").containsMatchIn(text)

    private fun roundedMatch(declared: Double, token: String?, computed: Double): Boolean {
        if (!declared.isFinite() || !computed.isFinite()) return false
        val diff = kotlin.math.abs(declared - computed)
        if (diff <= 1e-12) return true
        // Exact boundaries (0 and 1) must not be faked by rounding.
        if (declared == 0.0 || declared == 1.0) return false
        val raw = token?.trim()?.lowercase() ?: return diff <= 1e-9
        val mantissa = raw.substringBefore('e').substringBefore('E')
        val decimals = mantissa.substringAfter('.', "").length
        if (decimals <= 0) return diff <= 1e-12
        val tolerance = 0.5 * Math.pow(10.0, -decimals.toDouble()) + 1e-12
        return diff <= tolerance
    }

    private fun hasMetricDefinition(defs: JsonObject?, metric: String): Boolean {
        if (defs == null) return false
        val direct = (defs[metric] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!direct.isNullOrBlank()) return true
        val mTokens = tokenize(metric)
        val mKind = measureKind(metric)
        for ((k, v) in defs) {
            val text = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (text.isBlank()) continue
            val kTokens = tokenize(k)
            if (kTokens.isNotEmpty() && containsContiguous(mTokens, kTokens)) return true
            val kKind = measureKind(k)
            if (mKind != null && kKind == mKind) return true
        }
        return false
    }

    private enum class Dim { FRACTION, COUNT, MS, SEC, SCALAR, UNKNOWN }

    private data class Qty(val value: Double, val dim: Dim)

    private sealed class QuantityOutcome {
        data class Ok(val qty: Qty) : QuantityOutcome()
        data class Fail(val reason: String, val detail: String = "") : QuantityOutcome()
    }

    private sealed class DimExpr {
        data class Num(val value: Double) : DimExpr()
        data class Var(val name: String) : DimExpr()
        data class Unary(val op: Char, val operand: DimExpr) : DimExpr()
        data class Binary(val op: Char, val left: DimExpr, val right: DimExpr) : DimExpr()
        data class Call(val name: String, val args: List<DimExpr>) : DimExpr()
    }

    private sealed class ExprParseResult {
        data class Ok(val expr: DimExpr) : ExprParseResult()
        data class Fail(val detail: String) : ExprParseResult()
    }

    private fun parseExpression(raw: String): ExprParseResult {
        if (raw.length > 2000) return ExprParseResult.Fail("expression_too_long")
        return try {
            ExprParseResult.Ok(ExpressionParser(raw).parse())
        } catch (e: IllegalArgumentException) {
            ExprParseResult.Fail(e.message ?: "syntax_error")
        }
    }

    private class ExpressionParser(private val src: String) {
        private var pos = 0
        private var depth = 0

        fun parse(): DimExpr {
            skip()
            if (pos >= src.length) throw IllegalArgumentException("empty_expression")
            val expr = parseAdd()
            skip()
            if (pos != src.length) throw IllegalArgumentException("unexpected:'${src.substring(pos).take(12)}'")
            return expr
        }

        private fun skip() { while (pos < src.length && src[pos].isWhitespace()) pos++ }

        private fun parseAdd(): DimExpr {
            var left = parseMul()
            while (true) {
                skip()
                val op = src.getOrNull(pos) ?: break
                if (op != '+' && op != '-') break
                pos++
                left = DimExpr.Binary(op, left, parseMul())
            }
            return left
        }

        private fun parseMul(): DimExpr {
            var left = parseUnary()
            while (true) {
                skip()
                val op = src.getOrNull(pos) ?: break
                if (op != '*' && op != '/') break
                pos++
                left = DimExpr.Binary(op, left, parseUnary())
            }
            return left
        }

        private fun parseUnary(): DimExpr {
            skip()
            val op = src.getOrNull(pos)
            if (op == '+' || op == '-') {
                pos++
                depth++
                if (depth > 64) throw IllegalArgumentException("too_deep")
                val operand = parseUnary()
                depth--
                return DimExpr.Unary(op, operand)
            }
            return parsePrimary()
        }

        private fun parsePrimary(): DimExpr {
            skip()
            val c = src.getOrNull(pos) ?: throw IllegalArgumentException("unexpected_end")
            if (c == '(') {
                pos++
                depth++
                if (depth > 64) throw IllegalArgumentException("too_deep")
                val inner = parseAdd()
                depth--
                skip()
                if (src.getOrNull(pos) != ')') throw IllegalArgumentException("missing_rparen")
                pos++
                return inner
            }
            if (c.isDigit() || (c == '.' && src.getOrNull(pos + 1)?.isDigit() == true)) {
                val start = pos
                while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
                val text = src.substring(start, pos)
                if (text.count { it == '.' } > 1) throw IllegalArgumentException("bad_number:$text")
                val value = text.toDoubleOrNull() ?: throw IllegalArgumentException("bad_number:$text")
                if (!value.isFinite()) throw IllegalArgumentException("non_finite_number")
                return DimExpr.Num(value)
            }
            if (c.isLetter() || c == '_') {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_' || src[pos] == '.')) pos++
                val id = src.substring(start, pos)
                skip()
                if (src.getOrNull(pos) == '(') {
                    pos++
                    val args = mutableListOf<DimExpr>()
                    skip()
                    if (src.getOrNull(pos) == ')') {
                        pos++
                        return DimExpr.Call(id, args)
                    }
                    while (true) {
                        args += parseAdd()
                        skip()
                        val next = src.getOrNull(pos) ?: throw IllegalArgumentException("missing_rparen_call")
                        if (next == ',') { pos++; continue }
                        if (next == ')') { pos++; break }
                        throw IllegalArgumentException("unexpected_call_char:$next")
                    }
                    return DimExpr.Call(id, args)
                }
                return DimExpr.Var(id)
            }
            throw IllegalArgumentException("unexpected:'${c}'")
        }
    }

    private class DerivedResolver(
        private val metrics: Map<String, Double>,
        private val definitions: JsonObject?,
        private val parsedUnits: Map<String, String>,
        private val directValues: Map<String, Double>,
        private val directBad: Set<String>,
        private val primaryValues: MutableMap<String, Qty>,
    ) {
        private val parsedCache = mutableMapOf<String, ExprParseResult>()
        private val resolvedCache = mutableMapOf<String, QuantityOutcome>()
        private val visiting = mutableSetOf<String>()

        fun exactDefinition(name: String): String? =
            (definitions?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }

        fun parseExpressionCached(name: String, text: String): ExprParseResult =
            parsedCache.getOrPut(name) { parseExpression(text) }

        fun resolve(name: String): QuantityOutcome {
            if (name in directBad) return QuantityOutcome.Fail("dependency_unverifiable", name)
            directValues[name]?.let { return QuantityOutcome.Ok(Qty(it, Dim.FRACTION)) }
            primaryValues[name]?.let { return QuantityOutcome.Ok(it) }
            resolvedCache[name]?.let { return it }
            if (name in visiting) return QuantityOutcome.Fail("cycle", name)
            val def = exactDefinition(name)
            if (def == null) {
                return QuantityOutcome.Fail(if (metrics.containsKey(name)) "dependency_unverifiable" else "missing_dependency", name)
            }
            val parsed = parseExpressionCached(name, def)
            if (parsed is ExprParseResult.Fail) return QuantityOutcome.Fail("invalid_expression", parsed.detail)
            if (!expressionHasVar((parsed as ExprParseResult.Ok).expr)) {
                return QuantityOutcome.Fail("constant_expression", name)
            }
            visiting += name
            val out = evalExpr((parsed as ExprParseResult.Ok).expr)
            visiting -= name
            if (out is QuantityOutcome.Ok) resolvedCache[name] = out
            return out
        }

        private fun expressionHasVar(expr: DimExpr): Boolean = when (expr) {
            is DimExpr.Num -> false
            is DimExpr.Var -> true
            is DimExpr.Unary -> expressionHasVar(expr.operand)
            is DimExpr.Binary -> expressionHasVar(expr.left) || expressionHasVar(expr.right)
            is DimExpr.Call -> expr.args.any { expressionHasVar(it) }
        }

        private fun evalExpr(expr: DimExpr): QuantityOutcome {
            return when (expr) {
                is DimExpr.Num -> QuantityOutcome.Ok(Qty(expr.value, Dim.SCALAR))
                is DimExpr.Var -> {
                    val r = resolve(expr.name)
                    when {
                        r is QuantityOutcome.Ok -> r
                        r is QuantityOutcome.Fail && r.reason == "cycle" -> r
                        r is QuantityOutcome.Fail -> QuantityOutcome.Fail("dependency_unverifiable", "${expr.name}:${r.reason}")
                        else -> r
                    }
                }
                is DimExpr.Unary -> {
                    val r = evalExpr(expr.operand)
                    if (r is QuantityOutcome.Fail) r
                    else {
                        val q = (r as QuantityOutcome.Ok).qty
                        val v = if (expr.op == '-') -q.value else q.value
                        if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "unary") else QuantityOutcome.Ok(Qty(v, q.dim))
                    }
                }
                is DimExpr.Binary -> {
                    val l = evalExpr(expr.left)
                    if (l is QuantityOutcome.Fail) return l
                    val r = evalExpr(expr.right)
                    if (r is QuantityOutcome.Fail) return r
                    val a = (l as QuantityOutcome.Ok).qty
                    val b = (r as QuantityOutcome.Ok).qty
                    when (expr.op) {
                        '+', '-' -> {
                            val dim = addDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}${expr.op}${b.dim}")
                            val v = if (expr.op == '+') a.value + b.value else a.value - b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim))
                        }
                        '*' -> {
                            val dim = mulDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}*${b.dim}")
                            val v = a.value * b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim))
                        }
                        '/' -> {
                            if (b.value == 0.0 || !b.value.isFinite()) return QuantityOutcome.Fail("division_by_zero", "denominator=0")
                            val dim = divDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}/${b.dim}")
                            val v = a.value / b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim))
                        }
                        else -> QuantityOutcome.Fail("unknown_operation", expr.op.toString())
                    }
                }
                is DimExpr.Call -> evalCall(expr)
            }
        }

        private fun evalCall(call: DimExpr.Call): QuantityOutcome {
            val fn = call.name.lowercase()
            if (fn !in setOf("abs", "min", "max", "mean", "avg", "sum")) {
                return QuantityOutcome.Fail("unknown_operation", call.name)
            }
            if (call.args.isEmpty()) return QuantityOutcome.Fail("invalid_operation", "${call.name}()")
            val values = mutableListOf<Qty>()
            for (arg in call.args) {
                val r = evalExpr(arg)
                if (r is QuantityOutcome.Fail) return r
                values += (r as QuantityOutcome.Ok).qty
            }
            if (fn == "abs" && values.size != 1) return QuantityOutcome.Fail("invalid_operation", "abs_arity")
            var dim = values.first().dim
            for (i in 1 until values.size) {
                dim = mergeDims(dim, values[i].dim) ?: return QuantityOutcome.Fail("unit_mismatch", "${call.name}:$dim!=${values[i].dim}")
            }
            val v = when (fn) {
                "abs" -> kotlin.math.abs(values.first().value)
                "min" -> values.minOf { it.value }
                "max" -> values.maxOf { it.value }
                "sum" -> values.sumOf { it.value }
                else -> values.sumOf { it.value } / values.size
            }
            return if (!v.isFinite()) QuantityOutcome.Fail("non_finite", call.name) else QuantityOutcome.Ok(Qty(v, dim))
        }
    }

    private fun addDims(a: Dim, b: Dim): Dim? = when {
        a == Dim.UNKNOWN || b == Dim.UNKNOWN -> null
        a == Dim.SCALAR && b == Dim.SCALAR -> Dim.SCALAR
        a == Dim.SCALAR && b == Dim.FRACTION -> Dim.FRACTION
        b == Dim.SCALAR && a == Dim.FRACTION -> Dim.FRACTION
        a == b -> a
        else -> null
    }

    private fun mulDims(a: Dim, b: Dim): Dim? = when {
        a == Dim.UNKNOWN || b == Dim.UNKNOWN -> null
        a == Dim.SCALAR && b == Dim.SCALAR -> Dim.SCALAR
        a == Dim.SCALAR -> b
        b == Dim.SCALAR -> a
        a == Dim.FRACTION -> b
        b == Dim.FRACTION -> a
        else -> null
    }

    private fun divDims(a: Dim, b: Dim): Dim? = when {
        a == Dim.UNKNOWN || b == Dim.UNKNOWN -> null
        a == Dim.SCALAR && b == Dim.SCALAR -> Dim.SCALAR
        b == Dim.SCALAR -> a
        a == Dim.FRACTION && b == Dim.FRACTION -> Dim.FRACTION
        a == b -> Dim.FRACTION
        b == Dim.FRACTION -> a
        a == Dim.COUNT && b == Dim.FRACTION -> Dim.COUNT
        else -> null
    }

    private fun mergeDims(a: Dim, b: Dim): Dim? = when {
        a == Dim.UNKNOWN || b == Dim.UNKNOWN -> null
        a == b -> a
        a == Dim.SCALAR && b == Dim.FRACTION -> Dim.FRACTION
        b == Dim.SCALAR && a == Dim.FRACTION -> Dim.FRACTION
        else -> null
    }

    private fun dimsCompatible(a: Dim, b: Dim): Boolean =
        a == b || ((a == Dim.SCALAR || a == Dim.FRACTION) && (b == Dim.SCALAR || b == Dim.FRACTION))

    private fun dimMatchesUnit(dim: Dim, rawUnit: String): Boolean {
        val u = normUnit(rawUnit)
        return when (dim) {
            Dim.FRACTION, Dim.SCALAR -> u in fractionUnits
            Dim.COUNT -> u in countUnits
            Dim.MS -> u in msUnits
            Dim.SEC -> u in secUnits
            Dim.UNKNOWN -> false
        }
    }

    private fun classifyPrimaryMetric(metric: String, units: Map<String, String>): Dim? {
        val rawUnit = units[metric] ?: resolveUnit(metric, units) ?: return null
        val u = normUnit(rawUnit)
        val lower = metric.lowercase()
        if (latencyName.containsMatchIn(lower) || lower.endsWith("_ms") || lower.endsWith("_sec")) {
            return when (normalizeTimeUnit(rawUnit)) {
                "ms" -> Dim.MS
                "sec" -> Dim.SEC
                else -> null
            }
        }
        if (countName.containsMatchIn(lower) && u in countUnits) return Dim.COUNT
        return null
    }

    private fun addDerivedBlocker(blockers: MutableList<String>, name: String, fail: QuantityOutcome.Fail) {
        blockers += when (fail.reason) {
            "missing_dependency" -> "derived_dependency_missing:$name:${fail.detail}"
            "cycle" -> "derived_cycle:$name"
            "unknown_operation" -> "derived_unknown_operation:$name:${fail.detail}"
            "division_by_zero" -> "derived_division_by_zero:$name"
            "unit_mismatch" -> "derived_unit_mismatch:$name:${fail.detail}"
            "non_finite" -> "derived_non_finite:$name"
            "invalid_expression" -> "derived_expression_invalid:$name:${fail.detail}"
            "dependency_unverifiable" -> "derived_dependency_unverifiable:$name:${fail.detail}"
            "invalid_operation" -> "derived_invalid_operation:$name:${fail.detail}"
            "constant_expression" -> "derived_constant_expression:$name"
            else -> "derived_${fail.reason}:$name"
        }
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
