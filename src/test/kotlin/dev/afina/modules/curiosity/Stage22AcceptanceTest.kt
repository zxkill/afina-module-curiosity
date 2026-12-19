package dev.afina.modules.curiosity

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Section-22 acceptance: systematic source conflicts, code-grounded self-critique and reanalysis/publication integrity. */
class Stage22AcceptanceTest {
    private class MemoryStore : CuriosityStore {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        private val rows = mutableMapOf<String, String>()
        override fun load(userId: String): CuriosityState =
            rows[userId]?.let { runCatching { json.decodeFromString<CuriosityState>(it) }.getOrNull() } ?: CuriosityState()
        override fun save(userId: String, state: CuriosityState) { rows[userId] = json.encodeToString(state) }
        fun raw(userId: String): String = rows.getValue(userId)
        fun putRaw(userId: String, value: String) { rows[userId] = value }
    }

    private var now = 1_807_000_000_000L
    private fun svc(store: CuriosityStore = MemoryStore()) = CuriosityService(store, clock = { now })

    private fun obj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))
    private fun num(v: Number): JsonElement = JsonPrimitive(v)
    private fun str(v: String): JsonElement = JsonPrimitive(v)
    private fun bool(v: Boolean): JsonElement = JsonPrimitive(v)
    private fun JsonObject.putEl(k: String, v: JsonElement): JsonObject = JsonObject(toMutableMap().also { it[k] = v })
    private fun JsonObject.without(k: String): JsonObject = JsonObject(toMutableMap().also { it.remove(k) })
    private fun JsonObject.obj(k: String): JsonObject = this[k]!!.jsonObject
    private fun JsonObject.editObj(k: String, f: (JsonObject) -> JsonObject): JsonObject = putEl(k, f(obj(k)))
    private fun JsonObject.strVal(k: String): String = (this[k] as JsonPrimitive).content
    private fun JsonObject.numVal(k: String): Double = (this[k] as JsonPrimitive).doubleOrNull!!

    private fun variant(
        tp: Int = 60, fn: Int = 0, fp: Int = 0, tn: Int = 140,
        positives: Int = 60, negatives: Int = 140,
        measuredN: Int = 60, imputedN: Int = 0,
    ): JsonObject = buildJsonObject {
        put("positives", positives); put("negatives", negatives)
        put("tp", tp); put("fn", fn); put("fp", fp); put("tn", tn)
        put("latency_measured_n", measuredN); put("latency_imputed_n", imputedN)
        put("latency_imputation_rule", "measured only")
    }

    private fun baseResult(
        outcome: String = "success",
        control: JsonObject = variant(fp = 3, tn = 137),
        candidate: JsonObject = variant(fp = 0),
        metrics: JsonObject = buildJsonObject {
            put("fpr_control", 0.0214); put("fpr_candidate", 0.0)
            put("rec_candidate", 1.0); put("lat_candidate", 42.5)
        },
        criterion: JsonObject = buildJsonObject {
            put("all_of", buildJsonArray {
                add(buildJsonObject { put("metric", "fpr_candidate"); put("op", "<="); put("other_metric", "fpr_control") })
                add(buildJsonObject { put("metric", "rec_candidate"); put("op", ">="); put("value", 0.95) })
                add(buildJsonObject { put("metric", "lat_candidate"); put("op", "<="); put("value", 50) })
            })
            put("success_outcome", "success"); put("failure_outcome", "falsified")
        },
        units: JsonObject = buildJsonObject {
            put("fpr_control", "fraction"); put("fpr_candidate", "fraction")
            put("rec_candidate", "fraction"); put("lat_candidate", "ms")
        },
        definitions: JsonObject = buildJsonObject {
            put("fpr", "fp/(fp+tn)"); put("rec", "tp/(tp+fn)"); put("lat", "mean measured ms on tp")
        },
        protocol: JsonObject = buildJsonObject {
            put("feature", "spectral score"); put("label", "synthetic truth"); put("split", "fresh holdout")
            put("latency_measured_on", "tp"); put("latency_imputed_on", "fn")
            put("latency_measured_unit", "ms"); put("latency_metric_basis", "detected_only")
        },
        labelIndependence: JsonElement = bool(false),
        tradeoffs: JsonArray = JsonArray(emptyList()),
        evidenceExtra: (JsonObject) -> JsonObject = { it },
    ): JsonObject = buildJsonObject {
        put("outcome", outcome)
        put("metrics", metrics)
        put("observation", "independent synthetic case")
        put("evidence", evidenceExtra(buildJsonObject {
            put("hypothesis_check", "independent 3-part criterion")
            put("metric_definitions", definitions)
            put("units", units)
            put("measurement_protocol", protocol)
            put("variants", buildJsonObject { put("control", control); put("candidate", candidate) })
            put("criterion", criterion)
            put("comparisons", JsonArray(emptyList()))
            put("label_independence", labelIndependence)
            put("counterexamples", buildJsonArray { add(str("fresh boundary case")) })
            put("applicability", "synthetic independent check")
            put("tradeoffs", tradeoffs)
        }))
    }

    private fun audit(r: JsonObject): ExperimentAudit = ExperimentEvaluator.audit(r, "stage22", "{}")

    @Test fun stage22_evaluator_blocks_every_single_source_conflict_and_keeps_honest_controls() {
        val base = baseResult()
        val ok = audit(base)
        assertTrue("base must confirm: ${ok.blockers}", ok.canConfirm)
        assertTrue(ok.publishable); assertEquals(true, ok.criterionPassed)
        assertEquals(3.0 / 140.0, ok.verifiedMetrics["fpr_control"]!!, 1e-12)
        assertEquals(0.0, ok.verifiedMetrics["fpr_candidate"]!!, 1e-12)

        // Every variant counter participates in consistency checks; mutating one field cannot yield a verdict.
        val counterFields = listOf("tp", "fn", "fp", "tn", "positives", "negatives", "latency_measured_n", "latency_imputed_n")
        for (vName in listOf("control", "candidate")) for (field in counterFields) {
            val mutated = base.editObj("evidence") { ev ->
                ev.editObj("variants") { vars ->
                    vars.editObj(vName) { v -> v.putEl(field, num((v.numVal(field) + 1).toInt())) }
                }
            }
            for (outcome in listOf("success", "falsified")) {
                val a = audit(mutated.putEl("outcome", str(outcome)))
                assertTrue("$vName.$field/$outcome must detect conflict: ${a.blockers}", a.conflictDetected)
                assertNull("$vName.$field/$outcome criterion must be undecidable", a.criterionPassed)
                assertFalse("$vName.$field/$outcome must not confirm", a.canConfirm)
                assertFalse("$vName.$field/$outcome must not publish", a.publishable)
                assertEquals("$vName.$field/$outcome must request data", "needs_more_data", a.recommendedDecision)
            }
        }

        // Alias counters inside a variant, nested counts/latency and missed_events must agree with core counters.
        val aliasConflict = base.editObj("evidence") { it.editObj("variants") { vars ->
            vars.editObj("control") { v -> v.putEl("false_positives", num(4)) }
        } }
        val ac = audit(aliasConflict)
        assertTrue(ac.conflictDetected); assertNull(ac.criterionPassed); assertFalse(ac.publishable)
        assertTrue(ac.blockers.any { it.startsWith("counter_conflict:control:fp") })
        val aliasSame = base.editObj("evidence") { it.editObj("variants") { vars ->
            vars.editObj("control") { v -> v.putEl("false_positives", num(3)).putEl("positive_n", num(60)) }
        } }
        assertTrue("matching aliases must stay valid: ${audit(aliasSame).blockers}", audit(aliasSame).canConfirm)
        val nestedConflict = base.editObj("evidence") { it.editObj("variants") { vars ->
            vars.editObj("candidate") { v -> v.putEl("counts", buildJsonObject { put("fp", 1) }) }
        } }
        val nc = audit(nestedConflict)
        assertTrue(nc.conflictDetected); assertNull(nc.criterionPassed); assertFalse(nc.publishable)
        val latencyObjConflict = base.editObj("evidence") { it.editObj("variants") { vars ->
            vars.editObj("candidate") { v -> v.putEl("latency", buildJsonObject { put("measured_n", 59) }) }
        } }
        val lc = audit(latencyObjConflict)
        assertTrue(lc.conflictDetected); assertNull(lc.criterionPassed); assertFalse(lc.publishable)
        val missedConflict = base.editObj("evidence") { it.editObj("variants") { vars ->
            vars.editObj("candidate") { v -> v.putEl("missed_events", buildJsonObject { put("count", 2) }) }
        } }
        val mc = audit(missedConflict)
        assertTrue(mc.conflictDetected); assertNull(mc.criterionPassed); assertFalse(mc.publishable)

        // Duplicate carry counters at top level: a forged summary contradicts variant counters.
        val forgedFp = baseResult(
            control = variant(fp = 3, tn = 137), candidate = variant(fp = 70, tn = 70),
            metrics = buildJsonObject {
                put("fpr_control", 0.0214); put("fpr_candidate", 0.5)
                put("rec_candidate", 1.0); put("lat_candidate", 42.5)
                put("fp_candidate", 1); put("fp_control", 3)
                put("fpr_reduction", 1.0)
            },
        ).editObj("evidence") { ev ->
            ev.putEl("metric_definitions", buildJsonObject {
                put("fpr", "fp/(fp+tn)"); put("rec", "tp/(tp+fn)"); put("lat", "mean measured ms on tp")
                put("fpr_reduction", "(fpr_control - fpr_candidate) / fpr_control")
            }).putEl("units", buildJsonObject {
                put("fpr_control", "fraction"); put("fpr_candidate", "fraction"); put("rec_candidate", "fraction")
                put("lat_candidate", "ms"); put("fp_candidate", "count"); put("fp_control", "count"); put("fpr_reduction", "fraction")
            }).putEl("criterion", buildJsonObject {
                put("all_of", buildJsonArray {
                    add(buildJsonObject { put("metric", "fp_candidate"); put("op", "<="); put("other_metric", "fp_control") })
                    add(buildJsonObject { put("metric", "fpr_reduction"); put("op", ">="); put("value", 0.5) })
                })
                put("success_outcome", "success"); put("failure_outcome", "falsified")
            })
        }
        val ff = audit(forgedFp)
        assertTrue(ff.conflictDetected); assertNull(ff.criterionPassed); assertFalse(ff.canConfirm); assertFalse(ff.publishable)
        assertTrue(ff.blockers.any { it.startsWith("counter_inconsistent_with_variant:fp_candidate:candidate:declared=1.0,verified=70") })
        assertEquals(70.0, ff.verifiedMetrics["fp_candidate"]!!, 0.0)
        assertTrue(ff.blockers.toString(), ff.blockers.any { it.startsWith("derived_inconsistent_with_declared:fpr_reduction") || it.startsWith("derived_dependency_unverifiable:fpr_reduction") })

        // Duplicate metric alias at top level and wrong units also block.
        val dupMetric = base.putEl("metrics", base.obj("metrics").putEl("false_positive_rate_candidate", num(0.5)))
        val dm = audit(dupMetric)
        assertTrue("${dm.blockers}", dm.conflictDetected); assertNull(dm.criterionPassed); assertFalse(dm.publishable)
        val wrongCounterUnit = base.editObj("metrics") { it.putEl("fp_candidate", num(0)) }
            .editObj("evidence") { it.editObj("units") { u -> u.putEl("fp_candidate", str("fraction")) } }
        val wcu = audit(wrongCounterUnit)
        assertTrue("${wcu.blockers}", wcu.conflictDetected); assertNull(wcu.criterionPassed); assertFalse(wcu.publishable)
        assertTrue(wcu.blockers.any { it.startsWith("counter_unit_mismatch:fp_candidate") })
        val okCounter = base.editObj("metrics") { it.putEl("fp_candidate", num(0)).putEl("tp_control", num(60)) }
            .editObj("evidence") { it.editObj("units") { u -> u.putEl("fp_candidate", str("count")).putEl("tp_control", str("count")) } }
        assertTrue("matching carry counters must confirm: ${audit(okCounter).blockers}", audit(okCounter).canConfirm)

        // Direct declared rates cannot be forged or carry contradictory units, on either comparison side.
        for (side in listOf("control", "candidate")) {
            val key = "fpr_$side"
            val wrong = base.editObj("metrics") { it.putEl(key, num(if (side == "candidate") 0.2 else 0.001)) }
            val a = audit(wrong)
            assertTrue("$key conflict not detected: ${a.blockers}", a.conflictDetected)
            assertNull(a.criterionPassed); assertFalse(a.canConfirm); assertFalse(a.publishable)
            if (side == "control") {
                // Changing baseline also blocks even though criterion uses it only on the right side.
                assertTrue(a.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_control:control") })
            }
        }
        val wrongUnit = base.editObj("evidence") { ev -> ev.editObj("units") { u -> u.putEl("fpr_candidate", str("ms")) } }
        val wu = audit(wrongUnit)
        assertTrue(wu.blockers.any { it == "unit_kind_mismatch:fpr_candidate:ms" })
        assertNull(wu.criterionPassed); assertFalse(wu.publishable)
        val genericUnitConflict = base.editObj("evidence") { ev -> ev.editObj("units") { u -> u.putEl("fpr", str("ms")) } }
        val gu = audit(genericUnitConflict)
        assertTrue(gu.conflictDetected); assertNull(gu.criterionPassed); assertFalse(gu.publishable)

        // Conflicting metric definition formulas/constants are traced; correct formulas still verify.
        val badDef = base.editObj("evidence") { ev -> ev.editObj("metric_definitions") { d -> d.putEl("fpr", str("tp/(tp+fn)")) } }
        val bd = audit(badDef)
        assertTrue("${bd.blockers}", bd.conflictDetected); assertNull(bd.criterionPassed); assertFalse(bd.publishable)
        assertTrue(bd.blockers.any { it.startsWith("metric_definition_inconsistent_with_counts:fpr_control") })
        val constDef = base.editObj("evidence") { ev -> ev.editObj("metric_definitions") { d -> d.putEl("lat", str("0.0")) } }
        val cd = audit(constDef)
        assertTrue(cd.conflictDetected); assertNull(cd.criterionPassed); assertFalse(cd.publishable)
        val correctDefs = base.editObj("evidence") { ev -> ev.editObj("metric_definitions") { d ->
            d.putEl("fpr", str("fp / (fp + tn)")).putEl("rec", str("tp/(tp+fn)"))
        } }
        assertTrue("parseable correct definitions must pass: ${audit(correctDefs).blockers}", audit(correctDefs).canConfirm)

        // Derived metric with a conflicting base cannot confirm or refute; honest reduction passes.
        val derivedBase = baseResult(
            metrics = buildJsonObject {
                put("fpr_control", 0.0214); put("fpr_candidate", 0.0)
                put("rec_candidate", 1.0); put("lat_candidate", 42.5); put("fpr_reduction", 1.0)
            },
        ).editObj("evidence") { ev ->
            ev.editObj("metric_definitions") { d -> d.putEl("fpr_reduction", str("(fpr_control - fpr_candidate) / fpr_control")) }
                .editObj("units") { u -> u.putEl("fpr_reduction", str("fraction")) }
                .editObj("criterion") { c -> c.putEl("all_of", buildJsonArray {
                    add(buildJsonObject { put("metric", "fpr_candidate"); put("op", "<="); put("other_metric", "fpr_control") })
                    add(buildJsonObject { put("metric", "fpr_reduction"); put("op", ">="); put("value", 0.5) })
                    add(buildJsonObject { put("metric", "rec_candidate"); put("op", ">="); put("value", 0.95) })
                }) }
        }
        assertTrue(audit(derivedBase).canConfirm)
        val derivedTampered = derivedBase.editObj("evidence") { ev -> ev.editObj("variants") { vars ->
            vars.editObj("candidate") { v -> v.putEl("fp", num(70)).putEl("tn", num(70)) }
        } }
        val dt = audit(derivedTampered)
        assertTrue(dt.conflictDetected); assertNull(dt.criterionPassed); assertFalse(dt.publishable)
        assertTrue(dt.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_candidate") })
        assertTrue(dt.blockers.any { it.startsWith("derived_dependency_unverifiable:fpr_reduction") })

        // Outcome contradiction and declared tradeoff/regression remain honest negatives or blocked, never confirm.
        val stricterCrit = base.editObj("evidence") { ev -> ev.editObj("criterion") { c ->
            c.putEl("all_of", JsonArray((c["all_of"] as JsonArray).mapIndexed { idx, el ->
                if (idx == 1) buildJsonObject {
                    put("metric", "rec_candidate"); put("op", ">="); put("value", 1.01)
                } else el
            }))
        } }
        val oc = audit(stricterCrit)
        assertFalse(oc.canConfirm); assertFalse(oc.publishable); assertNull(oc.criterionPassed)
        assertTrue(oc.blockers.any { it == "outcome_contradicts_criterion" })
        val honestNegative = baseResult(
            outcome = "falsified",
            control = variant(fp = 3, tn = 137), candidate = variant(fp = 6, tn = 134),
            metrics = buildJsonObject {
                put("fpr_control", 0.0214); put("fpr_candidate", 6.0 / 140.0)
                put("rec_candidate", 1.0); put("lat_candidate", 42.5)
            },
        )
        val hn = audit(honestNegative)
        assertFalse(hn.canConfirm); assertEquals(false, hn.criterionPassed); assertTrue(hn.publishable)
        assertTrue(hn.dataBlockers.isEmpty()); assertFalse(hn.conflictDetected)
        assertEquals("revise_hypothesis", hn.recommendedDecision)
        // Justified rounding accepted; unjustified rounding is a conflict.
        val roundingVariants = buildJsonObject {
            put("control", buildJsonObject {
                put("positives", 10); put("negatives", 7); put("tp", 10); put("fn", 0); put("fp", 1); put("tn", 6)
                put("latency_measured_n", 10); put("latency_imputed_n", 0); put("latency_imputation_rule", "measured only")
            })
            put("candidate", buildJsonObject {
                put("positives", 10); put("negatives", 7); put("tp", 10); put("fn", 0); put("fp", 0); put("tn", 7)
                put("latency_measured_n", 10); put("latency_imputed_n", 0); put("latency_imputation_rule", "measured only")
            })
        }
        val roundingBase = baseResult(
            metrics = buildJsonObject {
                put("fpr_control", 0.143); put("fpr_candidate", 0.0)
                put("rec_candidate", 1.0); put("lat_candidate", 25.0)
            },
        ).editObj("evidence") { ev ->
            ev.putEl("variants", roundingVariants)
                .putEl("units", buildJsonObject {
                    put("fpr_control", "fraction"); put("fpr_candidate", "fraction")
                    put("rec_candidate", "fraction"); put("lat_candidate", "ms")
                })
                .putEl("criterion", buildJsonObject {
                    put("all_of", buildJsonArray {
                        add(buildJsonObject { put("metric", "fpr_candidate"); put("op", "<="); put("other_metric", "fpr_control") })
                        add(buildJsonObject { put("metric", "rec_candidate"); put("op", ">="); put("value", 0.9) })
                        add(buildJsonObject { put("metric", "lat_candidate"); put("op", "<="); put("value", 50) })
                    })
                    put("success_outcome", "success"); put("failure_outcome", "falsified")
                })
        }
        assertTrue("justified rounding 1/7≈0.143 must pass: ${audit(roundingBase).blockers}", audit(roundingBase).canConfirm)
        val badRounding = roundingBase.editObj("metrics") { it.putEl("fpr_control", num(0.15)) }
        val br = audit(badRounding)
        assertTrue(br.conflictDetected); assertNull(br.criterionPassed); assertFalse(br.publishable)
        assertTrue(br.blockers.any { it.startsWith("metric_inconsistent_with_counts:fpr_control:control") })
    }

    @Test fun stage22_scope_enforcement_is_code_grounded_and_preserves_verified_part() {
        val result = baseResult(
            outcome = "falsified",
            candidate = buildJsonObject {
                put("positives", 60); put("negatives", 140); put("tp", 30); put("fn", 30); put("fp", 0); put("tn", 140)
                put("latency_measured_n", 30); put("latency_imputed_n", 30); put("latency_imputation_rule", "measured only")
            },
            metrics = buildJsonObject {
                put("fpr_control", 0.0214); put("fpr_candidate", 0.0)
                put("rec_candidate", 0.5); put("lat_candidate", 42.5)
            },
        )
        val a = audit(result)
        assertTrue("${a.blockers}", a.countVerifiedFailures.isNotEmpty())
        assertEquals(false, a.criterionPassed)
        assertTrue(a.publishable)

        val verified = "rec_candidate=30/60=0.5 < 0.95; порог не подтверждён"
        val base = ExperimentAnalysis(
            outcomeReview = "recall failed", observation = "recall 0.5 < 0.95",
            decision = "close_falsified", newHypothesis = "", nextStep = "measure again",
            nextExperimentIdea = "", hypothesisVerdict = "refuted", methodFit = "partial",
            measurementSource = "assigned", timeOrigin = "synthetic_random", labelDependency = "label_to_feature",
            codeEvidence = listOf("s = 0.9 if y else 0.0", "t = r.expovariate(0.05)"),
            verifiedPart = verified,
        )
        val bounded = AthenaAgent.enforceAnalysisScope(base, a)
        assertEquals("close_falsified", bounded.decision)
        assertEquals("partial", bounded.methodFit)
        assertEquals("assigned", bounded.measurementSource)
        assertEquals("synthetic_random", bounded.timeOrigin)
        assertEquals("label_to_feature", bounded.labelDependency)
        assertEquals("refuted", bounded.hypothesisVerdict)
        assertEquals(verified, bounded.verifiedPart)

        val mismatch = AthenaAgent.enforceAnalysisScope(base.copy(methodFit = "mismatch"), a)
        assertEquals("needs_more_data", mismatch.decision)
        assertEquals("inconclusive", mismatch.hypothesisVerdict)
        assertEquals("", mismatch.newHypothesis)
        assertEquals(verified, mismatch.verifiedPart)
        val independentLabel = AthenaAgent.enforceAnalysisScope(base.copy(labelDependency = "independent", methodFit = "direct"), a)
        assertEquals("needs_more_data", independentLabel.decision)
        assertEquals("partial", independentLabel.methodFit)
        assertEquals(verified, independentLabel.verifiedPart)
        val blankVerified = AthenaAgent.enforceAnalysisScope(base.copy(verifiedPart = " "), a)
        assertEquals("needs_more_data", blankVerified.decision)
        val reverseLabel = AthenaAgent.enforceAnalysisScope(base.copy(labelDependency = "feature_to_label", verifiedPart = verified), a)
        assertEquals("needs_more_data", reverseLabel.decision)

        val confirm = base.copy(
            decision = "confirm", hypothesisVerdict = "supported", methodFit = "direct",
            measurementSource = "measured", timeOrigin = "synthetic_formula", labelDependency = "label_to_feature",
        )
        val assignedConfirm = AthenaAgent.enforceAnalysisScope(confirm, null)
        assertEquals("needs_more_data", assignedConfirm.decision)
        assertEquals("assigned", assignedConfirm.measurementSource)
        assertEquals("inconclusive", assignedConfirm.hypothesisVerdict)
        val measuredConfirm = AthenaAgent.enforceAnalysisScope(
            confirm.copy(timeOrigin = "measured", measurementSource = "measured"), null
        )
        assertEquals("confirm", measuredConfirm.decision)
        assertEquals("supported", measuredConfirm.hypothesisVerdict)
        val missingOrigin = AthenaAgent.enforceAnalysisScope(
            base.copy(decision = "revise_hypothesis", newHypothesis = "n", timeOrigin = "missing", measurementSource = "measured"), null
        )
        assertEquals("needs_more_data", missingOrigin.decision)
        assertEquals("unclear", missingOrigin.measurementSource)
        assertEquals("", missingOrigin.newHypothesis)
        val normalized = AthenaAgent.enforceAnalysisScope(
            base.copy(timeOrigin = "random_before_threshold", labelDependency = "label->feature", measurementSource = "измерено"),
            a,
        )
        assertEquals("synthetic_random", normalized.timeOrigin)
        assertEquals("label_to_feature", normalized.labelDependency)
        assertEquals("assigned", normalized.measurementSource)
        assertTrue(normalized.verifiedPart.contains("0.5"))

        // Exact code/result are sent to the model (no silent truncation of realistic programs/results).
        val codeMarker = "z = 12345  # CODE_TAIL_MARKER"
        val resultMarker = "\"RESULT_TAIL_MARKER\": true"
        val auditMarker = "AUDIT_TAIL_MARKER"
        val code = "#" + "a".repeat(7000) + "\n" + codeMarker
        val res = "{\"pad\":\"" + "b".repeat(5200) + "\"," + resultMarker + "}"
        val prompt = AthenaAgent.buildExperimentAnalysisPrompt(
            "Q", "H", "C", "P", "M", code, "{}", res, "metrics=" + "c".repeat(3400) + auditMarker
        )
        assertTrue(prompt.user.contains(codeMarker))
        assertTrue(prompt.user.contains(resultMarker))
        assertTrue(prompt.user.contains(auditMarker))
        assertTrue(prompt.user.contains("time_origin"))
        assertTrue(prompt.user.contains("code_evidence"))
        assertTrue(prompt.user.contains("verified_part"))
        assertTrue(prompt.user.contains("Общий генератор случайных чисел"))
    }

    @Test fun stage22_reanalysis_rolls_back_stale_conclusions_and_legacy_records_stay_silent() {
        val store = MemoryStore()
        var s = svc(store)
        s.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, topic) = s.createTopic("u", "Пересмотр решений", "free_choice", "", now = now)
        val (_, project) = s.createProject("u", topic!!.id, "Можно ли доверять пересмотру?", "m",
            "исходная гипотеза", "критерий", "стоп", now = now)
        val pid = project!!.id
        val (_, att) = s.startAttempt("u", pid, "сырой опыт", emptyList(), 20, "python exp.py", 1, 256, 20, 32, "re-key", now = now)
        val aid = att!!.id
        assertTrue(s.recordAttemptOutcome("u", pid, aid, "success", "Гипотеза подтверждена, опровергнута", now = now).ok)

        val goodConfirm = audit(baseResult())
        assertTrue(goodConfirm.canConfirm && goodConfirm.publishable)
        val badConflict = audit(baseResult().editObj("metrics") { it.putEl("fpr_candidate", num(0.25)) })
        assertTrue(badConflict.conflictDetected && !badConflict.publishable && badConflict.criterionPassed == null)

        // Pre-analysis raw record stays silent and explain hides the conclusion-laden raw observation.
        assertNull(s.sharePayload("u", pid, now + 1))
        val rawExplain = s.explainPosition("u", pid)!!
        assertEquals("", rawExplain["lastAnalysisDecision"])
        assertEquals(false, rawExplain["lastAnalysisPublishable"])
        @Suppress("UNCHECKED_CAST")
        val rawAttempt = (rawExplain["attempts"] as List<*>).single() as Map<String, Any?>
        assertEquals("Сырой результат ожидает проверенного анализа Афины.", rawAttempt["observation"])
        assertFalse(rawExplain.toString().contains("подтверждена"))
        assertTrue(s.projectJournal("u", pid).none { it.kind == "hypothesis_changed" || it.kind == "analysis" })

        // Forged confirm is rejected early; repeated share/reload cannot restore any conclusion.
        val rejected = s.recordAnalysis("u", pid, aid, "review", "заявлено подтверждение", "confirm", null, "закрыть",
            now + 2, audit = badConflict)
        assertFalse(rejected.first.ok); assertEquals("confirm_not_supported", rejected.first.errorCode)
        assertNull(s.sharePayload("u", pid, now + 3))
        s = svc(store)
        assertNull(s.sharePayload("u", pid, now + 4))
        assertEquals("", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", s.project("u", pid)!!.hypothesis)

        // Contradictory revise/close decisions are coerced to open needs_more_data without changing hypothesis/closing.
        val conflictRevise = s.recordAnalysis("u", pid, aid, "conflict", "опровергнуто по противоречивым данным",
            "revise_hypothesis", "неверная гипотеза", "шаг", now + 5, audit = badConflict,
            reviewJson = "{\"flaws\":[\"конфликт\"]}")
        assertTrue(conflictRevise.first.ok)
        assertEquals("needs_more_data", s.project("u", pid)!!.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", s.project("u", pid)!!.hypothesis)
        assertEquals(1, s.project("u", pid)!!.hypothesisVersion)
        assertNull(s.sharePayload("u", pid, now + 6))
        val conflictExplain = s.explainPosition("u", pid)!!
        assertEquals("", conflictExplain["lastAnalysisDecision"])
        assertEquals(true, conflictExplain["lastAnalysisUnverified"])
        assertEquals(false, conflictExplain["lastAnalysisPublishable"])
        assertTrue(s.projectJournal("u", pid).none { it.kind == "analysis" || it.text.contains("опровергнуто") })
        assertNull(s.journalDigest("u", topic.id, now + 7))

        val conflictClose = s.recordAnalysis("u", pid, aid, "conflict", "закрыть по противоречивым данным",
            "close_inconclusive", null, "шаг", now + 8, audit = badConflict)
        assertTrue(conflictClose.first.ok)
        assertEquals("active", s.project("u", pid)!!.status)
        assertEquals("needs_more_data", s.project("u", pid)!!.attempts.single().analysisDecision)

        // Honest partial revision is applied, stored and shared once with verified part + limitations.
        val honestReviseAudit = audit(baseResult(
            outcome = "falsified",
            control = variant(fp = 3, tn = 137), candidate = variant(fp = 6, tn = 134),
            metrics = buildJsonObject {
                put("fpr_control", 0.0214); put("fpr_candidate", 6.0 / 140.0)
                put("rec_candidate", 1.0); put("lat_candidate", 42.5)
            },
        ))
        val reviewJson = """{"decision":"revise_hypothesis","verifiedPart":"recall=1.0 подтверждён по счётчикам","flaws":["задержка только по tp"],"timeOrigin":"synthetic_formula","labelDependency":"label_to_feature","measurementSource":"assigned"}"""
        val revised = s.recordAnalysis("u", pid, aid, "критерий FPR не выполнен",
            "FPR кандидата 0.0429 выше контроля 0.0214; критерий не выполнен.", "revise_hypothesis",
            "новая проверенная гипотеза", "Проверить на новых данных", now + 9,
            audit = honestReviseAudit, reviewJson = reviewJson)
        assertTrue(revised.first.ok)
        var p = s.project("u", pid)!!
        assertEquals("revise_hypothesis", p.attempts.single().analysisDecision)
        assertEquals(2, p.hypothesisVersion)
        assertEquals("новая проверенная гипотеза", p.hypothesis)
        val payload = s.sharePayload("u", pid, now + 10)
        assertNotNull(payload)
        assertTrue(payload!!["text"]!!.contains("Ограничения: задержка только по tp"))
        assertTrue(payload["text"]!!.contains("Проверено: recall=1.0 подтверждён по счётчикам"))
        assertTrue(payload["text"]!!.contains("Методика: время=synthetic_formula (формула, не измерено); метки=label_to_feature; источник=assigned."))
        assertTrue(payload["diaryContent"]!!.startsWith("гипотеза пересмотрена по результату проверки."))
        assertTrue(payload["diaryContent"]!!.contains("[методика: время=synthetic_formula, метки=label_to_feature, источник=assigned]"))
        assertTrue(payload["diaryContent"]!!.contains("Проверено: recall=1.0 подтверждён по счётчикам"))
        assertTrue(payload["initiativeReason"]!!.contains("Ограничения: задержка только по tp"))
        assertTrue(payload["initiativeReason"]!!.contains("[методика: время=synthetic_formula, метки=label_to_feature, источник=assigned]"))
        assertTrue(s.projectJournal("u", pid).any { it.kind == "analysis" && it.text.contains("Методика: время=synthetic_formula, метки=label_to_feature, источник=assigned.") })
        assertNotNull(s.markUpdateShared("u", pid, now + 10))
        assertNull(s.sharePayload("u", pid, now + 11))
        val exRevise = s.explainPosition("u", pid)!!
        assertEquals("revise_hypothesis", exRevise["lastAnalysisDecision"])
        assertEquals("recall=1.0 подтверждён по счётчикам", exRevise["lastAnalysisVerifiedPart"])
        assertEquals("synthetic_formula", exRevise["lastAnalysisTimeOrigin"])
        assertEquals("label_to_feature", exRevise["lastAnalysisLabelDependency"])
        assertEquals("assigned", exRevise["lastAnalysisMeasurementSource"])
        assertTrue(s.projectJournal("u", pid).any { it.kind == "hypothesis_changed" })

        // Correcting that old decision back to open/contradictory rolls back the hypothesis revision,
        // drops stale conclusion journal entries and blocks publication even after lastShared reset.
        val corrected = s.recordAnalysis("u", pid, aid, "пересмотр", "данные противоречивы", "needs_more_data",
            "не должна примениться", "Пересобрать данные", now + 12, audit = badConflict,
            reviewJson = "{\"flaws\":[\"противоречие счётчиков\"]}")
        assertTrue(corrected.first.ok)
        p = s.project("u", pid)!!
        assertEquals("needs_more_data", p.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", p.hypothesis)
        assertEquals(1, p.hypothesisVersion)
        assertEquals(1, p.revisions.single { it.status == "active" }.version)
        assertTrue(p.revisions.any { it.version == 2 && it.status == "superseded" })
        assertTrue(s.projectJournal("u", pid).none { it.kind == "hypothesis_changed" || it.kind == "analysis" })
        assertNull(s.sharePayload("u", pid, now + 13))
        val exCorrected = s.explainPosition("u", pid)!!
        assertEquals("", exCorrected["lastAnalysisDecision"])
        assertEquals(true, exCorrected["lastAnalysisUnverified"])
        assertEquals("исходная гипотеза", exCorrected["currentHypothesis"])
        @Suppress("UNCHECKED_CAST")
        val correctedAttempt = (exCorrected["attempts"] as List<*>).single() as Map<String, Any?>
        assertEquals("Сырой результат ожидает проверенного анализа Афины.", correctedAttempt["observation"])
        @Suppress("UNCHECKED_CAST")
        val activeRev = (exCorrected["revisions"] as List<*>).map { it as Map<String, Any?> }.single { it["status"] == "active" }
        assertEquals("исходная гипотеза", activeRev["hypothesis"])

        // Honest confirmation shares as confirmed, then honest refutation replaces it and shares once.
        val confirmed = s.recordAnalysis("u", pid, aid, "ok", "FPR и recall подтверждены.", "confirm", null, "Закрыть",
            now + 14, audit = goodConfirm, reviewJson = "{\"flaws\":[\"синтетика\"]}")
        assertTrue(confirmed.first.ok)
        val confirmPayload = s.sharePayload("u", pid, now + 15)!!
        assertTrue(confirmPayload["text"]!!.contains("подтверждено"))
        assertTrue(confirmPayload["diaryContent"]!!.startsWith("подтверждено."))
        assertNotNull(s.markUpdateShared("u", pid, now + 15))
        assertNull(s.sharePayload("u", pid, now + 16))

        val negative = s.recordAnalysis("u", pid, aid, "fail", "FPR кандидата 0.0429 выше контроля 0.0214; критерий не выполнен.",
            "close_falsified", null, "Закрыть как опровергнутое", now + 17, audit = honestReviseAudit,
            reviewJson = "{\"verifiedPart\":\"recall=1.0\",\"flaws\":[\"один seed\"]}")
        assertTrue(negative.first.ok)
        p = s.project("u", pid)!!
        assertEquals("close_falsified", p.attempts.single().analysisDecision)
        assertEquals("falsified", p.status)
        val negPayload = s.sharePayload("u", pid, now + 18)!!
        assertTrue(negPayload["text"]!!.contains("опровергнуто"))
        assertFalse(negPayload["text"]!!.contains("подтверждено"))
        assertTrue(negPayload["diaryContent"]!!.startsWith("опровергнуто."))
        assertNotNull(s.markUpdateShared("u", pid, now + 18))
        assertNull(s.sharePayload("u", pid, now + 19))

        // Reanalysis to honest open data reopens the project, removes conclusion entries and shares only the caveat.
        val openAudit = audit(baseResult(
            outcome = "falsified",
            control = variant(fp = 60, tn = 60, negatives = 120, measuredN = 60),
            candidate = variant(fp = 70, tn = 50, negatives = 120, measuredN = 60),
            metrics = buildJsonObject {
                put("fpr_control", 0.5); put("fpr_candidate", 70.0 / 120.0)
                put("rec_candidate", 1.0); put("lat_candidate", 42.5)
            },
        ))
        assertTrue(openAudit.publishable && openAudit.dataBlockers.isEmpty())
        val open = s.recordAnalysis("u", pid, aid, "open", "Данных недостаточно для вывода по вопросу; вопрос остаётся открытым.",
            "needs_more_data", "не должна примениться", "Собрать больше данных", now + 20, audit = openAudit,
            reviewJson = "{\"verifiedPart\":\"критерий FPR не выполнен\",\"flaws\":[\"нет повторов\"]}")
        assertTrue(open.first.ok)
        p = s.project("u", pid)!!
        assertEquals("active", p.status)
        assertEquals("needs_more_data", p.attempts.single().analysisDecision)
        assertEquals("исходная гипотеза", p.hypothesis)
        assertTrue(s.projectJournal("u", pid).none { it.kind == "conclusion" })
        val openPayload = s.sharePayload("u", pid, now + 21)!!
        assertTrue(openPayload["text"]!!.contains("недостаточно оснований"))
        assertFalse(openPayload["text"]!!.contains("опровергнуто"))
        assertTrue(openPayload["diaryContent"]!!.startsWith("недостаточно оснований для вывода по исходному вопросу."))
        assertTrue(openPayload["text"]!!.contains("Проверено: критерий FPR не выполнен"))
        assertTrue(openPayload["text"]!!.contains("Ограничения: нет повторов"))
        assertNotNull(s.markUpdateShared("u", pid, now + 21))
        assertNull(s.sharePayload("u", pid, now + 22))

        // Legacy schema-2 audit becomes non-displayable/silent after reload/reanalysis boundary.
        val legacy = store.raw("u").replace("\\\"audit_schema\\\":3,", "")
        assertTrue(legacy.length < store.raw("u").length)
        store.putRaw("u", legacy)
        val reopened = svc(store)
        assertNull(reopened.sharePayload("u", pid, now + 23))
        assertNull(reopened.journalDigest("u", topic.id, now + 23))
        val legacyExplain = reopened.explainPosition("u", pid)!!
        assertEquals("", legacyExplain["lastAnalysisDecision"])
        assertEquals(true, legacyExplain["lastAnalysisUnverified"])
        assertEquals(false, legacyExplain["lastAnalysisPublishable"])
        assertTrue(reopened.projectJournal("u", pid).none { it.kind == "analysis" || it.kind == "conclusion" })

        // Conflicting close_falsified is rejected too and cannot restore a verdict.
        val store2 = MemoryStore(); val s2 = svc(store2)
        s2.configureLab("u", researchEnabled = true, executorConnected = true, allowedCpu = 2, allowedMemoryMb = 512,
            allowedTimeoutSec = 60, allowedDiskMb = 128, budgetUnits = 100, now = now)
        val (_, t2) = s2.createTopic("u", "Опровержение", "free_choice", "", now = now)
        val (_, p2) = s2.createProject("u", t2!!.id, "Можно ли опровергать по конфликту?", "m", "h", "c", "s", now = now)
        val (_, a2) = s2.startAttempt("u", p2!!.id, "шаг", emptyList(), 20, "python e.py", 1, 256, 20, 32, "cf-key", now = now)
        s2.recordAttemptOutcome("u", p2.id, a2!!.id, "falsified", "сырой результат", now = now)
        val badClose = s2.recordAnalysis("u", p2.id, a2.id, "x", "опровергнуто", "close_falsified", null, "закрыть",
            now + 1, audit = badConflict)
        assertFalse(badClose.first.ok); assertEquals("falsification_not_supported", badClose.first.errorCode)
        assertEquals("active", s2.project("u", p2.id)!!.status)
        assertNull(s2.sharePayload("u", p2.id, now + 2))
        val legacyBad = s2.recordAnalysis("u", p2.id, a2.id, "x", "противоречиво", "revise_hypothesis", "плохая",
            "шаг", now + 3, audit = badConflict)
        assertTrue(legacyBad.first.ok)
        assertEquals("needs_more_data", s2.project("u", p2.id)!!.attempts.single().analysisDecision)
        assertEquals("h", s2.project("u", p2.id)!!.hypothesis)
    }
}
