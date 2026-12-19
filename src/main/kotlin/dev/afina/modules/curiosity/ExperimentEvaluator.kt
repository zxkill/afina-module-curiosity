package dev.afina.modules.curiosity

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
    val conflictDetected: Boolean = false,
    val countVerifiedFailures: List<String> = emptyList(),
) {
    val canConfirm: Boolean get() = blockers.isEmpty()
    /** Blockers that make a finding unreliable, as opposed to a valid negative/tradeoff outcome. */
    val dataBlockers: List<String> get() = blockers.filter { isDataBlocker(it) }
    /** Whether this result may be shared as a finding without propagating broken/ambiguous metadata. */
    val publishable: Boolean get() = evidencePresent && dataBlockers.isEmpty() && !conflictDetected
    val recommendedDecision: String
        get() = when {
            conflictDetected -> "needs_more_data"
            criterionPassed == null && (blockers.any { isEvaluabilityBlocker(it) } || dataBlockers.isNotEmpty()) -> "needs_more_data"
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
        if (conflictDetected) append("; conflict=true")
        if (countVerifiedFailures.isNotEmpty()) append("; count_verified_failures=").append(countVerifiedFailures.joinToString(" | "))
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
        put("conflict_detected", conflictDetected)
        put("count_verified_failures", buildJsonArray { countVerifiedFailures.forEach { add(JsonPrimitive(it)) } })
    }.toString()

    private fun rounded(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.4f".format(v)

    companion object {
        /** Versioned audit JSON schema; gates publication of legacy/unverified stored audits. */
        const val AUDIT_SCHEMA_VERSION = 3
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
        val rawEvidence = scriptResult["evidence"] as? JsonObject
        val evidence = rawEvidence?.let { normalizeEvidence(it) }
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
        val unitConflictMetrics = mutableSetOf<String>()
        val variantCounts = linkedMapOf<String, MutableMap<String, Int>>()
        val counterConflictKeys = mutableSetOf<String>()
        val countVerifiedMetrics = mutableSetOf<String>()
        val countVerifiedFailures = mutableListOf<String>()
        val tradeoffLines = mutableListOf<String>()
        val criterionFailures = mutableListOf<String>()
        val worsenedComparisons = mutableListOf<String>()
        val parsedUnits = linkedMapOf<String, String>()
        var tradeoffDetected = false
        var labelIndependent: Boolean? = null
        var criterionPassed: Boolean? = null
        var conflictDetected = false
        var verdictDataConflict = false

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
            val rawEv = rawEvidence ?: JsonObject(emptyMap())
            val evAliasConflicts = allAliasConflicts(rawEv)
            if (evAliasConflicts.isNotEmpty()) {
                evAliasConflicts.forEach { blockers += "evidence_alias_conflict:$it" }
                notes += "Дублированные поля evidence расходятся: ${evAliasConflicts.joinToString("; ")}."
                conflictDetected = true
                verdictDataConflict = true
            }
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
            for (key in metrics.keys) {
                val uc = unitConflicts(key, parsedUnits)
                if (uc.isNotEmpty()) {
                    blockers += "unit_conflict:$key:${uc.joinToString("!=")}"
                    notes += "Единицы метрики $key противоречивы: ${uc.joinToString(", ")}."
                    conflictDetected = true
                    verdictDataConflict = true
                    unitConflictMetrics += key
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
                // Read every supported counter alias and detect contradictions within the variant itself.
                val nestedCounts = (v["counts"] as? JsonObject)
                    ?: (v["confusion"] as? JsonObject)
                    ?: (v["confusion_matrix"] as? JsonObject)
                fun readCore(kind: String, names: List<String>): AliasCounterRead =
                    combineCounterReads(listOf(readAliasInts(v, names), readAliasInts(nestedCounts, names)))
                val aliasSpecs = listOf(
                    "tp" to listOf("tp", "true_positives", "true_positive"),
                    "fn" to listOf("fn", "false_negatives", "false_negative"),
                    "fp" to listOf("fp", "false_positives", "false_positive"),
                    "tn" to listOf("tn", "true_negatives", "true_negative"),
                    "pos" to listOf("positives", "positive_n", "true_stops", "pos", "positive", "positive_count"),
                    "neg" to listOf("negatives", "negative_n", "neg", "negative", "negative_count"),
                    "total" to listOf("total", "n", "holdout_n", "total_n", "events_n", "observations_n"),
                )
                var coreAliasBad = false
                for ((kind, names) in aliasSpecs) {
                    val cv = aliasCounterValue(name, kind, readCore(kind, names), blockers, notes)
                    if (cv.bad) {
                        coreAliasBad = true
                        counterConflictKeys += "$name:$kind"
                        conflictDetected = true
                        verdictDataConflict = true
                    } else if (cv.value != null) {
                        variantCounts.getOrPut(name) { mutableMapOf() }[kind] = cv.value!!
                    }
                }
                val missedEventsRaw = v["missed_events"]
                val missedRead = combineCounterReads(listOf(
                    if (missedEventsRaw is JsonObject) readAliasInts(missedEventsRaw, listOf("count", "total", "missing", "fn"))
                    else readAliasInts(v, listOf("missed_events")),
                    readAliasInts(v, listOf("missed", "missed_count")),
                ))
                val missedCv = aliasCounterValue(name, "missed", missedRead, blockers, notes)
                if (missedCv.bad) {
                    coreAliasBad = true
                    counterConflictKeys += "$name:missed"
                    conflictDetected = true
                    verdictDataConflict = true
                } else if (missedCv.value != null) {
                    variantCounts.getOrPut(name) { mutableMapOf() }["missed"] = missedCv.value!!
                }
                val latencyObjForAliases = v["latency"] as? JsonObject
                val lmAliasRead = combineCounterReads(listOf(
                    readAliasInts(v, listOf("latency_measured_n", "measured_n", "latency_measured_count", "lm")),
                    readAliasInts(latencyObjForAliases, listOf("measured_n", "measured_count", "measured", "lm")),
                ))
                val liAliasRead = combineCounterReads(listOf(
                    readAliasInts(v, listOf("latency_imputed_n", "imputed_n", "latency_imputed_count", "li")),
                    readAliasInts(latencyObjForAliases, listOf("imputed_n", "imputed_count", "imputed", "li")),
                ))
                val lmAlias = aliasCounterValue(name, "lm", lmAliasRead, blockers, notes)
                val liAlias = aliasCounterValue(name, "li", liAliasRead, blockers, notes)
                if (lmAlias.bad) {
                    counterConflictKeys += "$name:lm"
                    conflictDetected = true
                    verdictDataConflict = true
                }
                if (liAlias.bad) {
                    counterConflictKeys += "$name:li"
                    conflictDetected = true
                    verdictDataConflict = true
                }
                if (coreAliasBad) invalidVariants += name
                val tp = int(v, "tp", "true_positives", "true_positive")
                val fn = int(v, "fn", "false_negatives", "false_negative", "missed_events", "missed", "missed_count")
                val fp = int(v, "fp", "false_positives", "false_positive")
                val tn = int(v, "tn", "true_negatives", "true_negative")
                val positives = int(v, "positives", "positive_n", "true_stops", "pos", "positive", "positive_count")
                val negatives = int(v, "negatives", "negative_n", "neg", "negative", "negative_count")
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
                    val total = variantCounts[name]?.get("total")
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
                    val declMissed = missedCv.value
                    if (declMissed != null && declMissed != fnv) {
                        blockers += "inconsistent_missed_events:$name"
                        notes += "Вариант $name: missed=$declMissed не совпадает с fn=$fnv."
                    }
                    val contradictory = negativeNames.isNotEmpty() || tpv + fnv != posv || tpv > posv || fnv > posv ||
                        fpv + tnv != negv || fpv > negv || tnv > negv ||
                        (total != null && posv + negv != total) || (declMissed != null && declMissed != fnv)
                    if (contradictory) {
                        conflictDetected = true
                        verdictDataConflict = true
                    }
                    if (contradictory || posv + negv <= 0 || (posv >= 0 && posv == 0) || (negv >= 0 && negv == 0)) {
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
                        val rateBad = validateDeclaredRates(v, name, rates, blockers, notes)
                        if (rateBad) {
                            conflictDetected = true
                            verdictDataConflict = true
                            invalidVariants += name
                        }
                    } else if (fnv > 0 && declaredOutcome == "success") {
                        blockers += "missed_events_with_success:$name"
                    }
                    variantRates[name] = rates
                }
                // Latency accounting: measured vs imputed missed events, must be present and match counts.
                val latencyObj = v["latency"] as? JsonObject
                val measuredN = lmAlias.value
                val imputedN = liAlias.value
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
                        conflictDetected = true
                        verdictDataConflict = true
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
                        conflictDetected = true
                        verdictDataConflict = true
                    }
                    if (fn != null && imputedN != fn) {
                        blockers += "latency_imputed_n_mismatch:$name:imputed=$imputedN!=fn=$fn"
                        notes += "Вариант $name: число вменённых задержек $imputedN не совпадает с числом пропусков fn=$fn."
                        conflictDetected = true
                        verdictDataConflict = true
                    }
                    if (positives != null && measuredN + imputedN != positives) {
                        blockers += "latency_denominator_mismatch:$name"
                        conflictDetected = true
                        verdictDataConflict = true
                    }
                    if (positives != null && imputedN > positives) {
                        blockers += "latency_denominator_exceeds_positives:$name"
                    }
                    if (imputedN > 0 && measuredN == 0) blockers += "all_latency_imputed:$name"
                }
            }

            // ---- link every top-level rate / counter / primary measurement / derived quantity to verified provenance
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
                    directBad += metricName
                    conflictDetected = true
                    verdictDataConflict = true
                    continue
                }
                if (link.variant == null) continue // derived expression or explicit missing-variant blocker handled below
                directProcessed += metricName
                val computed = variantRates[link.variant]?.get(kind)
                if (computed == null) {
                    blockers += "metric_not_computable:$metricName"
                    metricChecks[metricName] = "variant=${link.variant};not_computable_for_$kind"
                    unverifiableMetrics += metricName
                    directBad += metricName
                    continue
                }
                val variantBad = link.variant in invalidVariants
                if (variantBad) {
                    blockers += "metric_variant_invalid:$metricName:${link.variant}"
                    unverifiableMetrics += metricName
                    directBad += metricName
                }
                if (metricName in unitConflictMetrics) {
                    unverifiableMetrics += metricName
                    directBad += metricName
                }
                val match = roundedMatch(declared, metricTokens[metricName], computed)
                if (!match) {
                    blockers += "metric_inconsistent_with_counts:$metricName:${link.variant}:$computed"
                    notes += "Метрика $metricName заявлена $declared, но по счётчикам варианта ${link.variant} даёт $computed."
                    metricChecks[metricName] = "variant=${link.variant};inconsistent:declared=$declared,computed=$computed"
                    directBad += metricName
                    conflictDetected = true
                    verdictDataConflict = true
                } else if (!variantBad && metricName !in unitConflictMetrics) {
                    metricChecks[metricName] = "variant=${link.variant};verified=$computed"
                    countVerifiedMetrics += metricName
                }
                val vForDef = variants[link.variant]
                if (vForDef != null) {
                    for ((defKey, defText) in matchingMetricDefinitions(definitions, metricName, kind)) {
                        val ev = evalMetricDefinition(defText, vForDef)
                        if (ev.value != null && !approxSame(ev.value, computed)) {
                            blockers += "metric_definition_inconsistent_with_counts:$metricName:$defKey:${fmtNumber(ev.value)}"
                            notes += "Определение $defKey=$defText противоречит расчёту $metricName=$computed по счётчикам варианта ${link.variant}."
                            metricChecks[metricName] = "variant=${link.variant};definition_conflict"
                            directBad += metricName
                            conflictDetected = true
                            verdictDataConflict = true
                        }
                    }
                }
                effectiveMetrics[metricName] = computed
                directValues[metricName] = computed
                metricDims[metricName] = Dim.FRACTION
            }

            val primaryValues = mutableMapOf<String, Qty>()
            val counterProcessed = mutableSetOf<String>()
            // Top-level raw counters must agree with the variant counters they duplicate.
            for ((metricName, declared) in metrics) {
                if (metricName in directProcessed) continue
                val kind = counterKind(metricName) ?: continue
                val exactDef = (definitions?.get(metricName) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val parsedDef = if (exactDef.isNotBlank()) parseExpression(exactDef) else null
                if (parsedDef is ExprParseResult.Ok) continue // arithmetic formula handled as derived metric
                counterProcessed += metricName
                val link = resolveCounterLink(metricName, variantNames)
                if (link.ambiguous || link.variant == null) {
                    blockers += "counter_variant_ambiguous:$metricName"
                    metricChecks[metricName] = "counter_ambiguous"
                    unverifiableMetrics += metricName
                    directBad += metricName
                    conflictDetected = true
                    verdictDataConflict = true
                    continue
                }
                val vName = link.variant
                val key = "$vName:$kind"
                val unitRaw = parsedUnits[metricName] ?: resolveUnit(metricName, parsedUnits)
                val unitOk = unitRaw != null && normUnit(unitRaw) in countUnits && metricName !in unitConflictMetrics
                if (!unitOk) {
                    blockers += "counter_unit_mismatch:$metricName:${unitRaw ?: "missing"}"
                    conflictDetected = true
                    verdictDataConflict = true
                    unverifiableMetrics += metricName
                    directBad += metricName
                }
                if (vName in invalidVariants || key in counterConflictKeys) {
                    blockers += "counter_variant_unverifiable:$metricName:$vName:$kind"
                    metricChecks[metricName] = "variant=$vName;counter=$kind;unverifiable"
                    unverifiableMetrics += metricName
                    directBad += metricName
                    conflictDetected = true
                    verdictDataConflict = true
                    continue
                }
                val actual = variantCounts[vName]?.get(kind)
                if (actual == null) {
                    blockers += "counter_missing_in_variant:$metricName:$vName:$kind"
                    metricChecks[metricName] = "variant=$vName;counter=$kind;missing"
                    unverifiableMetrics += metricName
                    directBad += metricName
                    continue
                }
                val actualD = actual.toDouble()
                val match = kotlin.math.abs(declared - actualD) <= 1e-12
                if (!match) {
                    blockers += "counter_inconsistent_with_variant:$metricName:$vName:declared=$declared,verified=$actual"
                    notes += "Счётчик $metricName заявлен $declared, но в evidence.variants.$vName.$kind указано $actual."
                    metricChecks[metricName] = "variant=$vName;counter=$kind;inconsistent:declared=$declared,verified=$actual"
                    directBad += metricName
                    conflictDetected = true
                    verdictDataConflict = true
                } else if (unitOk) {
                    metricChecks[metricName] = "variant=$vName;counter=$kind;verified=$actual"
                    countVerifiedMetrics += metricName
                }
                effectiveMetrics[metricName] = actualD
                primaryValues[metricName] = Qty(actualD, Dim.COUNT, true)
                metricDims[metricName] = Dim.COUNT
            }

            // Pre-resolve primary measurements (protocol-validated latency values, not arithmetic formulas)
            // so derived expressions can reference them regardless of JSON field order.
            val primaryGroups = linkedMapOf<String, MutableList<Pair<String, Double>>>()
            for ((metricName, declared) in metrics) {
                if (metricName in directProcessed || metricName in counterProcessed || measureKind(metricName) != null) continue
                val defText = (definitions?.get(metricName) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val parsed = if (defText.isNotBlank()) parseExpression(defText) else null
                if (parsed !is ExprParseResult.Ok) {
                    val pd = classifyPrimaryMetric(metricName, parsedUnits)
                    if (pd != null && declared.isFinite()) {
                        if (metricName in unitConflictMetrics) {
                            unverifiableMetrics += metricName
                            directBad += metricName
                            conflictDetected = true
                            verdictDataConflict = true
                            continue
                        }
                        val link = resolveMetricVariant(metricName, variantNames)
                        if (link.ambiguous || (link.variant == null && variantNames.size > 1)) {
                            blockers += "metric_variant_ambiguous:$metricName"
                            metricChecks[metricName] = "ambiguous_variant"
                            unverifiableMetrics += metricName
                            directBad += metricName
                            conflictDetected = true
                            verdictDataConflict = true
                            continue
                        }
                        val vName = link.variant ?: variantNames.firstOrNull()
                        if (vName == null) {
                            blockers += "metric_variant_missing:$metricName"
                            metricChecks[metricName] = "variant_missing"
                            unverifiableMetrics += metricName
                            directBad += metricName
                            continue
                        }
                        if (vName in invalidVariants) {
                            blockers += "metric_variant_invalid:$metricName:$vName"
                            unverifiableMetrics += metricName
                            directBad += metricName
                            continue
                        }
                        primaryValues[metricName] = Qty(declared, pd, false)
                        metricDims[metricName] = pd
                        val vDef = variants[vName]
                        if (vDef != null) {
                            for ((defKey, defText) in matchingMetricDefinitions(definitions, metricName, null)) {
                                val ev = evalMetricDefinition(defText, vDef)
                                if (ev.value != null && !approxSame(ev.value, declared)) {
                                    blockers += "metric_definition_inconsistent_with_value:$metricName:$defKey:${fmtNumber(ev.value)}"
                                    notes += "Определение $defKey=$defText противоречит значению $metricName=$declared."
                                    metricChecks[metricName] = "definition_conflict"
                                    unverifiableMetrics += metricName
                                    directBad += metricName
                                    conflictDetected = true
                                    verdictDataConflict = true
                                }
                            }
                        }
                        val g = "$vName:${if (pd == Dim.SEC) "sec" else "ms"}"
                        primaryGroups.getOrPut(g) { mutableListOf() } += metricName to declared
                    }
                }
            }
            for ((group, items) in primaryGroups) {
                if (items.size < 2) {
                    val (n, v) = items.single()
                    metricChecks[n] = "primary;variant=${group.substringBefore(":")};time;verified=$v"
                    continue
                }
                val first = items.first()
                val consistent = items.drop(1).all { (n, v) ->
                    val t1 = metricTokens[first.first]
                    val t2 = metricTokens[n]
                    roundedMatch(first.second, t1, v) || roundedMatch(v, t2, first.second)
                }
                if (!consistent) {
                    blockers += "metric_duplicate_conflict:$group:${items.joinToString("/") { it.first }}"
                    notes += "Дублирующие метрики времени ${items.joinToString(", ") { it.first }} расходятся в значениях."
                    conflictDetected = true
                    verdictDataConflict = true
                    for ((n, _) in items) {
                        unverifiableMetrics += n
                        directBad += n
                        metricChecks[n] = "duplicate_conflict"
                    }
                } else {
                    for ((n, v) in items) metricChecks[n] = "primary;variant=${group.substringBefore(":")};time;verified=$v"
                }
            }

            val counterResolver: (String) -> QuantityOutcome? = { name ->
                val kind = counterKind(name)
                if (kind == null) null else {
                    val link = resolveCounterLink(name, variantNames)
                    if (link.ambiguous || link.variant == null) {
                        QuantityOutcome.Fail("counter_ambiguous", name)
                    } else {
                        val vName = link.variant
                        val key = "$vName:$kind"
                        if (vName in invalidVariants || key in counterConflictKeys) {
                            QuantityOutcome.Fail("dependency_unverifiable", "$name:$vName:$kind")
                        } else {
                            val cv = variantCounts[vName]?.get(kind)
                            if (cv == null) QuantityOutcome.Fail("dependency_unverifiable", "$name:$vName:${kind}_missing")
                            else QuantityOutcome.Ok(Qty(cv.toDouble(), Dim.COUNT, true))
                        }
                    }
                }
            }
            val derivedResolver = DerivedResolver(
                metrics, definitions, parsedUnits, directValues, directBad, primaryValues, counterResolver,
            )
            val derivedApplied = mutableSetOf<String>()
            val allCandidateNames = (metrics.keys + criterionMetricRefs).distinct()
            for (metricName in allCandidateNames) {
                if (metricName in directProcessed || metricName in counterProcessed || metricName in derivedApplied) continue
                val declared = metrics[metricName]
                val kind = measureKind(metricName)
                val exactDef = derivedResolver.exactDefinition(metricName)
                val parsedDef = exactDef?.let { derivedResolver.parseExpressionCached(metricName, it) }
                val hasParsedExpression = parsedDef is ExprParseResult.Ok
                val primaryDim = if (kind == null) classifyPrimaryMetric(metricName, parsedUnits) else null
                val counterKindValue = counterKind(metricName)
                if (counterKindValue != null && !hasParsedExpression) {
                    derivedApplied += metricName
                    val outcome = counterResolver(metricName)
                    when (outcome) {
                        is QuantityOutcome.Ok -> {
                            val unitRaw = parsedUnits[metricName] ?: resolveUnit(metricName, parsedUnits)
                            val unitOk = unitRaw != null && normUnit(unitRaw) in countUnits && metricName !in unitConflictMetrics
                            if (!unitOk) {
                                blockers += "counter_unit_mismatch:$metricName:${unitRaw ?: "missing"}"
                                metricChecks[metricName] = "counter_unit_mismatch"
                                unverifiableMetrics += metricName
                                directBad += metricName
                                conflictDetected = true
                                verdictDataConflict = true
                            } else {
                                val actual = outcome.qty.value
                                if (declared != null && kotlin.math.abs(declared - actual) > 1e-12) {
                                    blockers += "counter_inconsistent_with_variant:$metricName:declared=$declared,verified=$actual"
                                    notes += "Счётчик $metricName заявлен $declared, но в evidence.variants указано $actual."
                                    metricChecks[metricName] = "counter;inconsistent:declared=$declared,verified=$actual"
                                    directBad += metricName
                                    conflictDetected = true
                                    verdictDataConflict = true
                                } else {
                                    metricChecks[metricName] = "counter;verified=$actual"
                                    countVerifiedMetrics += metricName
                                }
                                effectiveMetrics[metricName] = actual
                                primaryValues[metricName] = outcome.qty
                                metricDims[metricName] = Dim.COUNT
                            }
                        }
                        is QuantityOutcome.Fail -> {
                            blockers += "counter_unverifiable:$metricName:${outcome.reason}"
                            metricChecks[metricName] = "counter_unverifiable:${outcome.reason}"
                            unverifiableMetrics += metricName
                            directBad += metricName
                        }
                        null -> {}
                    }
                    continue
                }
                if (hasParsedExpression || (exactDef != null && primaryDim == null && (kind != null || looksLikeExpression(exactDef)))) {
                    // A metric with an explicit arithmetic definition is verified only by evaluating it
                    // with the closed arithmetic contract; free-form text is never executed.
                    derivedApplied += metricName
                    if (parsedDef is ExprParseResult.Fail) {
                        blockers += "derived_expression_invalid:$metricName:${parsedDef.detail}"
                        metricChecks[metricName] = "derived_invalid_expression"
                        unverifiableMetrics += metricName
                        directBad += metricName
                        continue
                    }
                    val outcome = derivedResolver.resolve(metricName)
                    when (outcome) {
                        is QuantityOutcome.Fail -> {
                            addDerivedBlocker(blockers, metricName, outcome)
                            metricChecks[metricName] = "derived_unverifiable:${outcome.reason}"
                            unverifiableMetrics += metricName
                            directBad += metricName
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
                                directBad += metricName
                            } else if (!dimMatchesUnit(qty.dim, unit)) {
                                blockers += "derived_unit_mismatch:$metricName:declared=$unit,computed=${qty.dim}"
                                metricChecks[metricName] = "derived_unit_mismatch"
                                unverifiableMetrics += metricName
                                directBad += metricName
                                conflictDetected = true
                                verdictDataConflict = true
                            } else if (declared != null) {
                                val match = roundedMatch(declared, metricTokens[metricName], qty.value)
                                if (!match) {
                                    blockers += "derived_inconsistent_with_declared:$metricName:declared=$declared,computed=${qty.value}"
                                    notes += "Производная метрика $metricName заявлена $declared, но по формуле от проверенных данных равна ${qty.value}."
                                    metricChecks[metricName] = "derived;inconsistent:declared=$declared,computed=${qty.value}"
                                    directBad += metricName
                                    conflictDetected = true
                                    verdictDataConflict = true
                                } else {
                                    metricChecks[metricName] = "derived;verified=${qty.value}"
                                    if (qty.verified) countVerifiedMetrics += metricName
                                }
                                effectiveMetrics[metricName] = qty.value
                                metricDims[metricName] = qty.dim
                                if (metricName in unitConflictMetrics) {
                                    unverifiableMetrics += metricName
                                    directBad += metricName
                                }
                            } else {
                                // Derived quantity referenced by the criterion but not separately declared:
                                // still verified from its formula and verified dependencies.
                                metricChecks[metricName] = "derived;verified=${qty.value}"
                                effectiveMetrics[metricName] = qty.value
                                metricDims[metricName] = qty.dim
                                if (qty.verified) countVerifiedMetrics += metricName
                                if (metricName in unitConflictMetrics) {
                                    unverifiableMetrics += metricName
                                    directBad += metricName
                                }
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
                    primaryValues[metricName] = Qty(declared, primaryDim, false)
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
                        val conditionLabel = leftName.ifBlank { "condition" }
                        if (c.containsKey("__invalid_right")) {
                            blockers += "criterion_condition_invalid:$conditionLabel:right:not_object"
                            evaluable = false
                            continue
                        }
                        val rightName = str(c, "other_metric")
                        val otherPresence = c.containsKey("other_metric")
                        val valueField = numericField(c, "value")
                        val factorField = numericField(c, "factor")
                        val offsetField = numericField(c, "offset")
                        var numericFieldInvalid = false
                        for ((fieldName, fieldState) in listOf("value" to valueField, "factor" to factorField, "offset" to offsetField)) {
                            if (fieldState is NumericField.Invalid) {
                                if (fieldState.reason == "non_finite")
                                    blockers += "criterion_condition_non_finite:$conditionLabel:$fieldName"
                                else
                                    blockers += "criterion_condition_invalid:$conditionLabel:$fieldName:${fieldState.reason}"
                                numericFieldInvalid = true
                            }
                        }
                        if (numericFieldInvalid) {
                            evaluable = false
                            continue
                        }
                        val hasValue = valueField is NumericField.Value
                        val factor = when (factorField) { is NumericField.Value -> factorField.value; else -> 1.0 }
                        val offset = when (offsetField) { is NumericField.Value -> offsetField.value; else -> 0.0 }
                        if (leftName.isBlank() || op !in setOf("<", "<=", ">", ">=", "==", "!=") ||
                            (rightName.isBlank() && !hasValue)) {
                            blockers += "criterion_incomplete"
                            evaluable = false
                            continue
                        }
                        if (otherPresence && rightName.isBlank()) {
                            blockers += "criterion_condition_invalid:$conditionLabel:other_metric:invalid"
                            evaluable = false
                            continue
                        }
                        if (rightName.isNotBlank() && hasValue) {
                            blockers += "criterion_condition_ambiguous:$conditionLabel"
                            evaluable = false
                            continue
                        }
                        if (rightName.isBlank() && (factorField !is NumericField.Absent || offsetField !is NumericField.Absent)) {
                            blockers += "criterion_condition_ambiguous:$conditionLabel"
                            evaluable = false
                            continue
                        }
                        if (!factor.isFinite() || !offset.isFinite()) {
                            blockers += "criterion_condition_non_finite:$conditionLabel"
                            evaluable = false
                            continue
                        }
                        val leftDefOk = definitionOk(leftName)
                        val rightDefOk = if (rightName.isNotBlank()) definitionOk(rightName) else true
                        if (!leftDefOk || !rightDefOk) {
                            evaluable = false
                            continue
                        }
                        if (leftName in unverifiableMetrics || leftName in unitConflictMetrics) {
                            blockers += "criterion_metric_unverifiable:$leftName"
                            evaluable = false
                            continue
                        }
                        if (rightName.isNotBlank() && (rightName in unverifiableMetrics || rightName in unitConflictMetrics)) {
                            blockers += "criterion_metric_unverifiable:$rightName"
                            evaluable = false
                            continue
                        }
                        val left = effectiveMetrics[leftName]
                        val rightValue = (valueField as? NumericField.Value)?.value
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
                            val leftVerified = leftName in countVerifiedMetrics
                            val rightVerified = if (rightName.isNotBlank()) rightName in countVerifiedMetrics else true
                            if (leftVerified && rightVerified) countVerifiedFailures += "$leftName $op $rightLabel ($left vs $right)"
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
        // Contradictory or incomplete evidence cannot support either confirmation or refutation.
        if (uniqBlockers.any { isDataBlocker(it) } || conflictDetected) criterionPassed = null
        return ExperimentAudit(
            evidencePresent = evidence != null, blockers = uniqBlockers, notes = uniqNotes,
            missingEvidence = uniqMissing, metrics = metrics, derived = derived,
            missedEvents = missed, imputedLatency = imputed, tradeoffDetected = tradeoffDetected,
            tradeoffs = tradeoffLines.distinct(), labelIndependentOfFeature = labelIndependent,
            criterionPassed = criterionPassed, criterionFailures = criterionFailures.distinct(),
            worsenedComparisons = worsenedComparisons.distinct(), units = parsedUnits,
            metricChecks = metricChecks, latencyChecks = latencyChecks,
            verifiedMetrics = effectiveMetrics,
            conflictDetected = conflictDetected,
            countVerifiedFailures = countVerifiedFailures.distinct(),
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
    ): Boolean {
        var bad = false
        val fields = listOf(
            "recall" to rates["recall"], "tpr" to rates["recall"], "true_positive_rate" to rates["recall"],
            "precision" to rates["precision"], "ppv" to rates["precision"],
            "fpr" to rates["fpr"], "false_positive_rate" to rates["fpr"],
            "false_positive_fraction" to rates["fpr"],
            "accuracy" to rates["accuracy"], "specificity" to rates["specificity"],
            "tnr" to rates["specificity"], "true_negative_rate" to rates["specificity"],
            "false_negative_rate" to rates["fnr"], "fnr" to rates["fnr"], "miss_rate" to rates["fnr"],
            "false_negative_fraction" to rates["fnr"],
        )
        for ((key, computed) in fields) {
            if (computed == null || !v.containsKey(key)) continue
            val state = numericField(v, key)
            if (state !is NumericField.Value) {
                val reason = (state as? NumericField.Invalid)?.reason ?: "invalid"
                blockers += if (reason == "non_finite") "rate_out_of_range:$name:$key" else "rate_invalid:$name:$key:$reason"
                bad = true
                continue
            }
            val raw = state.value
            val token = v[key]?.let { (it as? JsonPrimitive)?.content }?.trim()
            if (!raw.isFinite() || raw < 0.0 || raw > 1.0) {
                blockers += "rate_out_of_range:$name:$key"
                bad = true
            } else if (!roundedMatch(raw, token, computed)) {
                blockers += "rate_inconsistent_with_counts:$name:$key"
                notes += "Вариант $name: $key=$raw не совпадает с расчётом по счётчикам $computed."
                bad = true
            }
        }
        for (key in listOf("error_rate", "false_stops_rate")) {
            if (!v.containsKey(key)) continue
            val state = numericField(v, key)
            if (state !is NumericField.Value) {
                val reason = (state as? NumericField.Invalid)?.reason ?: "invalid"
                blockers += if (reason == "non_finite") "rate_out_of_range:$name:$key" else "rate_invalid:$name:$key:$reason"
                bad = true
                continue
            }
            val raw = state.value
            if (!raw.isFinite() || raw < 0.0 || raw > 1.0) {
                blockers += "rate_out_of_range:$name:$key"
                bad = true
            }
        }
        return bad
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
                if (c.containsKey("right")) {
                    val right = c["right"] as? JsonObject
                    if (right == null) {
                        // Explicit null/non-object right must not disappear during normalization.
                        co["__invalid_right"] = JsonPrimitive(true)
                    } else {
                        val rightFields = listOf("other_metric", "om", "metric", "m", "factor", "fc", "offset", "of", "value", "v")
                        if (rightFields.none { right.containsKey(it) }) {
                            co["__invalid_right"] = JsonPrimitive(true)
                        } else {
                            if (co["other_metric"] == null) {
                                (right["other_metric"] ?: right["om"] ?: right["metric"] ?: right["m"])?.let { co["other_metric"] = it }
                            }
                            if (co["factor"] == null) (right["factor"] ?: right["fc"])?.let { co["factor"] = it }
                            if (co["offset"] == null) (right["offset"] ?: right["of"])?.let { co["offset"] = it }
                            if (co["value"] == null) (right["value"] ?: right["v"])?.let { co["value"] = it }
                        }
                    }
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
                hasSeq("false", "positive", "ratio") || hasSeq("fp", "rate") || hasSeq("fp", "fraction") ||
                hasSeq("fp", "ratio") || "fpr" in set -> "fpr"
            hasSeq("false", "negative", "rate") || hasSeq("false", "negative", "fraction") ||
                hasSeq("fn", "rate") || hasSeq("fn", "fraction") || "fnr" in set || hasSeq("miss", "rate") -> "fnr"
            hasSeq("true", "positive", "rate") || hasSeq("true", "positive", "fraction") ||
                hasSeq("tp", "rate") || "tpr" in set || "recall" in set || "rec" in set || "sensitivity" in set -> "recall"
            hasSeq("true", "negative", "rate") || hasSeq("tn", "rate") || "tnr" in set || "specificity" in set -> "specificity"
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

    private data class Qty(val value: Double, val dim: Dim, val verified: Boolean = false)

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
        private val counterResolver: (String) -> QuantityOutcome?,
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
            directValues[name]?.let { return QuantityOutcome.Ok(Qty(it, Dim.FRACTION, true)) }
            primaryValues[name]?.let { return QuantityOutcome.Ok(it) }
            resolvedCache[name]?.let { return it }
            if (name in visiting) return QuantityOutcome.Fail("cycle", name)
            val def = exactDefinition(name)
            if (def != null) {
                val parsed = parseExpressionCached(name, def)
                if (parsed is ExprParseResult.Fail) {
                    val c = counterResolver(name)
                    return c ?: QuantityOutcome.Fail("invalid_expression", parsed.detail)
                }
                val expr = (parsed as ExprParseResult.Ok).expr
                if (!expressionHasVar(expr)) {
                    val c = counterResolver(name)
                    return c ?: QuantityOutcome.Fail("constant_expression", name)
                }
                visiting += name
                val out = evalExpr(expr)
                visiting -= name
                if (out is QuantityOutcome.Ok) resolvedCache[name] = out
                return out
            }
            val c = counterResolver(name)
            if (c != null) return c
            return QuantityOutcome.Fail(if (metrics.containsKey(name)) "dependency_unverifiable" else "missing_dependency", name)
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
                is DimExpr.Num -> QuantityOutcome.Ok(Qty(expr.value, Dim.SCALAR, true))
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
                        if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "unary") else QuantityOutcome.Ok(Qty(v, q.dim, q.verified))
                    }
                }
                is DimExpr.Binary -> {
                    val l = evalExpr(expr.left)
                    if (l is QuantityOutcome.Fail) return l
                    val r = evalExpr(expr.right)
                    if (r is QuantityOutcome.Fail) return r
                    val a = (l as QuantityOutcome.Ok).qty
                    val b = (r as QuantityOutcome.Ok).qty
                    val ver = a.verified && b.verified
                    when (expr.op) {
                        '+', '-' -> {
                            val dim = addDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}${expr.op}${b.dim}")
                            val v = if (expr.op == '+') a.value + b.value else a.value - b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim, ver))
                        }
                        '*' -> {
                            val dim = mulDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}*${b.dim}")
                            val v = a.value * b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim, ver))
                        }
                        '/' -> {
                            if (b.value == 0.0 || !b.value.isFinite()) return QuantityOutcome.Fail("division_by_zero", "denominator=0")
                            val dim = divDims(a.dim, b.dim)
                                ?: return QuantityOutcome.Fail("unit_mismatch", "${a.dim}/${b.dim}")
                            val v = a.value / b.value
                            if (!v.isFinite()) QuantityOutcome.Fail("non_finite", "binary") else QuantityOutcome.Ok(Qty(v, dim, ver))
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
            val ver = values.all { it.verified }
            val v = when (fn) {
                "abs" -> kotlin.math.abs(values.first().value)
                "min" -> values.minOf { it.value }
                "max" -> values.maxOf { it.value }
                "sum" -> values.sumOf { it.value }
                else -> values.sumOf { it.value } / values.size
            }
            return if (!v.isFinite()) QuantityOutcome.Fail("non_finite", call.name) else QuantityOutcome.Ok(Qty(v, dim, ver))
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
        if (countName.containsMatchIn(lower) && u in countUnits) return null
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

    private data class AliasCounterRead(val values: List<Int>, val keys: List<String>, val malformed: Boolean)

    private fun readAliasInts(o: JsonObject?, names: List<String>): AliasCounterRead {
        if (o == null) return AliasCounterRead(emptyList(), emptyList(), false)
        val vals = mutableListOf<Int>()
        val keys = mutableListOf<String>()
        var malformed = false
        for (n in names) {
            val el = o[n] ?: continue
            if (el is JsonNull) continue
            keys += n
            val p = el as? JsonPrimitive
            if (p == null || p.isString) { malformed = true; continue }
            val i = p.intOrNull ?: p.doubleOrNull?.takeIf { it.isFinite() && it == it.toLong().toDouble() }?.toInt()
            if (i == null) malformed = true else vals += i
        }
        return AliasCounterRead(vals.distinct(), keys, malformed)
    }

    private fun combineCounterReads(reads: List<AliasCounterRead>): AliasCounterRead =
        AliasCounterRead(reads.flatMap { it.values }.distinct(), reads.flatMap { it.keys }.distinct(), reads.any { it.malformed })

    private data class AliasCounterVal(val value: Int?, val bad: Boolean)

    private fun aliasCounterValue(
        variant: String, kind: String, read: AliasCounterRead,
        blockers: MutableList<String>, notes: MutableList<String>,
    ): AliasCounterVal {
        val conflict = read.values.size > 1
        if (conflict) blockers += "counter_conflict:$variant:$kind:${read.values.joinToString("/")}"
        if (read.malformed) blockers += "counter_invalid:$variant:$kind"
        if (conflict || read.malformed) {
            notes += "Вариант $variant: поля счётчика $kind (${read.keys.joinToString(",")}) противоречат друг другу или нецелые (${read.values.joinToString("/")})."
            return AliasCounterVal(null, true)
        }
        return AliasCounterVal(read.values.firstOrNull(), false)
    }

    /** Metric names that duplicate raw variant counters (not rates and not derived formulas). */
    private fun counterKind(metric: String): String? {
        if (measureKind(metric) != null) return null
        val raw = tokenize(metric)
        if (raw.isEmpty()) return null
        val toks = raw.map {
            when (it) {
                "positives" -> "positive"
                "negatives" -> "negative"
                "counts" -> "count"
                else -> it
            }
        }
        fun has(vararg seq: String) = containsContiguous(toks, seq.toList())
        val set = toks.toSet()
        return when {
            "fp" in set || has("false", "positive") -> "fp"
            "fn" in set || has("false", "negative") || "missed" in set -> "fn"
            "tp" in set || has("true", "positive") -> "tp"
            "tn" in set || has("true", "negative") -> "tn"
            "lm" in set || has("latency", "measured", "n") || has("latency", "measured", "count") ||
                has("measured", "n") || has("measured", "count") -> "lm"
            "li" in set || has("latency", "imputed", "n") || has("latency", "imputed", "count") ||
                has("imputed", "n") || has("imputed", "count") -> "li"
            "positives" in raw || "pos" in set || has("positive", "n") || has("positive", "count") -> "pos"
            "negatives" in raw || "neg" in set || has("negative", "n") || has("negative", "count") -> "neg"
            "total" in set || has("holdout", "n") || has("total", "n") || has("events", "n") ||
                raw == listOf("n") -> "total"
            else -> null
        }
    }

    private data class CounterLink(val variant: String?, val ambiguous: Boolean)

    private fun resolveCounterLink(metric: String, variantNames: List<String>): CounterLink {
        val link = resolveMetricVariant(metric, variantNames)
        if (link.ambiguous) return CounterLink(null, true)
        if (link.variant != null) return CounterLink(link.variant, false)
        return if (variantNames.size == 1) CounterLink(variantNames.single(), false)
        else CounterLink(null, true)
    }

    private fun unitFamily(raw: String): String {
        val n = normUnit(raw)
        return when {
            n in fractionUnits -> "fraction"
            n in countUnits -> "count"
            n in msUnits -> "ms"
            n in secUnits -> "sec"
            else -> "other:$n"
        }
    }

    private fun unitConflicts(metric: String, units: Map<String, String>): List<String> {
        val entries = units.entries.filter { (k, _) ->
            val key = k.lowercase()
            val m = metric.lowercase()
            key == m || m.startsWith("${key}_") || m.startsWith("$key.") || key.startsWith("${m}_") || key.startsWith("$m.")
        }
        val families = entries.map { it.key to unitFamily(it.value) }.distinctBy { it.second }
        return if (families.map { it.second }.distinct().size > 1) families.map { "${it.first}=${units[it.first]}" } else emptyList()
    }

    private val evidenceAliasMapping = listOf(
        "hypothesis_check" to listOf("hypothesis_check", "hc"),
        "metric_definitions" to listOf("metric_definitions", "md"),
        "units" to listOf("units", "un"),
        "measurement_protocol" to listOf("measurement_protocol", "mp"),
        "variants" to listOf("variants", "v", "confusion"),
        "criterion" to listOf("criterion", "cr"),
        "comparisons" to listOf("comparisons", "cp"),
        "label_independence" to listOf("label_independence", "li"),
        "counterexamples" to listOf("counterexamples", "ce"),
        "applicability" to listOf("applicability", "ap"),
        "tradeoffs" to listOf("tradeoffs", "tr"),
    )
    private val protocolAliasMapping = listOf(
        "feature" to listOf("feature", "f"),
        "label" to listOf("label", "l"),
        "split" to listOf("split", "s"),
        "latency_measured_on" to listOf("latency_measured_on", "mo"),
        "latency_imputed_on" to listOf("latency_imputed_on", "io"),
        "latency_measured_unit" to listOf("latency_measured_unit", "mu"),
        "latency_metric_basis" to listOf("latency_metric_basis", "b"),
    )
    private val criterionAliasMapping = listOf(
        "all_of" to listOf("all_of", "all"),
        "success_outcome" to listOf("success_outcome", "so"),
        "failure_outcome" to listOf("failure_outcome", "fo"),
    )
    private val conditionAliasMapping = listOf(
        "metric" to listOf("metric", "m"),
        "op" to listOf("op", "o"),
        "other_metric" to listOf("other_metric", "om"),
        "value" to listOf("value", "v"),
        "factor" to listOf("factor", "fc"),
        "offset" to listOf("offset", "of"),
    )

    private fun aliasConflicts(
        raw: JsonObject, mapping: List<Pair<String, List<String>>>,
        numericFields: Set<String> = emptySet(),
    ): List<String> {
        val out = mutableListOf<String>()
        for ((canon, aliases) in mapping) {
            val present = aliases.mapNotNull { a -> raw[a]?.let { a to it } }
            if (present.size > 1) {
                val first = present.first().second
                val comparatorField = if (canon in numericFields) canon else ""
                if (present.drop(1).any { !sameAliasValue(comparatorField, first, it.second) }) {
                    out += "$canon:${present.joinToString("/") { it.first }}"
                }
            }
        }
        return out
    }

    private fun sameAliasValue(field: String, a: JsonElement, b: JsonElement): Boolean {
        if (a == b) return true
        if (field in setOf("factor", "offset", "value")) {
            val pa = parseNumericElement(a)
            val pb = parseNumericElement(b)
            if (pa is NumericField.Value && pb is NumericField.Value) return pa.value == pb.value
        }
        return false
    }

    private fun allAliasConflicts(rawEvidence: JsonObject): List<String> {
        val out = mutableListOf<String>()
        out += aliasConflicts(rawEvidence, evidenceAliasMapping)
        val proto = (rawEvidence["measurement_protocol"] ?: rawEvidence["mp"]) as? JsonObject
        if (proto != null) out += aliasConflicts(proto, protocolAliasMapping).map { "protocol.$it" }
        val crit = (rawEvidence["criterion"] ?: rawEvidence["cr"]) as? JsonObject
        if (crit != null) {
            out += aliasConflicts(crit, criterionAliasMapping).map { "criterion.$it" }
            val conditionNumerics = setOf("value", "factor", "offset")
            val arrays = listOfNotNull(crit["all_of"] as? JsonArray, crit["all"] as? JsonArray)
            for (arr in arrays) for ((idx, el) in arr.withIndex()) {
                val c = el as? JsonObject ?: continue
                out += aliasConflicts(c, conditionAliasMapping, conditionNumerics).map { "criterion[$idx].$it" }
                val right = c["right"] as? JsonObject
                if (right != null) {
                    out += aliasConflicts(right, conditionAliasMapping, conditionNumerics).map { "criterion[$idx].right.$it" }
                    // Left condition and right object both declaring the same logical field with different values.
                    val flatPairs = listOf(
                        "other_metric" to (listOf("other_metric", "om") to listOf("other_metric", "om", "metric", "m")),
                        "factor" to (listOf("factor", "fc") to listOf("factor", "fc")),
                        "offset" to (listOf("offset", "of") to listOf("offset", "of")),
                        "value" to (listOf("value", "v") to listOf("value", "v")),
                    )
                    for ((field, pair) in flatPairs) {
                        val condVals = pair.first.mapNotNull { c[it] }
                        val rightVals = pair.second.mapNotNull { right[it] }
                        val all = condVals + rightVals
                        if (all.size > 1 && all.drop(1).any { !sameAliasValue(field, all.first(), it) }) {
                            out += "criterion[$idx].$field:top+right"
                        }
                    }
                }
            }
        }
        return out
    }

    private fun matchingMetricDefinitions(defs: JsonObject?, metricName: String, kind: String?): List<Pair<String, String>> {
        if (defs == null) return emptyList()
        val mt = tokenize(metricName)
        val genericNames = when (kind) {
            "fpr" -> setOf("fpr", "false_positive_rate", "false_positive_fraction", "false_positive_ratio")
            "fnr" -> setOf("fnr", "false_negative_rate", "miss_rate")
            "recall" -> setOf("rec", "recall", "tpr", "sensitivity", "true_positive_rate")
            "specificity" -> setOf("tnr", "specificity", "true_negative_rate")
            "precision" -> setOf("precision", "ppv")
            "accuracy" -> setOf("accuracy", "acc")
            else -> emptySet()
        }
        val out = mutableListOf<Pair<String, String>>()
        for ((k, v) in defs) {
            val text = (v as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (text.isBlank()) continue
            val kt = tokenize(k)
            val match = k.equals(metricName, ignoreCase = true) ||
                (kt.isNotEmpty() && containsContiguous(mt, kt)) ||
                (k.lowercase() in genericNames)
            if (match) out += k to text
        }
        return out
    }

    private fun approxSame(a: Double, b: Double): Boolean =
        a.isFinite() && b.isFinite() && kotlin.math.abs(a - b) <= 1e-9 * maxOf(1.0, kotlin.math.abs(a), kotlin.math.abs(b))

    private data class DefinitionEval(val parseOk: Boolean, val value: Double? = null, val problem: String = "")

    private fun evalMetricDefinition(text: String, variant: JsonObject): DefinitionEval {
        val parsed = parseExpression(text)
        if (parsed !is ExprParseResult.Ok) return DefinitionEval(false)
        fun vi(vararg names: String): Double? = int(variant, *names)?.toDouble()
        val env = mapOf(
            "fp" to (vi("fp", "false_positives", "false_positive") ?: return DefinitionEval(true, null, "fp_missing")),
            "fn" to (vi("fn", "false_negatives", "false_negative", "missed_events", "missed") ?: return DefinitionEval(true, null, "fn_missing")),
            "tp" to (vi("tp", "true_positives", "true_positive") ?: return DefinitionEval(true, null, "tp_missing")),
            "tn" to (vi("tn", "true_negatives", "true_negative") ?: return DefinitionEval(true, null, "tn_missing")),
            "positives" to (vi("positives", "positive_n", "true_stops", "pos", "positive", "positive_count") ?: return DefinitionEval(true, null, "positives_missing")),
            "negatives" to (vi("negatives", "negative_n", "neg", "negative", "negative_count") ?: return DefinitionEval(true, null, "negatives_missing")),
        )
        val aliasEnv = mutableMapOf<String, Double>()
        aliasEnv.putAll(env)
        for ((a, b) in listOf(
            "false_positive" to "fp", "false_positives" to "fp",
            "false_negative" to "fn", "false_negatives" to "fn", "missed" to "fn",
            "true_positive" to "tp", "true_positives" to "tp",
            "true_negative" to "tn", "true_negatives" to "tn",
            "pos" to "positives", "positive" to "positives", "positive_n" to "positives", "true_stops" to "positives",
            "neg" to "negatives", "negative" to "negatives", "negative_n" to "negatives",
        )) aliasEnv[a] = env.getValue(b)
        aliasEnv["total"] = env.getValue("positives") + env.getValue("negatives")
        aliasEnv["n"] = aliasEnv.getValue("total")
        aliasEnv["holdout_n"] = aliasEnv.getValue("total")
        aliasEnv["total_n"] = aliasEnv.getValue("total")
        env["lm"]?.let { aliasEnv["lm"] = it }
        env["li"]?.let { aliasEnv["li"] = it }
        vi("lm", "latency_measured_n", "measured_n", "latency_measured_count")?.let {
            aliasEnv["lm"] = it; aliasEnv["measured_n"] = it; aliasEnv["latency_measured_n"] = it
        }
        vi("li", "latency_imputed_n", "imputed_n", "latency_imputed_count")?.let {
            aliasEnv["li"] = it; aliasEnv["imputed_n"] = it; aliasEnv["latency_imputed_n"] = it
        }
        val fp0 = env.getValue("fp"); val fn0 = env.getValue("fn")
        val tp0 = env.getValue("tp"); val tn0 = env.getValue("tn")
        val pos0 = env.getValue("positives"); val neg0 = env.getValue("negatives")
        val recall0 = if (pos0 > 0) tp0 / pos0 else 0.0
        val fnr0 = if (pos0 > 0) fn0 / pos0 else 0.0
        val spec0 = if (neg0 > 0) tn0 / neg0 else 0.0
        val fpr0 = if (neg0 > 0) fp0 / neg0 else 0.0
        val prec0 = if (tp0 + fp0 > 0) tp0 / (tp0 + fp0) else 0.0
        val acc0 = if (pos0 + neg0 > 0) (tp0 + tn0) / (pos0 + neg0) else 0.0
        aliasEnv["fpr"] = fpr0; aliasEnv["false_positive_rate"] = fpr0
        aliasEnv["fnr"] = fnr0; aliasEnv["false_negative_rate"] = fnr0
        aliasEnv["tpr"] = recall0; aliasEnv["true_positive_rate"] = recall0
        aliasEnv["rec"] = recall0; aliasEnv["recall"] = recall0; aliasEnv["sensitivity"] = recall0
        aliasEnv["tnr"] = spec0; aliasEnv["true_negative_rate"] = spec0; aliasEnv["specificity"] = spec0
        aliasEnv["precision"] = prec0; aliasEnv["ppv"] = prec0
        aliasEnv["accuracy"] = acc0; aliasEnv["acc"] = acc0
        fun ev(expr: DimExpr): DefinitionEval {
            return when (expr) {
                is DimExpr.Num -> DefinitionEval(true, expr.value)
                is DimExpr.Var -> {
                    val v = aliasEnv[expr.name.lowercase()]
                    if (v == null) DefinitionEval(true, null, "unknown_var:${expr.name}")
                    else DefinitionEval(true, v)
                }
                is DimExpr.Unary -> {
                    val r = ev(expr.operand)
                    if (r.value == null) r else DefinitionEval(true, if (expr.op == '-') -r.value else r.value)
                }
                is DimExpr.Binary -> {
                    val l = ev(expr.left); if (l.value == null) return l
                    val rr = ev(expr.right); if (rr.value == null) return rr
                    val v = when (expr.op) {
                        '+' -> l.value + rr.value
                        '-' -> l.value - rr.value
                        '*' -> l.value * rr.value
                        '/' -> if (rr.value == 0.0) return DefinitionEval(true, null, "division_by_zero") else l.value / rr.value
                        else -> return DefinitionEval(true, null, "unknown_op:${expr.op}")
                    }
                    if (!v.isFinite()) DefinitionEval(true, null, "non_finite") else DefinitionEval(true, v)
                }
                is DimExpr.Call -> {
                    val fn = expr.name.lowercase()
                    if (fn !in setOf("abs", "min", "max", "mean", "avg", "sum") || expr.args.isEmpty())
                        return DefinitionEval(true, null, "unknown_operation:${expr.name}")
                    val vals = mutableListOf<Double>()
                    for (arg in expr.args) {
                        val r = ev(arg)
                        if (r.value == null) return r
                        vals += r.value
                    }
                    if (fn == "abs" && vals.size != 1) return DefinitionEval(true, null, "abs_arity")
                    val v = when (fn) {
                        "abs" -> kotlin.math.abs(vals.first())
                        "min" -> vals.minOf { it }
                        "max" -> vals.maxOf { it }
                        "sum" -> vals.sumOf { it }
                        else -> vals.sumOf { it } / vals.size
                    }
                    if (!v.isFinite()) DefinitionEval(true, null, "non_finite") else DefinitionEval(true, v)
                }
            }
        }
        return ev(parsed.expr)
    }

    private fun int(o: JsonObject, vararg names: String): Int? {
        for (n in names) {
            val p = o[n] as? JsonPrimitive ?: continue
            p.intOrNull?.let { return it }
            p.doubleOrNull?.let { if (it == it.toLong().toDouble()) return it.toInt() }
        }
        return null
    }

    private sealed class NumericField {
        object Absent : NumericField()
        data class Value(val value: Double) : NumericField()
        data class Invalid(val reason: String) : NumericField()
    }

    private val numericLiteralRegex =
        Regex("^[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?$")

    private fun parseNumericElement(el: JsonElement?): NumericField {
        if (el == null || el is JsonNull) return NumericField.Invalid("null")
        val p = el as? JsonPrimitive ?: return NumericField.Invalid("not_number")
        if (p.isString) {
            val raw = p.content.trim()
            if (raw.isEmpty()) return NumericField.Invalid("empty")
            if (!numericLiteralRegex.matches(raw)) return NumericField.Invalid("not_numeric")
            val d = raw.toDoubleOrNull() ?: return NumericField.Invalid("not_numeric")
            return if (d.isFinite()) NumericField.Value(d) else NumericField.Invalid("non_finite")
        }
        val d = p.doubleOrNull ?: return NumericField.Invalid("not_numeric")
        return if (d.isFinite()) NumericField.Value(d) else NumericField.Invalid("non_finite")
    }

    private fun numericField(o: JsonObject, name: String): NumericField =
        if (!o.containsKey(name)) NumericField.Absent else parseNumericElement(o[name])

    private fun num(o: JsonObject, name: String): Double? =
        when (val f = numericField(o, name)) {
            is NumericField.Value -> f.value
            else -> null
        }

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
