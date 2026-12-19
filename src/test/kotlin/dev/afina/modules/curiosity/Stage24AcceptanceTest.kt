package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Section-24 acceptance: optional criterion numbers use defaults only when truly absent. */
class Stage24AcceptanceTest {
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()
        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
    }

    private var now = 1_810_000_000_000L
    private fun svc(store: CuriosityStore = MemoryStore()) = CuriosityService(store, clock = { now })

    private fun num(v: Number): JsonElement = JsonPrimitive(v)
    private fun str(v: String): JsonElement = JsonPrimitive(v)
    private fun bool(v: Boolean): JsonElement = JsonPrimitive(v)
    private fun JsonObject.putEl(k: String, v: JsonElement): JsonObject = JsonObject(toMutableMap().also { it[k] = v })
    private fun JsonObject.without(k: String): JsonObject = JsonObject(toMutableMap().also { it.remove(k) })
    private fun JsonObject.obj(k: String): JsonObject = this[k]!!.jsonObject
    private fun JsonObject.editObj(k: String, f: (JsonObject) -> JsonObject): JsonObject = putEl(k, f(obj(k)))

    private fun thresholdResult(outcome: String = "success", factor: JsonElement = num(0.2)): JsonObject = buildJsonObject {
        put("outcome", outcome)
        put("metrics", buildJsonObject {
            put("fpr_alpha", 0.05); put("fpr_beta", 0.0125)
            put("recall_beta", 1.0); put("lat_beta", 27.5)
        })
        put("observation", "threshold hidden case")
        put("evidence", buildJsonObject {
            put("hypothesis_check", "FPR reduction >= 80 percent")
            put("metric_definitions", buildJsonObject {
                put("fpr", "fp/(fp+tn)"); put("rec", "tp/(tp+fn)"); put("lat", "mean measured ms on tp")
            })
            put("units", buildJsonObject {
                put("fpr_alpha", "fraction"); put("fpr_beta", "fraction")
                put("recall_beta", "fraction"); put("lat_beta", "ms")
            })
            put("measurement_protocol", buildJsonObject {
                put("feature", "filtered score"); put("label", "synthetic ground truth"); put("split", "fresh hidden holdout")
                put("latency_measured_on", "tp"); put("latency_imputed_on", "fn")
                put("latency_measured_unit", "ms"); put("latency_metric_basis", "detected_only")
            })
            put("variants", buildJsonObject {
                put("alpha", buildJsonObject {
                    put("positives", 50); put("negatives", 80); put("tp", 50); put("fn", 0); put("fp", 4); put("tn", 76)
                    put("latency_measured_n", 50); put("latency_imputed_n", 0); put("latency_imputation_rule", "measured tp only")
                })
                put("beta", buildJsonObject {
                    put("positives", 50); put("negatives", 80); put("tp", 50); put("fn", 0); put("fp", 1); put("tn", 79)
                    put("latency_measured_n", 50); put("latency_imputed_n", 0); put("latency_imputation_rule", "measured tp only")
                })
            })
            put("criterion", buildJsonObject {
                put("all_of", buildJsonArray {
                    add(buildJsonObject {
                        put("metric", "fpr_beta"); put("op", "<="); put("other_metric", "fpr_alpha"); put("factor", factor)
                    })
                    add(buildJsonObject { put("metric", "recall_beta"); put("op", ">="); put("value", 0.95) })
                    add(buildJsonObject { put("metric", "lat_beta"); put("op", "<="); put("value", 50) })
                })
                put("success_outcome", "success"); put("failure_outcome", "falsified")
            })
            put("comparisons", JsonArray(emptyList()))
            put("label_independence", false)
            put("counterexamples", buildJsonArray { add(str("zero fp boundary")) })
            put("applicability", "synthetic hidden stream only")
            put("tradeoffs", JsonArray(emptyList()))
        })
    }

    private fun withCondition(base: JsonObject, index: Int = 0, block: (JsonObject) -> JsonObject): JsonObject {
        val ev = base.obj("evidence")
        val cr = ev.obj("criterion")
        val all = cr["all_of"]!!.jsonArray
        val changed = JsonArray(all.mapIndexed { i, el -> if (i == index) block(el.jsonObject) else el })
        return base.putEl("evidence", ev.putEl("criterion", cr.putEl("all_of", changed)))
    }

    private fun withMetric(base: JsonObject, name: String, value: JsonElement): JsonObject =
        base.editObj("metrics") { it.putEl(name, value) }

    private fun withVariant(base: JsonObject, variant: String, key: String, value: JsonElement): JsonObject =
        base.editObj("evidence") { ev -> ev.editObj("variants") { vs -> vs.editObj(variant) { v -> v.putEl(key, value) } } }

    private fun withComparison(base: JsonObject, comparison: JsonObject): JsonObject =
        base.editObj("evidence") { it.putEl("comparisons", buildJsonArray { add(comparison) }) }

    private fun audit(r: JsonObject): ExperimentAudit = ExperimentEvaluator.audit(r, "stage24", "{}")

    private fun assertBlockedMalformed(a: ExperimentAudit, label: String, prefix: String = "criterion_condition_") {
        assertFalse("$label must not confirm: ${a.blockers}", a.canConfirm)
        assertFalse("$label must not publish: ${a.blockers}", a.publishable)
        assertNull("$label criterion must stay undecided: ${a.blockers}", a.criterionPassed)
        assertEquals("$label must keep question open: ${a.blockers}", "needs_more_data", a.recommendedDecision)
        assertTrue("$label must report malformed criterion: ${a.blockers}", a.blockers.any { it.startsWith(prefix) })
        assertTrue("$label must have data blocker: ${a.blockers}", a.dataBlockers.isNotEmpty())
        assertFalse("$label must not silently evaluate criterion: ${a.blockers}", a.blockers.any { it.startsWith("criterion_failed:") })
        assertFalse("$label single malformed field is not an alias conflict: ${a.blockers}", a.conflictDetected)
    }

    @Test fun stage24_factor_and_offset_defaults_only_when_absent_and_never_on_parse_error() {
        val successNumeric = audit(thresholdResult("success", num(0.2)))
        assertFalse(successNumeric.canConfirm); assertFalse(successNumeric.publishable)
        assertNull(successNumeric.criterionPassed)
        assertTrue(successNumeric.blockers.any { it.startsWith("criterion_failed:") })
        assertFalse(successNumeric.blockers.any { it.startsWith("criterion_condition_invalid") })

        val honestFail = audit(thresholdResult("falsified", num(0.2)))
        assertFalse(honestFail.canConfirm); assertTrue(honestFail.publishable)
        assertEquals(false, honestFail.criterionPassed)
        assertTrue(honestFail.dataBlockers.isEmpty()); assertFalse(honestFail.conflictDetected)
        assertEquals("revise_hypothesis", honestFail.recommendedDecision)

        // Honest 75% reduction passes a 70% requirement, while 75% fails a strict 80% requirement.
        val honest70 = audit(thresholdResult("success", num(0.3)))
        assertTrue("75% >= 70% must confirm: ${honest70.blockers}", honest70.canConfirm)
        assertTrue(honest70.publishable); assertEquals(true, honest70.criterionPassed)

        val missingFactor = withCondition(thresholdResult("success", num(0.3))) { it.without("factor") }
        assertTrue("absent factor defaults to 1: ${audit(missingFactor).blockers}", audit(missingFactor).canConfirm)
        val missingOffset = withCondition(thresholdResult("success", num(0.3))) { it.without("offset") }
        assertTrue("absent offset defaults to 0: ${audit(missingOffset).blockers}", audit(missingOffset).canConfirm)
        val explicitZeroOffset = withCondition(thresholdResult("success", num(0.3))) { it.putEl("offset", num(0.0)) }
        assertTrue("explicit zero offset is valid: ${audit(explicitZeroOffset).blockers}", audit(explicitZeroOffset).canConfirm)
        val explicitZeroFactorFail = audit(thresholdResult("falsified", num(0.0)))
        assertFalse(explicitZeroFactorFail.conflictDetected)
        assertEquals(false, explicitZeroFactorFail.criterionPassed)
        assertTrue(explicitZeroFactorFail.publishable)
        assertFalse(explicitZeroFactorFail.blockers.any { it.startsWith("criterion_condition_") })

        val malformedValues: List<Pair<String, JsonElement>> = listOf(
            "comma" to str("0,2"), "bad" to str("bad"), "empty" to str(""), "spaces" to str("   "),
            "null" to JsonNull, "true" to bool(true), "false" to bool(false),
            "array" to JsonArray(listOf(num(0.2))), "object" to buildJsonObject { put("v", 0.2) },
            "nan_string" to str("NaN"), "infinity_string" to str("Infinity"),
            "overflow_string" to str("1e999"), "hex_string" to str("0x1p-3"),
        )
        for ((label, value) in malformedValues) {
            for (outcome in listOf("success", "falsified")) {
                for (field in listOf("factor", "offset")) {
                    val a = audit(withCondition(thresholdResult(outcome, num(0.3))) { it.putEl(field, value) })
                    assertBlockedMalformed(a, "$field=$label/$outcome")
                }
            }
        }
        // Non-finite numeric overflow is reported as non-finite rather than replaced by defaults.
        val overflow = audit(withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("factor", str("1e999")) })
        assertTrue(overflow.blockers.any { it.startsWith("criterion_condition_non_finite:") })
        assertBlockedMalformed(overflow, "overflow", "criterion_condition_")

        // Correct numeric and numeric-string forms stay compatible; alias equivalence is accepted.
        val validString = withCondition(thresholdResult("success", num(0.3))) { it.putEl("factor", str("0.3")) }
        assertTrue("numeric string 0.3 is a valid number: ${audit(validString).blockers}", audit(validString).canConfirm)
        val factorAliasSame = withCondition(thresholdResult("success", num(0.3))) { it.putEl("fc", num(0.3)) }
        assertTrue("factor/fc equal must pass: ${audit(factorAliasSame).blockers}", audit(factorAliasSame).canConfirm)
        val factorAliasStringEq = withCondition(thresholdResult("success", num(0.3))) { it.putEl("fc", str("0.3")) }
        assertTrue("factor/fc numeric-equivalent must pass: ${audit(factorAliasStringEq).blockers}", audit(factorAliasStringEq).canConfirm)
        val factorAliasConflict = withCondition(thresholdResult("success", num(0.3))) { it.putEl("fc", num(0.2)) }
        val fac = audit(factorAliasConflict)
        assertTrue(fac.conflictDetected); assertNull(fac.criterionPassed); assertFalse(fac.publishable)
        assertTrue(fac.blockers.any { it.startsWith("evidence_alias_conflict:criterion[0].factor") })
        val fcNullOnly = withCondition(thresholdResult("falsified", num(0.3))) { it.without("factor").putEl("fc", JsonNull) }
        assertBlockedMalformed(audit(fcNullOnly), "fc null only")
        val ofBadOnly = withCondition(thresholdResult("falsified", num(0.3))) { it.without("offset").putEl("of", str("-0,01")) }
        assertBlockedMalformed(audit(ofBadOnly), "of bad only")
        val badAlias = withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("fc", str("0,3")) }
        val bac = audit(badAlias)
        assertTrue(bac.conflictDetected); assertNull(bac.criterionPassed); assertFalse(bac.publishable)
        val bothBadAlias = withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("factor", str("bad")).putEl("fc", str("bad")) }
        assertBlockedMalformed(audit(bothBadAlias), "factor+fc both bad")
        val nullAlias = withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("fc", JsonNull) }
        val na = audit(nullAlias)
        assertTrue(na.conflictDetected); assertNull(na.criterionPassed); assertFalse(na.publishable)
        assertTrue(na.blockers.any { it.startsWith("evidence_alias_conflict:criterion[0].factor") })
    }

    @Test fun stage24_aliases_nested_right_value_conditions_both_directions_and_controls() {
        val fcOnly = withCondition(thresholdResult("success", num(0.3))) { it.without("factor").putEl("fc", num(0.3)) }
        assertTrue("short alias fc valid: ${audit(fcOnly).blockers}", audit(fcOnly).canConfirm)
        val ofOnly = withCondition(thresholdResult("success", num(0.3))) { it.putEl("of", num(0.0)) }
        assertTrue("short alias of valid: ${audit(ofOnly).blockers}", audit(ofOnly).canConfirm)
        val shortNames = Json.parseToJsonElement(
            """{"outcome":"success","metrics":{"fpr_alpha":0.05,"fpr_beta":0.0125,"recall_beta":1.0,"lat_beta":27.5},
                "observation":"short aliases","evidence":{"hypothesis_check":"criterion",
                "metric_definitions":{"fpr":"fp/(fp+tn)","rec":"tp/(tp+fn)","lat":"mean measured ms on tp"},
                "units":{"fpr_alpha":"fraction","fpr_beta":"fraction","recall_beta":"fraction","lat_beta":"ms"},
                "measurement_protocol":{"feature":"score","label":"truth","split":"holdout","latency_measured_on":"tp","latency_imputed_on":"fn","latency_measured_unit":"ms","latency_metric_basis":"detected_only"},
                "variants":{"alpha":{"pos":50,"neg":80,"tp":50,"fn":0,"fp":4,"tn":76,"lm":50,"li":0},
                            "beta":{"pos":50,"neg":80,"tp":50,"fn":0,"fp":1,"tn":79,"lm":50,"li":0}},
                "criterion":{"all":[{"m":"fpr_beta","o":"<=","om":"fpr_alpha","fc":0.3},
                                    {"m":"recall_beta","o":">=","v":0.95},
                                    {"m":"lat_beta","o":"<=","v":50}],"so":"success","fo":"falsified"},
                "comparisons":[],"label_independence":false,"counterexamples":["edge"],"applicability":"synthetic","tradeoffs":[]}}"""
        ).jsonObject
        assertTrue("short names m/o/om/fc/v/all/so/fo must work: ${audit(shortNames).blockers}", audit(shortNames).canConfirm)
        val shortBad = Json.parseToJsonElement(shortNames.toString()).jsonObject
            .editObj("evidence") { ev -> ev.editObj("criterion") { cr ->
                val arr = cr["all"]!!.jsonArray.toMutableList(); arr[0] = (arr[0] as JsonObject).putEl("fc", str("0,3"))
                cr.putEl("all", JsonArray(arr))
            } }
        assertBlockedMalformed(audit(shortBad), "short fc comma")

        // Nested right with long and short names, equivalent forms and malformed forms.
        fun rightOnly(right: JsonElement): JsonObject = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("right", right)
        }
        assertTrue(audit(rightOnly(buildJsonObject {
            put("other_metric", "fpr_alpha"); put("factor", 0.3)
        })).canConfirm)
        assertTrue(audit(rightOnly(buildJsonObject {
            put("metric", "fpr_alpha"); put("factor", 0.3)
        })).canConfirm)
        assertTrue("nested short aliases in right must work", audit(rightOnly(buildJsonObject {
            put("m", "fpr_alpha"); put("fc", 0.3)
        })).canConfirm)
        assertTrue(audit(rightOnly(buildJsonObject {
            put("om", "fpr_alpha"); put("fc", str("0.3")); put("of", 0.0)
        })).canConfirm)
        for ((label, right) in listOf(
            "null" to JsonNull, "string" to str("bad"), "array" to JsonArray(listOf(num(1))),
            "empty_object" to buildJsonObject { }, "unknown_fields" to buildJsonObject { put("foo", 1) },
        )) {
            val a = audit(rightOnly(right))
            assertBlockedMalformed(a, "right=$label")
        }
        for ((label, right) in listOf(
            "bad_factor" to buildJsonObject { put("other_metric", "fpr_alpha"); put("factor", "0,3") },
            "bad_short_fc" to buildJsonObject { put("m", "fpr_alpha"); put("fc", "bad") },
            "bad_offset" to buildJsonObject { put("other_metric", "fpr_alpha"); put("factor", 0.3); put("offset", "-0,01") },
            "bad_short_of" to buildJsonObject { put("m", "fpr_alpha"); put("fc", 0.3); put("of", "-0,01") },
            "null_factor" to buildJsonObject { put("other_metric", "fpr_alpha"); put("factor", JsonNull) },
        )) {
            assertBlockedMalformed(audit(rightOnly(right)), "right=$label")
        }
        // Top-level field combined with nested right uses normal precedence/conflict rules.
        fun topAndRight(top: JsonObject, right: JsonObject): JsonObject =
            withCondition(thresholdResult("success", num(0.3))) { c ->
                val merged = c.toMutableMap()
                top.forEach { (k, v) -> merged[k] = v }
                JsonObject(merged).putEl("right", right)
            }
        assertTrue(audit(topAndRight(buildJsonObject { put("factor", num(0.3)) }, buildJsonObject { put("factor", num(0.3)) })).canConfirm)
        assertTrue(audit(topAndRight(buildJsonObject { put("factor", num(0.3)) }, buildJsonObject { put("factor", str("0.3")) })).canConfirm)
        val rightConflict = audit(topAndRight(buildJsonObject { put("factor", num(0.3)) }, buildJsonObject { put("factor", num(0.2)) }))
        assertTrue(rightConflict.conflictDetected); assertNull(rightConflict.criterionPassed); assertFalse(rightConflict.publishable)
        assertTrue(rightConflict.blockers.any { it.startsWith("evidence_alias_conflict:criterion[0].factor") })
        val rightTopBadBoth = audit(topAndRight(buildJsonObject { put("factor", str("bad")) }, buildJsonObject { put("factor", str("bad")) }))
        assertBlockedMalformed(rightTopBadBoth, "top+right both bad")
        // Duplicate aliases wholly inside right and value via nested right.
        assertTrue(audit(rightOnly(buildJsonObject { put("m", "fpr_alpha"); put("factor", 0.3); put("fc", 0.3) })).canConfirm)
        assertTrue(audit(rightOnly(buildJsonObject { put("m", "fpr_alpha"); put("factor", 0.3); put("fc", str("0.3")) })).canConfirm)
        val rightInternalConflict = audit(rightOnly(buildJsonObject { put("m", "fpr_alpha"); put("factor", 0.3); put("fc", 0.2) }))
        assertTrue(rightInternalConflict.conflictDetected); assertNull(rightInternalConflict.criterionPassed); assertFalse(rightInternalConflict.publishable)
        val rightValueValid = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("right", buildJsonObject { put("v", num(0.02)) })
        }
        assertTrue(audit(rightValueValid).canConfirm)
        val rightValueBad = withCondition(thresholdResult("falsified", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("right", buildJsonObject { put("v", str("0,02")) })
        }
        assertBlockedMalformed(audit(rightValueBad), "nested value comma")
        // Top-level other_metric mixed with nested value is ambiguous and must not be silently merged.
        val topOtherRightValue = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("factor").putEl("right", buildJsonObject { put("value", num(0.02)) })
        }
        val terv = audit(topOtherRightValue)
        assertTrue(terv.blockers.any { it.startsWith("criterion_condition_ambiguous:") })
        assertBlockedMalformed(terv, "top other_metric + right value")
        // Top-level other_metric + nested factor works and conflicts are detected against top factor.
        val topOtherRightFactor = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("factor").putEl("right", buildJsonObject { put("factor", num(0.3)) })
        }
        assertTrue("top other_metric + right factor: ${audit(topOtherRightFactor).blockers}", audit(topOtherRightFactor).canConfirm)
        val topFactorRightConflict = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.putEl("right", buildJsonObject { put("factor", num(0.2)) })
        }
        val tfc = audit(topFactorRightConflict)
        assertTrue(tfc.conflictDetected); assertNull(tfc.criterionPassed); assertFalse(tfc.publishable)
        assertTrue(tfc.blockers.any { it.startsWith("evidence_alias_conflict:criterion[0].factor:top+right") })

        // Value conditions: default 1/0 are not applied to value thresholds; malformed values block.
        fun valueCondition(value: JsonElement, extra: JsonObject = buildJsonObject { }): JsonObject =
            withCondition(thresholdResult("success", num(0.3))) { c ->
                val base = c.without("other_metric").without("factor").without("offset").putEl("value", value)
                JsonObject(base.toMutableMap().also { m -> extra.forEach { (k, v) -> m[k] = v } })
            }
        assertTrue(audit(valueCondition(num(0.02))).canConfirm)
        val valueSuccessZero = audit(valueCondition(num(0.0)))
        assertFalse(valueSuccessZero.canConfirm); assertNull(valueSuccessZero.criterionPassed)
        assertFalse(valueSuccessZero.conflictDetected)
        assertNull(valueSuccessZero.criterionPassed)
        val valueZeroFail = thresholdResult("falsified", num(0.3)).let { r ->
            withCondition(r) { c -> c.without("other_metric").without("factor").putEl("value", num(0.0)) }
        }
        val vz = audit(valueZeroFail)
        assertTrue(vz.publishable); assertEquals(false, vz.criterionPassed); assertFalse(vz.conflictDetected)
        val valueStringValid = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("value", str("0.02"))
        }
        assertTrue(audit(valueStringValid).canConfirm)
        val shortValueValid = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("v", num(0.02))
        }
        assertTrue(audit(shortValueValid).canConfirm)
        for ((label, v) in listOf(
            "comma" to str("0,02"), "bad" to str("bad"), "empty" to str(""), "null" to JsonNull,
            "bool" to bool(true), "array" to JsonArray(listOf(num(0.02))), "inf" to str("Infinity"),
            "nan" to str("NaN"), "overflow" to str("1e999"),
        )) {
            for (outcome in listOf("success", "falsified")) {
                val r = withCondition(thresholdResult(outcome, num(0.3))) { c ->
                    c.without("other_metric").without("factor").putEl("value", v)
                }
                assertBlockedMalformed(audit(r), "value=$label/$outcome")
            }
        }
        // Ambiguity/mixing with other_metric or factor remains blocked regardless of parse success.
        val valueAndOther = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("value", num(0.02)).putEl("other_metric", str("fpr_alpha"))
        }
        assertBlockedMalformed(audit(valueAndOther), "value+other", "criterion_condition_")
        val valueBadAndOther = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("value", str("0,02")).putEl("other_metric", str("fpr_alpha"))
        }
        assertBlockedMalformed(audit(valueBadAndOther), "bad value+other")
        val valueAndFactor = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("value", num(0.02)).putEl("factor", num(1.0))
        }
        assertBlockedMalformed(audit(valueAndFactor), "value+factor", "criterion_condition_")
        val valueAndBadFactor = withCondition(thresholdResult("success", num(0.3))) { c ->
            c.without("other_metric").without("factor").putEl("value", num(0.02)).putEl("factor", str("bad"))
        }
        assertBlockedMalformed(audit(valueAndBadFactor), "value+bad factor")
        for ((label, other) in listOf("null" to JsonNull, "blank" to str(""), "number" to num(123))) {
            val r = withCondition(thresholdResult("success", num(0.3))) { c ->
                c.without("other_metric").putEl("value", num(0.02)).putEl("other_metric", other)
            }
            val a = audit(r)
            assertFalse(a.canConfirm); assertFalse(a.publishable); assertNull(a.criterionPassed)
            assertEquals("needs_more_data", a.recommendedDecision)
            assertTrue("other_metric $label must block: ${a.blockers}", a.blockers.any { it.startsWith("criterion_condition_") || it == "criterion_incomplete" })
        }

        // Comparison direction and combinations: both <= and >= with valid and malformed coefficients.
        val geValid = withCondition(thresholdResult("success", num(0.2))) { it.putEl("op", str(">=")) }
        assertTrue("fpr_beta >= 0.2*fpr_alpha must confirm: ${audit(geValid).blockers}", audit(geValid).canConfirm)
        val geMalformed = withCondition(thresholdResult("falsified", num(0.2))) { it.putEl("op", str(">=")).putEl("factor", str("0,2")) }
        assertBlockedMalformed(audit(geMalformed), ">= malformed factor")
        val geHonestFail = audit(withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("op", str(">=")) })
        assertEquals(false, geHonestFail.criterionPassed); assertTrue(geHonestFail.publishable)
        val comboValid = withCondition(thresholdResult("success", num(0.3))) { it.putEl("factor", num(0.8)).putEl("offset", num(-0.02)) }
        assertTrue("combined factor/offset must evaluate: ${audit(comboValid).blockers}", audit(comboValid).canConfirm)
        val comboBadOffset = withCondition(thresholdResult("falsified", num(0.3))) { it.putEl("factor", num(0.8)).putEl("offset", str("-0,02")) }
        assertBlockedMalformed(audit(comboBadOffset), "combo malformed offset")
        val comboBadFactor = withCondition(thresholdResult("success", num(0.3))) { it.putEl("factor", str("0,8")).putEl("offset", num(-0.02)) }
        assertBlockedMalformed(audit(comboBadFactor), "combo malformed factor")
    }

    @Test fun stage24_service_rejects_malformed_confirm_and_refute_and_never_restores_false_success() {
        val store = MemoryStore()
        var s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Malformed threshold", "free_choice", "", now = now)
        val (_, project) = s.createProject("u", topic!!.id, "Can malformed threshold confirm?", "m",
            "исходная гипотеза", "критерий", "стоп", now = now)
        val pid = project!!.id
        val (_, attempt) = s.startAttempt("u", pid, "сырой опыт", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "malformed-key", now = now)
        val aid = attempt!!.id
        assertTrue(s.recordAttemptOutcome("u", pid, aid, "success", "заявленный успех", now = now).ok)
        assertNull(s.sharePayload("u", pid, now + 1))

        val malformedAudit = audit(withCondition(thresholdResult("success", num(0.3))) { it.putEl("factor", str("0,2")) })
        assertBlockedMalformed(malformedAudit, "service malformed audit")
        assertFalse(s.recordAnalysis("u", pid, aid, "x", "подтверждено", "confirm", null, "close", now + 2, audit = malformedAudit).first.ok)
        assertEquals("confirm_not_supported",
            s.recordAnalysis("u", pid, aid, "x", "подтверждено", "confirm", null, "close", now + 2, audit = malformedAudit).first.errorCode)
        assertFalse(s.recordAnalysis("u", pid, aid, "x", "опровергнуто", "close_falsified", null, "close", now + 3, audit = malformedAudit).first.ok)
        assertEquals("falsification_not_supported",
            s.recordAnalysis("u", pid, aid, "x", "опровергнуто", "close_falsified", null, "close", now + 3, audit = malformedAudit).first.errorCode)
        assertEquals("", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", s.project("u", pid)!!.hypothesis)
        assertNull(s.sharePayload("u", pid, now + 4))
        s = svc(store)
        assertNull(s.sharePayload("u", pid, now + 5))

        // Conflicting/invalid revision cannot change hypothesis or close the question; it becomes open.
        val rev = s.recordAnalysis("u", pid, aid, "пересмотр", "неверный вывод", "revise_hypothesis",
            "неверная гипотеза", "шаг", now + 6, audit = malformedAudit, reviewJson = "{\"flaws\":[\"коэффициент нечитаем\"]}")
        assertTrue(rev.first.ok)
        assertEquals("needs_more_data", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", s.project("u", pid)!!.hypothesis)
        assertEquals(1, s.project("u", pid)!!.hypothesisVersion)
        assertTrue(s.projectJournal("u", pid).none { it.kind == "hypothesis_changed" || it.kind == "conclusion" })
        assertNull(s.sharePayload("u", pid, now + 7))
        val exOpen = s.explainPosition("u", pid)!!
        assertEquals("needs_more_data", exOpen["lastAnalysisDecision"])
        assertEquals(false, exOpen["lastAnalysisPublishable"])
        assertTrue(exOpen["lastAnalysisDecision"].toString() != "confirm")
        val closeInv = s.recordAnalysis("u", pid, aid, "закрытие", "неопределённо", "close_inconclusive",
            null, "шаг", now + 8, audit = malformedAudit)
        assertTrue(closeInv.first.ok)
        assertEquals("active", s.project("u", pid)!!.status)
        assertEquals("needs_more_data", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertNull(s.sharePayload("u", pid, now + 9))

        // Correct valid audit then confirm and publish once.
        val goodAudit = audit(thresholdResult("success", num(0.3)))
        assertTrue(goodAudit.canConfirm && goodAudit.publishable)
        assertTrue(s.recordAnalysis("u", pid, aid, "подтверждено", "FPR снижен на 75% при цели 70%.",
            "confirm", null, "Закрыть", now + 10, audit = goodAudit, reviewJson = "{\"flaws\":[\"синтетика\"]}").first.ok)
        assertEquals("confirm", s.project("u", pid)!!.attempts.single().analysisDecision)
        val confirmed = s.sharePayload("u", pid, now + 11)!!
        assertTrue(confirmed["text"]!!.contains("подтверждено"))
        assertTrue(confirmed["text"]!!.contains("FPR снижен на 75%"))
        assertTrue(confirmed["diaryContent"]!!.startsWith("подтверждено."))
        assertTrue(confirmed["initiativeReason"]!!.contains("подтверждено"))
        assertNotNull(s.markUpdateShared("u", pid, now + 11, "dsig", "isig"))
        assertNull(s.sharePayload("u", pid, now + 12))

        // Reanalysis with malformed audit replaces the old decision with open/unpublishable; never restores confirm.
        val corrected = s.recordAnalysis("u", pid, aid, "пересмотр", "коэффициент нечитаем",
            "needs_more_data", null, "Пересобрать критерий", now + 13, audit = malformedAudit,
            reviewJson = "{\"flaws\":[\"коэффициент 0,2 нечитаем\"]}")
        assertTrue(corrected.first.ok)
        assertEquals("needs_more_data", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertNull(s.sharePayload("u", pid, now + 14))
        assertFalse(s.recordAnalysis("u", pid, aid, "x", "подтверждено", "confirm", null, "close", now + 15, audit = malformedAudit).first.ok)
        assertNull(s.sharePayload("u", pid, now + 16))
        val exCorrected = s.explainPosition("u", pid)!!
        assertEquals("needs_more_data", exCorrected["lastAnalysisDecision"])
        assertEquals(false, exCorrected["lastAnalysisPublishable"])
        assertFalse((exCorrected["lastAnalysisObservation"] ?: "").toString().contains("FPR снижен на 75%"))
        s = svc(store)
        assertNull(s.sharePayload("u", pid, now + 17))

        // Honest refutation with strict numeric factor is accepted, shared as refuted, and survives reload once.
        val store2 = MemoryStore(); val s2 = svc(store2)
        s2.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, t2) = s2.createTopic("u", "Honest failure", "free_choice", "", now = now)
        val (_, p2) = s2.createProject("u", t2!!.id, "Honest threshold failure?", "m", "h", "c", "s", now = now)
        val (_, a2) = s2.startAttempt("u", p2!!.id, "step", emptyList(), 20, "python e.py", 1, 256, 20, 32, "honest-key", now = now)
        s2.recordAttemptOutcome("u", p2.id, a2!!.id, "falsified", "сырой результат", now = now)
        val negativeAudit = audit(thresholdResult("falsified", num(0.2)))
        assertFalse(negativeAudit.canConfirm); assertTrue(negativeAudit.publishable); assertEquals(false, negativeAudit.criterionPassed)
        assertTrue(s2.recordAnalysis("u", p2.id, a2.id, "критерий не выполнен", "FPR 0.0125 > 0.01; снижение 75% < 80%.",
            "close_falsified", null, "Закрыть", now + 1, audit = negativeAudit).first.ok)
        assertEquals("falsified", s2.project("u", p2.id)!!.status)
        val negPay = s2.sharePayload("u", p2.id, now + 2)!!
        assertTrue(negPay["text"]!!.contains("опровергнуто")); assertFalse(negPay["text"]!!.contains("подтверждено"))
        assertTrue(negPay["diaryContent"]!!.startsWith("опровергнуто."))
        assertTrue(negPay["initiativeReason"]!!.contains("опровергнуто"))
        s2.markUpdateShared("u", p2.id, now + 2, "dneg", "ineg")
        assertNull(s2.sharePayload("u", p2.id, now + 3))
        // Reanalysis with malformed condition reopens the project without restoring/emitting confirm.
        assertTrue(s2.recordAnalysis("u", p2.id, a2.id, "пересмотр", "порог нечитаем", "needs_more_data",
            null, "Пересобрать", now + 4, audit = malformedAudit).first.ok)
        assertEquals("active", s2.project("u", p2.id)!!.status)
        assertEquals("needs_more_data", s2.project("u", p2.id)!!.attempts.single().analysisDecision)
        assertNull(s2.sharePayload("u", p2.id, now + 5))
        assertTrue(s2.projectJournal("u", p2.id).none { it.kind == "conclusion" })
    }

    @Test fun stage24_analogous_malformed_rate_and_comparison_numbers_block() {
        val good = thresholdResult("success", num(0.3))
        assertTrue(audit(good).canConfirm)
        // Analogous variant-rate path: absent optional rate is skipped; explicitly malformed rate is not skipped.
        val validRate = withVariant(good, "alpha", "recall", num(1.0))
        assertTrue("valid declared rate remains compatible: ${audit(validRate).blockers}", audit(validRate).canConfirm)
        val validRateString = withVariant(good, "alpha", "recall", str("1.0"))
        assertTrue("numeric-string rate remains compatible: ${audit(validRateString).blockers}", audit(validRateString).canConfirm)
        // 1/80=0.0125 may be declared rounded to 0.013 as a numeric string; coinciding decimals are tolerated.
        val validRoundedRate = withVariant(good, "beta", "fpr", str("0.013"))
        assertTrue("rounded numeric-string rate remains compatible: ${audit(validRoundedRate).blockers}", audit(validRoundedRate).canConfirm)
        val badRoundedRate = audit(withVariant(good, "beta", "fpr", str("0.02")))
        assertFalse(badRoundedRate.canConfirm); assertFalse(badRoundedRate.publishable); assertNull(badRoundedRate.criterionPassed)
        assertTrue(badRoundedRate.blockers.any { it == "rate_inconsistent_with_counts:beta:fpr" })
        assertTrue(badRoundedRate.dataBlockers.isNotEmpty()); assertEquals("needs_more_data", badRoundedRate.recommendedDecision)
        val malformedRates = listOf(
            "bad" to str("bad"), "comma" to str("1,0"), "empty" to str(""), "null" to JsonNull,
            "bool" to bool(true), "array" to JsonArray(emptyList()), "nan" to str("NaN"), "inf" to str("Infinity"),
        )
        for ((label, v) in malformedRates) {
            val a = audit(withVariant(good, "alpha", "recall", v))
            assertFalse("rate $label must not confirm: ${a.blockers}", a.canConfirm)
            assertFalse("rate $label must not publish: ${a.blockers}", a.publishable)
            assertNull("rate $label criterion undecided: ${a.blockers}", a.criterionPassed)
            assertTrue("rate $label blocker: ${a.blockers}", a.blockers.any { it.startsWith("rate_invalid:alpha:recall") || it.startsWith("rate_out_of_range:alpha:recall") })
            assertTrue("rate $label data blocker: ${a.blockers}", a.dataBlockers.isNotEmpty())
            assertEquals("needs_more_data", a.recommendedDecision)
        }
        val malformedErrorRate = audit(withVariant(good, "alpha", "error_rate", str("bad")))
        assertFalse(malformedErrorRate.publishable); assertTrue(malformedErrorRate.blockers.any { it.startsWith("rate_invalid:alpha:error_rate") })
        // Analogous comparison path: malformed/ambiguous numeric comparison cannot pass silently.
        val validComparison = withComparison(good, buildJsonObject {
            put("metric", "fpr_beta"); put("baseline", 0.05); put("candidate", 0.0125); put("better", "lower")
        })
        assertTrue("valid comparison compatible: ${audit(validComparison).blockers}", audit(validComparison).canConfirm)
        for ((label, numVal) in listOf(
            "comma" to str("0,05"), "bad" to str("bad"), "null" to JsonNull, "empty" to str(""),
            "bool" to bool(true), "nan" to str("NaN"), "inf" to str("Infinity"),
        )) {
            val badComparison = withComparison(good, buildJsonObject {
                put("metric", "fpr_beta"); put("baseline", numVal); put("candidate", 0.0125); put("better", "lower")
            })
            val a = audit(badComparison)
            assertFalse("comparison $label must not confirm: ${a.blockers}", a.canConfirm)
            assertFalse("comparison $label must not publish: ${a.blockers}", a.publishable)
            assertNull("comparison $label criterion undecided: ${a.blockers}", a.criterionPassed)
            assertTrue("comparison $label blocker: ${a.blockers}", a.blockers.any { it.startsWith("comparison_incomplete") })
            assertTrue("comparison $label data blocker: ${a.blockers}", a.dataBlockers.isNotEmpty())
            assertEquals("needs_more_data", a.recommendedDecision)
        }
        // Malformed top-level metric does not silently turn into a value default; it blocks as missing.
        val malformedMetric = withMetric(good, "fpr_alpha", str("bad"))
        val am = audit(malformedMetric)
        assertFalse(am.canConfirm); assertFalse(am.publishable); assertNull(am.criterionPassed)
        assertTrue(am.blockers.any { it.startsWith("criterion_metric_missing:fpr_alpha") || it.startsWith("metric_") })
    }
}
