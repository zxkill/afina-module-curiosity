# -*- coding: utf-8 -*-
"""Fresh hidden section-22 cases with independent expectation/recalculation, distinct names/values."""
import copy, json, pathlib

REV = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\review22")

def variant(tp, fn, fp, tn, pos, neg, lm=None, li=None):
    return {
        "positives": pos, "negatives": neg, "tp": tp, "fn": fn, "fp": fp, "tn": tn,
        "latency_measured_n": tp if lm is None else lm,
        "latency_imputed_n": fn if li is None else li,
        "latency_imputation_rule": "measured tp only",
    }

def base(kind="positive"):
    if kind == "positive":
        alpha = variant(50, 0, 4, 76, 50, 80)
        beta = variant(50, 0, 1, 79, 50, 80)
        outcome = "success"
        metrics = {"fpr_alpha": 0.05, "fpr_beta": 0.0125, "recall_beta": 1.0, "lat_beta": 27.5}
        criterion = {
            "all_of": [
                {"metric": "fpr_beta", "op": "<=", "other_metric": "fpr_alpha", "factor": 0.85, "offset": 0.0},
                {"metric": "recall_beta", "op": ">=", "value": 0.90},
                {"metric": "lat_beta", "op": "<=", "value": 40.0},
            ],
            "success_outcome": "success", "failure_outcome": "falsified",
        }
    else:
        alpha = variant(50, 0, 4, 76, 50, 80)
        beta = variant(40, 10, 2, 78, 50, 80)
        outcome = "falsified"
        metrics = {"fpr_alpha": 0.05, "fpr_beta": 0.025, "recall_beta": 0.8, "lat_beta": 30.0}
        criterion = {
            "all_of": [
                {"metric": "fpr_beta", "op": "<=", "other_metric": "fpr_alpha", "factor": 0.85, "offset": 0.0},
                {"metric": "recall_beta", "op": ">=", "value": 0.90},
                {"metric": "lat_beta", "op": "<=", "value": 40.0},
            ],
            "success_outcome": "success", "failure_outcome": "falsified",
        }
    return {
        "outcome": outcome,
        "metrics": metrics,
        "observation": "fresh hidden independent case",
        "evidence": {
            "hypothesis_check": "predeclared three-part criterion checked from raw counters",
            "metric_definitions": {
                "fpr": "fp/(fp+tn)", "rec": "tp/(tp+fn)", "lat": "mean measured ms on tp",
            },
            "units": {
                "fpr_alpha": "fraction", "fpr_beta": "fraction",
                "recall_beta": "fraction", "lat_beta": "ms",
            },
            "measurement_protocol": {
                "feature": "filtered score", "label": "synthetic ground truth", "split": "fresh hidden holdout",
                "latency_measured_on": "tp", "latency_imputed_on": "fn",
                "latency_measured_unit": "ms", "latency_metric_basis": "detected_only",
            },
            "variants": {"alpha": alpha, "beta": beta},
            "criterion": criterion,
            "comparisons": [],
            "label_independence": False,
            "counterexamples": ["exact zero-fp boundary", "all-missed latency accounting"],
            "applicability": "synthetic hidden stream only",
            "tradeoffs": [],
        },
    }

def deep(r):
    return copy.deepcopy(r)

cases = {}
def add(cid, r, exp, **extra):
    o = {"result": r, "expect": exp}
    o.update(extra)
    cases[cid] = o

pos = base("positive")
neg = base("negative")

# Independent expected values (Python arithmetic from primary counters)
fpr_alpha = 4 / 80
fpr_beta = 1 / 80
fpr_beta_neg = 2 / 80
rec_beta_neg = 40 / 50
fpr_gain = (fpr_alpha - fpr_beta) / fpr_alpha

add("valid_positive", pos, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True, "verified": {"fpr_alpha": fpr_alpha, "fpr_beta": fpr_beta, "recall_beta": 1.0},
})
# justified rounding: 1/7 displayed as 0.143
rounded = base("positive")
rounded["evidence"]["variants"]["alpha"] = variant(10, 0, 1, 6, 10, 7)
rounded["evidence"]["variants"]["beta"] = variant(10, 0, 0, 7, 10, 7)
rounded["metrics"].update({"fpr_alpha": 0.143, "fpr_beta": 0.0, "recall_beta": 1.0, "lat_beta": 25.0})
rounded["evidence"]["criterion"]["all_of"][1]["value"] = 0.95
add("valid_rounded", rounded, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True, "verified": {"fpr_alpha": 1 / 7, "fpr_beta": 0.0},
})
# derived metric honest true
dpos = deep(pos)
dpos["metrics"]["fpr_gain"] = 0.75
dpos["evidence"]["metric_definitions"]["fpr_gain"] = "(fpr_alpha - fpr_beta) / fpr_alpha"
dpos["evidence"]["metric_definitions"]["gain_alias"] = "fpr_alpha"
dpos["evidence"]["units"]["fpr_gain"] = "fraction"
dpos["evidence"]["criterion"]["all_of"].append({"metric": "fpr_gain", "op": ">=", "value": 0.7})
add("valid_derived", dpos, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True, "verified": {"fpr_gain": fpr_gain},
})
# honest falsified (criterion false, outcome falsified, publishable)
add("honest_falsified", neg, {
    "canConfirm": False, "publishable": True, "criterionPassed": False, "recommendedDecision": "revise_hypothesis",
    "dataBlockersEmpty": True, "verified": {"fpr_beta": fpr_beta_neg, "recall_beta": rec_beta_neg},
})
neg_tr = deep(neg); neg_tr["evidence"]["tradeoffs"] = ["recall drops when fpr falls"]
add("honest_tradeoff", neg_tr, {
    "canConfirm": False, "publishable": True, "criterionPassed": False, "recommendedDecision": "revise_hypothesis",
    "dataBlockersEmpty": True,
})
# allowed external metric definitions with equivalent formulas must stay valid
valid_defs = deep(pos)
valid_defs["evidence"]["metric_definitions"]["fpr"] = "1 - specificity"
valid_defs["evidence"]["metric_definitions"]["rec"] = "tp / positives"
add("valid_equivalent_definitions", valid_defs, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True,
})

# --- single-field conflicts ---
c = deep(pos); c["metrics"]["fp_beta"] = 0; c["metrics"]["fp_alpha"] = 4
c["evidence"]["units"]["fp_beta"] = "count"; c["evidence"]["units"]["fp_alpha"] = "count"
add("conflict_top_counter_candidate", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "verified": {"fp_beta": 1.0},
    "blockerContains": ["counter_inconsistent_with_variant:fp_beta:beta"],
})
c = deep(pos); c["metrics"]["fp_alpha"] = 0; c["metrics"]["fp_beta"] = 1
c["evidence"]["units"]["fp_alpha"] = "count"; c["evidence"]["units"]["fp_beta"] = "count"
add("conflict_top_counter_baseline", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "verified": {"fp_alpha": 4.0},
    "blockerContains": ["counter_inconsistent_with_variant:fp_alpha:alpha"],
})
c = deep(pos); c["metrics"]["fp_beta"] = 1; c["evidence"]["units"]["fp_beta"] = "fraction"
add("conflict_counter_wrong_unit", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["counter_unit_mismatch:fp_beta"],
})
c = deep(pos); c["evidence"]["variants"]["beta"]["false_positives"] = 3
add("conflict_variant_alias", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["counter_conflict:beta:fp"],
})
c = deep(pos); c["evidence"]["variants"]["alpha"]["counts"] = {"fp": 5}
add("conflict_nested_counts", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["counter_conflict:alpha:fp"],
})
c = deep(pos); c["metrics"]["fpr_beta"] = 0.5
add("conflict_metric_rate_candidate", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "verified": {"fpr_beta": fpr_beta},
    "blockerContains": ["metric_inconsistent_with_counts:fpr_beta:beta"],
})
c = deep(pos); c["metrics"]["fpr_alpha"] = 0.01
add("conflict_metric_rate_baseline", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "verified": {"fpr_alpha": fpr_alpha},
    "blockerContains": ["metric_inconsistent_with_counts:fpr_alpha:alpha"],
})
c = deep(pos); c["metrics"]["false_positive_rate_beta"] = 0.5
add("conflict_metric_alias", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["metric_inconsistent_with_counts:false_positive_rate_beta"],
})
c = deep(pos); c["evidence"]["units"]["fpr"] = "ms"
add("conflict_unit_generic", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["unit_conflict:"],
})
c = deep(dpos); c["evidence"]["variants"]["beta"]["fp"] = 30; c["evidence"]["variants"]["beta"]["tn"] = 50
add("conflict_derived_base", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True,
    "blockerContains": ["metric_inconsistent_with_counts:fpr_beta:beta", "derived_dependency_unverifiable:fpr_gain"],
})
c = deep(dpos); c["metrics"]["fpr_gain"] = 0.99
add("conflict_derived_declared", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "verified": {"fpr_gain": fpr_gain},
    "blockerContains": ["derived_inconsistent_with_declared:fpr_gain"],
})
c = deep(pos); c["evidence"]["metric_definitions"]["fpr"] = "tp/(tp+fn)"
add("conflict_definition_formula", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["metric_definition_inconsistent_with_counts:fpr_alpha:fpr"],
})
c = deep(pos); c["evidence"]["metric_definitions"]["lat"] = "0"
add("conflict_definition_constant", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["metric_definition_inconsistent_with_value:lat_beta:lat"],
})
c = deep(pos); c["evidence"]["metric_definitions"]["lat"] = "t_detect - t_event"
add("valid_symbolic_latency_definition", c, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True,
})
c = deep(pos); c["evidence"]["criterion"]["all_of"][1]["value"] = 1.01
add("conflict_outcome", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["outcome_contradicts_criterion"],
})
c = deep(pos); del c["evidence"]["variants"]["beta"]["fn"]
add("missing_counter", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["evidence_counts_incomplete"],
})
c = deep(pos); del c["evidence"]["units"]["recall_beta"]
add("missing_unit", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["unit_missing:recall_beta"],
})
c = deep(pos); c["evidence"]["variants"]["beta"]["latency_measured_n"] = 49
add("conflict_latency_mismatch", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["latency_measured_n_mismatch:beta"],
})
c = deep(pos); c["evidence"]["label_independence"] = True
add("label_independent_declared", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["labels_independent_of_feature"],
})
c = deep(pos)
c["evidence"]["variants"]["beta"]["true_positives"] = 50
c["evidence"]["variants"]["beta"]["counts"] = {"tp": 50}
c["evidence"]["variants"]["beta"]["latency"] = {"measured_n": 50}
c["metrics"]["tp_beta"] = 50; c["metrics"]["fp_alpha"] = 4
c["evidence"]["units"]["tp_beta"] = "count"; c["evidence"]["units"]["fp_alpha"] = "count"
add("valid_aliases_consistent", c, {
    "canConfirm": True, "publishable": True, "criterionPassed": True, "recommendedDecision": "confirm",
    "dataBlockersEmpty": True,
})
c = deep(rounded); c["metrics"]["fpr_alpha"] = 0.15
add("conflict_rounding_unjustified", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["metric_inconsistent_with_counts:fpr_alpha:alpha"],
})
c = deep(pos); del c["evidence"]
add("evidence_missing", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["evidence_missing"],
})
c = deep(pos)
c["metrics"]["bad_gain"] = 0.5
c["evidence"]["metric_definitions"]["bad_gain"] = "median(fpr_alpha, fpr_beta)"
c["evidence"]["units"]["bad_gain"] = "fraction"
c["evidence"]["criterion"]["all_of"].append({"metric": "bad_gain", "op": ">=", "value": 0.1})
add("conflict_derived_operation", c, {
    "canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data",
    "dataBlockersNonEmpty": True, "blockerContains": ["derived_unknown_operation:bad_gain"],
})

(REV / "pass2_hidden_cases.json").write_text(json.dumps(cases, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("wrote", len(cases), "fresh hidden cases")
