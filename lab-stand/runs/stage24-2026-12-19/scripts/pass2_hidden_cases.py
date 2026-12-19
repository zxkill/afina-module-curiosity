# -*- coding: utf-8 -*-
"""Fresh independent hidden cases for section 24: threshold numeric parse/default semantics.

Expectations are derived independently from raw counters and the declared condition,
not by calling the evaluator.
"""
import copy, json, pathlib

ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
OUT = ROOT / "afina-004-artifacts" / "review24"
cases = {}

def base(outcome="success", factor=0.25):
    north = {"positives": 40, "negatives": 50, "tp": 40, "fn": 0, "fp": 8, "tn": 42,
             "latency_measured_n": 40, "latency_imputed_n": 0, "latency_imputation_rule": "measured tp only"}
    south = {"positives": 40, "negatives": 50, "tp": 40, "fn": 0, "fp": 2, "tn": 48,
             "latency_measured_n": 40, "latency_imputed_n": 0, "latency_imputation_rule": "measured tp only"}
    return {
        "outcome": outcome,
        "metrics": {"fpr_north": 0.16, "fpr_south": 0.04, "recall_south": 1.0, "lat_south": 31.5},
        "observation": "fresh hidden threshold case",
        "evidence": {
            "hypothesis_check": "FPR reduction requirement via factor/offset on raw counters",
            "metric_definitions": {"fpr": "fp/(fp+tn)", "rec": "tp/(tp+fn)", "lat": "mean measured ms on tp"},
            "units": {"fpr_north": "fraction", "fpr_south": "fraction", "recall_south": "fraction", "lat_south": "ms"},
            "measurement_protocol": {
                "feature": "fresh score", "label": "synthetic truth", "split": "hidden holdout",
                "latency_measured_on": "tp", "latency_imputed_on": "fn",
                "latency_measured_unit": "ms", "latency_metric_basis": "detected_only",
            },
            "variants": {"north": north, "south": south},
            "criterion": {
                "all_of": [
                    {"metric": "fpr_south", "op": "<=", "other_metric": "fpr_north", "factor": factor},
                    {"metric": "recall_south", "op": ">=", "value": 0.95},
                    {"metric": "lat_south", "op": "<=", "value": 40.0},
                ],
                "success_outcome": "success", "failure_outcome": "falsified",
            },
            "comparisons": [], "label_independence": False,
            "counterexamples": ["boundary threshold"], "applicability": "synthetic hidden only", "tradeoffs": [],
        },
    }

NORTH_FPR = 8 / 50
SOUTH_FPR = 2 / 50
assert abs(NORTH_FPR - 0.16) < 1e-12 and abs(SOUTH_FPR - 0.04) < 1e-12

def expect_eval(left, right, op, outcome):
    """Independent criterion/outcome/publication verdict for a clean numeric condition."""
    passed = {"<=": left <= right, "<": left < right, ">=": left >= right, ">": left > right,
              "==": abs(left - right) < 1e-12, "!=": abs(left - right) >= 1e-12}[op]
    expected_outcome = "success" if passed else "falsified"
    if outcome != expected_outcome:
        return {"canConfirm": False, "publishable": False, "criterionPassed": None,
                "recommendedDecision": "needs_more_data", "dataBlockersNonEmpty": True}
    if passed:
        return {"canConfirm": True, "publishable": True, "criterionPassed": True,
                "recommendedDecision": "confirm", "dataBlockersEmpty": True}
    return {"canConfirm": False, "publishable": True, "criterionPassed": False,
            "recommendedDecision": "revise_hypothesis", "dataBlockersEmpty": True}

def add(cid, result, exp, **extra):
    item = {"result": result, "expect": exp}
    item.update(extra)
    cases[cid] = item

def cond0(r):
    return r["evidence"]["criterion"]["all_of"][0]

def mut_cond(base_fn, fn):
    r = base_fn()
    fn(cond0(r))
    return r

BLOCK = {"canConfirm": False, "publishable": False, "criterionPassed": None,
         "recommendedDecision": "needs_more_data", "dataBlockersNonEmpty": True}
BLOCK_CONFLICT = dict(BLOCK, conflictDetected=True)

# Honest controls: 75% reduction (0.16 -> 0.04).
add("valid_75_req75_boundary", base("success", 0.25), expect_eval(SOUTH_FPR, 0.25 * NORTH_FPR, "<=", "success"),
    blockerContains=["criterion_failed"])
# boundary passes, so no criterion_failed; fix expectation below by not requiring blocker
cases["valid_75_req75_boundary"]["expect"].pop("blockerContains", None)
add("valid_75_req70", base("success", 0.3), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("honest_fail_75_req80", base("falsified", 0.2), expect_eval(SOUTH_FPR, 0.2 * NORTH_FPR, "<=", "falsified"),
    blockerContains=["criterion_failed:fpr_south", "outcome_not_success:falsified"])
add("false_success_75_req80", base("success", 0.2), expect_eval(SOUTH_FPR, 0.2 * NORTH_FPR, "<=", "success"),
    blockerContains=["criterion_failed:fpr_south", "outcome_contradicts_criterion"])
add("valid_missing_factor_default_one", mut_cond(lambda: base("success", 0.3), lambda c: c.pop("factor")), expect_eval(SOUTH_FPR, NORTH_FPR, "<=", "success"))
add("valid_missing_offset_default_zero", mut_cond(lambda: base("success", 0.3), lambda c: c.pop("offset", None)), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_explicit_zero_offset", mut_cond(lambda: base("success", 0.3), lambda c: c.__setitem__("offset", 0.0)), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("honest_zero_factor_fail", base("falsified", 0.0), expect_eval(SOUTH_FPR, 0.0, "<=", "falsified"))
add("false_zero_factor_success", base("success", 0.0), expect_eval(SOUTH_FPR, 0.0, "<=", "success"))
add("valid_factor_offset_combo", mut_cond(lambda: base("success", 0.3), lambda c: (c.__setitem__("factor", 0.3), c.__setitem__("offset", -0.005))),
    expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR - 0.005, "<=", "success"))
add("valid_numeric_string_factor", mut_cond(lambda: base("success", 0.3), lambda c: c.__setitem__("factor", "0.3")),
    expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_ge_direction", mut_cond(lambda: base("success", 0.2), lambda c: (c.__setitem__("op", ">="), c.__setitem__("factor", 0.2))),
    expect_eval(SOUTH_FPR, 0.2 * NORTH_FPR, ">=", "success"))
add("honest_ge_fail", mut_cond(lambda: base("falsified", 0.2), lambda c: (c.__setitem__("op", ">="), c.__setitem__("factor", 0.3))),
    expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, ">=", "falsified"))
add("valid_value_boundary", mut_cond(lambda: base("success", 0.3), lambda c: (c.pop("other_metric"), c.pop("factor"), c.__setitem__("value", 0.04))),
    expect_eval(SOUTH_FPR, 0.04, "<=", "success"))
add("honest_value_fail", mut_cond(lambda: base("falsified", 0.3), lambda c: (c.pop("other_metric"), c.pop("factor"), c.__setitem__("value", 0.03))),
    expect_eval(SOUTH_FPR, 0.03, "<=", "falsified"))
add("valid_short_aliases", mut_cond(lambda: base("success", 0.3), lambda c: (
    c.pop("metric"), c.pop("op"), c.pop("other_metric"), c.pop("factor"),
    c.update({"m": "fpr_south", "o": "<=", "om": "fpr_north", "fc": 0.3}))),
    expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_factor_fc_equivalent", mut_cond(lambda: base("success", 0.3), lambda c: c.__setitem__("fc", 0.3)), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_factor_fc_string_equivalent", mut_cond(lambda: base("success", 0.3), lambda c: c.__setitem__("fc", "0.3")), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("conflict_factor_fc", mut_cond(lambda: base("success", 0.3), lambda c: c.__setitem__("fc", 0.2)), BLOCK_CONFLICT,
    blockerContains=["evidence_alias_conflict:criterion[0].factor:factor/fc"])
add("conflict_factor_fc_bad_alt", mut_cond(lambda: base("falsified", 0.3), lambda c: c.__setitem__("fc", "0,3")), BLOCK_CONFLICT,
    blockerContains=["evidence_alias_conflict:criterion[0].factor:factor/fc"])

# Malformed factor/offset/value in both outcomes and directions.
for label, val in [("comma", "0,3"), ("bad", "bad"), ("empty", ""), ("blank", "   "), ("null", None),
                   ("true", True), ("array", [0.3]), ("object", {"v": 0.3}), ("nan", "NaN"),
                   ("infinity", "Infinity"), ("overflow", "1e999"), ("hex", "0x1p-2")]:
    for outcome in ("success", "falsified"):
        add(f"invalid_factor_{label}_{outcome}", mut_cond(lambda o=outcome: base(o, 0.3), lambda c, v=val: c.__setitem__("factor", v)), BLOCK)
    add(f"invalid_factor_{label}_ge_success", mut_cond(lambda: base("success", 0.3), lambda c, v=val: (c.__setitem__("op", ">="), c.__setitem__("factor", v))), BLOCK)
for label, val in [("comma", "-0,005"), ("bad", "bad"), ("null", None), ("empty", ""), ("bool", True)]:
    for outcome in ("success", "falsified"):
        add(f"invalid_offset_{label}_{outcome}", mut_cond(lambda o=outcome: base(o, 0.3), lambda c, v=val: c.__setitem__("offset", v)), BLOCK)
for label, val in [("comma", "0,04"), ("bad", "bad"), ("null", None), ("empty", ""), ("bool", False), ("overflow", "1e999")]:
    for outcome in ("success", "falsified"):
        def mv(o=outcome, v=val):
            r = base(o, 0.3); c = cond0(r); c.pop("other_metric"); c.pop("factor"); c["value"] = v; return r
        add(f"invalid_value_{label}_{outcome}", mv(), BLOCK)
add("conflict_short_fc_bad", mut_cond(lambda: base("falsified", 0.3), lambda c: (c.pop("factor"), c.__setitem__("fc", "0,3"))), BLOCK)
add("conflict_fc_null_only", mut_cond(lambda: base("falsified", 0.3), lambda c: (c.pop("factor"), c.__setitem__("fc", None))), BLOCK)
add("valid_short_fc", mut_cond(lambda: base("success", 0.3), lambda c: (c.pop("factor"), c.__setitem__("fc", 0.3))), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_short_of", mut_cond(lambda: base("success", 0.3), lambda c: (c.__setitem__("offset", -0.005), c.__setitem__("of", -0.005))), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR - 0.005, "<=", "success"))

# Mixing/ambiguity.
def value_cond(outcome, value, extra=None, remove_factor=True):
    r = base(outcome, 0.3); c = cond0(r); c.pop("other_metric");
    if remove_factor: c.pop("factor")
    c["value"] = value
    if extra: c.update(extra)
    return r
add("conflict_value_with_other", value_cond("success", 0.04, {"other_metric": "fpr_north"}), BLOCK)
add("conflict_bad_value_with_other", value_cond("success", "0,04", {"other_metric": "fpr_north"}), BLOCK)
add("conflict_value_with_factor", value_cond("success", 0.04, {"factor": 1.0}), BLOCK)
add("conflict_value_with_bad_factor", value_cond("success", 0.04, {"factor": "bad"}, remove_factor=False), BLOCK)
add("conflict_value_other_null", value_cond("success", 0.04, {"other_metric": None}), BLOCK)

# Nested right long/short/equivalent/conflicting/malformed.
def right_cond(right, outcome="success", remove_top=True):
    r = base(outcome, 0.3); c = cond0(r)
    if remove_top:
        c.pop("other_metric"); c.pop("factor")
    c["right"] = right
    return r
add("valid_right_long", right_cond({"other_metric": "fpr_north", "factor": 0.3}), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_right_metric_key", right_cond({"metric": "fpr_north", "factor": 0.3}), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_right_short", right_cond({"m": "fpr_north", "fc": 0.3}), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_right_short_offset", right_cond({"om": "fpr_north", "fc": 0.3, "of": -0.005}), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR - 0.005, "<=", "success"))
add("valid_right_duplicate_equal", right_cond({"m": "fpr_north", "factor": 0.3, "fc": 0.3}), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
add("valid_right_value_short", right_cond({"v": 0.04}), expect_eval(SOUTH_FPR, 0.04, "<=", "success"))
add("conflict_right_value_bad", right_cond({"v": "0,04"}, "falsified"), BLOCK)
add("conflict_right_duplicate", right_cond({"m": "fpr_north", "factor": 0.3, "fc": 0.2}), BLOCK_CONFLICT)
for label, right in [("null", None), ("string", "bad"), ("array", [1]), ("empty", {}), ("unknown", {"foo": 1}),
                     ("bad_factor", {"m": "fpr_north", "fc": "0,3"}), ("bad_offset", {"m": "fpr_north", "fc": 0.3, "of": "-0,005"}),
                     ("null_factor", {"m": "fpr_north", "factor": None})]:
    add(f"invalid_right_{label}", right_cond(right, "falsified"), BLOCK)
# Top-level other_metric stays in place; right supplies/overrides factor only.
r = base("success", 0.3); c = cond0(r); c.pop("factor"); c["right"] = {"factor": 0.3}
add("valid_top_right_same", r, expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
r = base("success", 0.3); c = cond0(r); c.pop("factor"); c["right"] = {"factor": "0.3"}
add("valid_top_right_string_equiv", r, expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
r = base("success", 0.3); c = cond0(r); c["right"] = {"factor": 0.2}
add("conflict_top_right", r, BLOCK_CONFLICT,
    blockerContains=["evidence_alias_conflict:criterion[0].factor:top+right"])
r = base("falsified", 0.3); c = cond0(r); c["factor"] = "bad"; c["right"] = {"factor": "bad"}
add("invalid_top_right_both_bad", r, BLOCK)
r = base("falsified", 0.3); c = cond0(r); c.pop("factor"); c["right"] = {"factor": "bad"}
add("invalid_right_factor_only", r, BLOCK)
r = base("success", 0.3); c = cond0(r); c["right"] = {"other_metric": "fpr_north"}
add("valid_top_and_right_other_same", r, expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
# top factor and right other_metric/value mixing
r = base("success", 0.3); c = cond0(r); c["value"] = 0.04; c["right"] = {"other_metric": "fpr_north"}
add("conflict_top_value_right_other", r, BLOCK)
r = base("success", 0.3); c = cond0(r); c["right"] = {"value": 0.04}
add("conflict_top_other_right_value", r, BLOCK)

# Criterion aliases all/so/fo and duplicate all/all_of conflict.
def all_aliases(r, remove_short=False):
    cr = r["evidence"]["criterion"]
    arr = cr.pop("all_of"); key = "all" if not remove_short else "all_of"
    cr[key] = arr
    cr["so"] = cr.pop("success_outcome"); cr["fo"] = cr.pop("failure_outcome")
    return r
add("valid_criterion_short_aliases", all_aliases(base("success", 0.3)), expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
r = base("success", 0.3); r["evidence"]["criterion"]["all"] = [{"metric": "fpr_south", "op": ">=", "other_metric": "fpr_north", "factor": 0.2}]
add("conflict_criterion_all_duplicate", r, BLOCK_CONFLICT, blockerContains=["evidence_alias_conflict:criterion.all_of:all_of/all"])

# Analogous rate and comparison numeric paths.
r = base("success", 0.3); r["evidence"]["variants"]["north"]["recall"] = "bad"
add("invalid_variant_rate", r, BLOCK, blockerContains=["rate_invalid:north:recall"])
r = base("success", 0.3); r["evidence"]["variants"]["north"]["recall"] = 1.0
add("valid_variant_rate", r, expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
r = base("success", 0.3); r["evidence"]["comparisons"] = [{"metric": "fpr", "baseline": "0,16", "candidate": 0.04, "better": "lower"}]
add("invalid_comparison_number", r, BLOCK, blockerContains=["comparison_incomplete"])
r = base("success", 0.3); r["evidence"]["comparisons"] = [{"metric": "fpr", "baseline": 0.16, "candidate": 0.04, "better": "lower"}]
add("valid_comparison_number", r, expect_eval(SOUTH_FPR, 0.3 * NORTH_FPR, "<=", "success"))
r = base("success", 0.3); r["metrics"]["fpr_north"] = "bad"
add("invalid_metric_number", r, dict(BLOCK, conflictDetected=False), blockerContains=["metric_variant_missing:fpr_north"])

# Service helpers: clean valid confirm, honest negative, malformed comma, alias conflict.
service_cases = {
    "valid_confirm": cases["valid_75_req70"]["result"],
    "honest_negative": cases["honest_fail_75_req80"]["result"],
    "malformed_comma": cases["invalid_factor_comma_success"]["result"],
    "malformed_offset": cases["invalid_offset_comma_falsified"]["result"],
    "conflict_alias": cases["conflict_factor_fc"]["result"],
}
OUT.mkdir(parents=True, exist_ok=True)
(OUT / "pass2_hidden_cases.json").write_text(json.dumps(cases, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
(OUT / "pass2_service_cases.json").write_text(json.dumps(service_cases, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("wrote", len(cases), "fresh hidden audit cases and", len(service_cases), "service cases")
