# -*- coding: utf-8 -*-
"""Independent verification and recalculation for section 24 (offline checks; live checks read final_cycle)."""
import hashlib, json, pathlib, re, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
R24 = ROOT / "afina-004-artifacts" / "review24"
R22 = ROOT / "afina-004-artifacts" / "review22"
MOD = ROOT / "afina-module-curiosity"
REL = MOD / "build" / "release"
JAR = MOD / "build" / "libs" / "afina-module.jar"
DEX = MOD / "build" / "dex" / "classes.dex"
checks = {}; failures = []
def chk(name, cond, detail=""):
    checks[name] = bool(cond)
    if not cond: failures.append(f"{name}: {detail}")
def sha(p): return hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest()
def load(p): return json.loads(pathlib.Path(p).read_text(encoding="utf-8"))
def read_text_auto(p):
    b = pathlib.Path(p).read_bytes()
    for enc in ("utf-8-sig", "utf-16", "utf-8"):
        try: return b.decode(enc)
        except Exception: pass
    return b.decode("utf-8", "replace")

# 1) Final package + installed module metadata.
man = load(REL / "manifest.json")
pkg = {
    "version": man.get("version"),
    "moduleZipSha256": sha(REL / "module.zip"),
    "dexSha256": sha(DEX),
    "manifestSha256": sha(REL / "manifest.json"),
    "manifestSigSha256": sha(REL / "manifest.sig"),
    "jarSha256": sha(JAR),
    "manifestDexSha256": man.get("dexSha256"),
}
chk("package_version_0_3_6", pkg["version"] == "0.3.6")
chk("manifest_dex_hash_matches", pkg["manifestDexSha256"] == pkg["dexSha256"] and man.get("version") == "0.3.6")
inst_path = R24 / "install_final.json"
if inst_path.is_file():
    inst = load(inst_path)
    chk("install_signature_ok", inst.get("http") == 200 and inst["response"].get("signatureOk") is True and inst["response"].get("installed") is True)
    mods = inst.get("modules") or []
    cur = [m for m in mods if m.get("id") == "curiosity"]
    chk("installed_curiosity_0_3_6_connected", len(cur) == 1 and cur[0].get("version") == "0.3.6" and cur[0].get("status") == "connected", str(cur))
else:
    chk("install_artifact_present", False, "missing install_final.json")

# 2) JVM tests from final build.
import xml.etree.ElementTree as ET
suites = {}
for xp in sorted((MOD / "build/test-results/test").glob("TEST-*.xml")):
    r = ET.parse(xp).getroot()
    suites[r.attrib["name"].split(".")[-1]] = [int(r.attrib["tests"]), int(r.attrib["failures"]) + int(r.attrib["errors"])]
total_tests = sum(v[0] for v in suites.values()); total_fail = sum(v[1] for v in suites.values())
chk("jvm_tests_44_pass", total_tests == 44 and total_fail == 0, str(suites))
chk("jvm_stage24_and_stage22_present", suites.get("Stage24AcceptanceTest") == [4, 0] and suites.get("Stage22AcceptanceTest") == [3, 0], str(suites))
chk("jvm_stage24_source_checks", "stage24_factor_and_offset_defaults_only_when_absent_and_never_on_parse_error" in (MOD / "src/test/kotlin/dev/afina/modules/curiosity/Stage24AcceptanceTest.kt").read_text(encoding="utf-8"))

# 3) Executor tests.
exec_log = read_text_auto(R24 / "pass1_test_executor.log")
srv_log = read_text_auto(R24 / "pass1_test_executor_server.log")
chk("executor_pytest_passed", "ALL EXECUTOR TESTS PASSED" in exec_log)
chk("executor_pytest_docker_isolation", "docker isolation probe: uid=1000, network none, read-only root, no mounts" in exec_log)
chk("executor_server_passed", "ALL EXECUTOR SERVER TESTS PASSED" in srv_log)

# 4) Fresh compatibility and round-4 finalize on final module version (0.3.6).
compat = {}
for variant in ("baseline", "candidate"):
    d = load(R24 / "round4_finalize" / f"round4-compat-{variant}-attempt24.json")
    key = "moduleCompatBaseline" if variant == "baseline" else "moduleCompatCandidate"
    compat[variant] = d[key]
expected_tests = {"curiosity": (44, 0), "email": (17, 0), "experiments": (2, 0), "memory": (7, 0), "shopping": (0, 0), "tasks": (16, 0), "weather": (26, 1)}
for variant, mods in compat.items():
    chk(f"compat_{variant}_all_7_modules", set(mods.keys()) == set(expected_tests.keys()), str(list(mods.keys())))
    for name, (p, f) in expected_tests.items():
        m = mods.get(name, {})
        chk(f"compat_{variant}_{name}", m.get("ok") and m.get("dexBuilt") and m.get("testTaskValid") and m.get("passed") == p and m.get("failed") == f,
            str({k: m.get(k) for k in ("ok", "dexBuilt", "testTaskValid", "passed", "failed", "failedTests")}))
        if name == "weather":
            chk(f"compat_{variant}_weather_known_failure_same", m.get("failedTests") == ["dev.afina.modules.weather.WeatherManifestTest.manifestDeclaresAgentToolSettingsWidgetsAndExactTriggers"], str(m.get("failedTests")))
r4 = load(R24 / "round4_finalize" / "round4-attempt-24-summary.json")
c4 = r4.get("criteriaPassed") or {}
chk("round4_outcome_accepted", r4.get("outcome") == "accepted_lab_candidate" and c4.get("all_passed") is True)
chk("round4_core_tests_150", c4.get("candidate_core_tests") == {"passed": 150, "failed": 0}, str(c4.get("candidate_core_tests")))
chk("round4_behavior_183_and_old_round3_61", r4["candidateBehavior"].get("passed") == 183 and r4["candidateBehavior"].get("total") == 183 and
    r4["candidateOldRound3Behavior"].get("passed") == 61 and r4["candidateOldRound3Behavior"].get("total") == 61,
    f'{r4["candidateBehavior"].get("passed")}/{r4["candidateBehavior"].get("total")} old={r4["candidateOldRound3Behavior"].get("passed")}')
ce = r4.get("counterexamples") or {}
chk("round4_counterexamples_4_of_4", ce.get("total") == 4 and ce.get("passed") == 4 and ce.get("failed") == 0, str({k: ce.get(k) for k in ("total", "passed", "failed")}))
chk("round4_module_compat_all_ok", c4.get("module_compat_all_ok") is True)
chk("round4_candidate_zip_hash", r4["candidateArtifact"].get("zipSha256") == sha(R24 / "round4_artifacts" / "candidate-core-round4-attempt24.zip"))

# 5) Review 23: source originals unchanged, all 92 final-cases audited, exact expected 3 changed, fresh threshold/service reproductions.
rep = load(R24 / "final" / "repro_summary.json")
chk("review23_originals_unchanged", rep.get("review23OriginalsUnchanged") is True and
    sha(R24.parent / "review23" / "audit.json") == rep["review23OriginalHashes"]["audit.json"] and
    sha(R24.parent / "review23" / "threshold_service.json") == rep["review23OriginalHashes"]["threshold_service.json"])
chk("review23_exact_three_changes", rep.get("review23Changed") == ["threshold_comma", "threshold_invalid", "threshold_malformed_offset"], str(rep.get("review23Changed")))
diff = load(R24 / "final" / "review23_diff.json")
chk("review23_diff_count_3", diff.get("total") == 92 and diff.get("changedCount") == 3, f'{diff.get("changedCount")}/{diff.get("total")}')
for d in diff.get("changed", []):
    exp_after = {"canConfirm": False, "publishable": False, "criterionPassed": None, "recommendedDecision": "needs_more_data"}
    chk(f"review23_changed_{d['id']}", d["changed"].get("canConfirm", {}).get("before") is True and
        all(d["changed"].get(k, {}).get("after") == v for k, v in exp_after.items()) and
        any("criterion_condition_invalid" in b for b in d.get("afterBlockers", [])),
        json.dumps(d, ensure_ascii=False))
aud = load(R24 / "final" / "audit.json")
chk("threshold_numeric_claim_still_blocked", aud["threshold_numeric_claim"]["canConfirm"] is False and aud["threshold_numeric_claim"]["publishable"] is False and
    aud["threshold_numeric_claim"]["criterionPassed"] is None and any(b.startswith("criterion_failed:") for b in aud["threshold_numeric_claim"]["blockers"]))
chk("threshold_strict_honest_fail_kept", aud["threshold_strict"]["publishable"] is True and aud["threshold_strict"]["criterionPassed"] is False and
    aud["threshold_strict"]["recommendedDecision"] == "revise_hypothesis" and aud["threshold_strict"]["canConfirm"] is False)
for cid in ("threshold_comma", "threshold_invalid", "threshold_malformed_offset"):
    chk(f"threshold_{cid}_blocked", aud[cid]["canConfirm"] is False and aud[cid]["publishable"] is False and aud[cid]["criterionPassed"] is None and
        aud[cid]["recommendedDecision"] == "needs_more_data" and any("criterion_condition_invalid" in b for b in aud[cid]["blockers"]), str(aud[cid]["blockers"]))
svc = load(R24 / "final" / "threshold_service.json")
base_svc = load(R24 / "baseline" / "threshold_service.json")
changed_svc = []
for cid, n in svc.items():
    b = base_svc[cid]
    if b["accepted"] != n["accepted"] or b.get("text") != n.get("text") or b.get("decision") != n.get("decision"):
        changed_svc.append(cid)
chk("threshold_service_exact_three_changes", changed_svc == ["threshold_comma", "threshold_invalid", "threshold_malformed_offset"], str(changed_svc))
for cid in ("threshold_comma", "threshold_invalid", "threshold_malformed_offset"):
    n = svc[cid]; b = base_svc[cid]
    chk(f"service_{cid}_before_false_confirm_after_rejected", b["accepted"] is True and "подтверждено" in b.get("text", "") and b.get("after") is True and
        n["accepted"] is False and n["before"] is False and n["after"] is False and n.get("text") == "" and n.get("decision") == "" and n.get("errorCode") == "confirm_not_supported",
        f"before={b['accepted']}/{b.get('after')} after={n['accepted']}/{n.get('after')}")
chk("service_threshold_numeric_claim_rejected", svc["threshold_numeric_claim"]["accepted"] is False and svc["threshold_numeric_claim"]["after"] is False and svc["threshold_numeric_claim"].get("text") == "")
chk("service_threshold_strict_not_confirmed", svc["threshold_strict"]["accepted"] is False and svc["threshold_strict"]["after"] is False and svc["threshold_strict"].get("text") == "")

# 6) Fresh hidden evaluator/service cases and independent recalculation.
he = load(R24 / "pass2_hidden_evaluator_results.json")
chk("hidden_evaluator_118_of_118", he.get("total") == 118 and he.get("passed") == 118 and he.get("failed") == 0, f'{he.get("passed")}/{he.get("total")}')
cases = load(R24 / "pass2_hidden_cases.json")
blocked_n = confirm_n = honest_fail_n = 0
for cid, case in cases.items():
    r = he["results"][cid]["actual"]; exp = case["expect"]
    if exp.get("canConfirm") is True:
        confirm_n += 1
        chk(f"hidden_confirm_ok_{cid}", r["canConfirm"] is True and r["publishable"] is True and r["criterionPassed"] is True and
            r["recommendedDecision"] == "confirm" and len(r["dataBlockers"]) == 0 and r["blockers"] == [], str(r))
        variants = case["result"]["evidence"]["variants"]
        north, south = variants["north"], variants["south"]
        fpr_n = north["fp"] / north["negatives"]; fpr_s = south["fp"] / south["negatives"]
        # Independent recalculation: verified rates must equal raw counter fractions for clean records.
        chk(f"hidden_verified_metrics_{cid}",
            abs(r["verified"].get("fpr_north", -1) - fpr_n) < 1e-9 and abs(r["verified"].get("fpr_south", -1) - fpr_s) < 1e-9 and
            abs(r["verified"].get("recall_south", -1) - south["tp"] / south["positives"]) < 1e-9, str(r["verified"]))
    elif exp.get("publishable") is True and exp.get("criterionPassed") is False:
        honest_fail_n += 1
        chk(f"hidden_honest_fail_{cid}", r["canConfirm"] is False and r["publishable"] is True and r["criterionPassed"] is False and
            r["recommendedDecision"] == "revise_hypothesis" and len(r["dataBlockers"]) == 0 and
            any(b.startswith("criterion_failed:") for b in r["blockers"]), str(r))
    else:
        blocked_n += 1
        chk(f"hidden_blocked_{cid}", r["canConfirm"] is False and r["publishable"] is False and r["criterionPassed"] is None and
            r["recommendedDecision"] == "needs_more_data" and len(r["dataBlockers"]) > 0, str(r))
chk("hidden_case_mix_covers_confirm_honest_blocked", confirm_n > 15 and honest_fail_n >= 2 and blocked_n > 60, f"confirm={confirm_n} honest={honest_fail_n} blocked={blocked_n}")

# Independent arithmetic for fresh hidden cases (raw counters from case JSON).
base_case = cases["valid_75_req70"]["result"]
north = base_case["evidence"]["variants"]["north"]; south = base_case["evidence"]["variants"]["south"]
fpr_n = north["fp"] / north["negatives"]; fpr_s = south["fp"] / south["negatives"]
reduction = (fpr_n - fpr_s) / fpr_n
t70 = 0.3 * fpr_n; t80 = 0.2 * fpr_n
chk("fresh_arithmetic", abs(fpr_n - 0.16) < 1e-12 and abs(fpr_s - 0.04) < 1e-12 and abs(reduction - 0.75) < 1e-12 and
    abs(t70 - 0.048) < 1e-12 and abs(t80 - 0.032) < 1e-12 and fpr_s <= t70 and not (fpr_s <= t80))
chk("fresh_valid_confirm_audit_has_no_condition_blocker",
    all(not any(b.startswith("criterion_condition_") or b.startswith("criterion_failed") for b in he["results"][cid]["actual"]["blockers"])
        for cid in ("valid_75_req70", "valid_missing_factor_default_one", "valid_explicit_zero_offset", "valid_numeric_string_factor",
                    "valid_short_aliases", "valid_factor_fc_equivalent", "valid_factor_fc_string_equivalent", "valid_short_fc", "valid_short_of",
                    "valid_right_long", "valid_right_short", "valid_right_duplicate_equal", "valid_top_right_same", "valid_top_right_string_equiv")))
chk("fresh_malformed_all_have_condition_invalid_or_nonfinite",
    all(any(b.startswith("criterion_condition_invalid:") or b.startswith("criterion_condition_non_finite:") for b in he["results"][cid]["actual"]["blockers"])
        for cid in cases if cid.startswith("invalid_factor_") or cid.startswith("invalid_offset_") or cid.startswith("invalid_value_") or cid.startswith("invalid_right_")))

svcres = load(R24 / "pass2_service_results.json")
chk("hidden_service_ok_177_checks", svcres.get("ok") is True and svcres.get("checks") == 177, str(svcres.get("checks")))
svcs = load(R24 / "pass2_service_cases.json")
vn = svcs["valid_confirm"]["evidence"]["variants"]["north"]; vs = svcs["valid_confirm"]["evidence"]["variants"]["south"]
vfn = vn["fp"] / vn["negatives"]; vfs = vs["fp"] / vs["negatives"]; vred = (vfn - vfs) / vfn
chk("service_valid_text_independent", svcres["validText"].startswith("Новое по проекту") and "подтверждено" in svcres["validText"] and
    "0.04 <= 0.3*0.16 = 0.048" in svcres["validText"] and "75%" in svcres["validText"] and
    "опровергнуто" not in svcres["validText"] and "недостаточно оснований" not in svcres["validText"] and
    abs(vfn - 0.16) < 1e-12 and abs(vfs - 0.04) < 1e-12 and abs(vred - 0.75) < 1e-12)
chk("service_valid_diary_initiative_independent", svcres["validDiary"].startswith("подтверждено.") and "Проверено: fpr_north=0.16, fpr_south=0.04" in svcres["validDiary"] and
    "Ограничения: синтетические счётчики" in svcres["validDiary"] and "подтверждено" in svcres["validInitiative"] and "75%" in svcres["validInitiative"])
chk("service_negative_text_independent", "опровергнуто" in svcres["negativeText"] and
    "0.04 > 0.2*0.16 = 0.032" in svcres["negativeText"] and "подтверждено" not in svcres["negativeText"] and
    "75% < 80%" in svcres["negativeText"])
chk("service_negative_diary_initiative_independent", svcres["negativeDiary"].startswith("опровергнуто.") and
    "Проверено: fpr_north=0.16, fpr_south=0.04" in svcres["negativeDiary"] and "опровергнуто" in svcres["negativeInitiative"] and
    "75% < 80%" in svcres["negativeInitiative"])
chk("service_recalc_matches_audit_preconditions", svcres.get("recalc", {}).get("northFpr") == 0.16 and svcres.get("recalc", {}).get("southFpr") == 0.04 and
    abs(svcres.get("recalc", {}).get("reduction", 0) - 0.75) < 1e-12 and svcres.get("auditPreconditions") is True)

# 7) Prior sections preserved.
pr22 = load(R24 / "pass1_prior22_hidden_results.json")
chk("prior22_hidden_29_of_29", pr22.get("total") == 29 and pr22.get("passed") == 29 and pr22.get("failed") == 0)
pr22s = load(R24 / "pass1_prior22_service.json")
chk("prior22_service_ok", pr22s.get("ok") is True and all(v is True for k, v in pr22s.items() if k != "ok"))
r21 = load(R24 / "final" / "review21_summary.json")
chk("review21_total_52_unchanged_vs_section22", r21.get("total") == 52 and len(r21.get("changed", [])) == 21, f'total={r21.get("total")} changed={len(r21.get("changed", []))}')

# 8) Live owner-facing path and live-cycle independent recalculation.
raw_checks = load(R24 / "raw_live" / "raw_checks.json")
chk("live_raw_path_19_of_19", len(raw_checks) == 19 and all(raw_checks.values()), str({k: v for k, v in raw_checks.items() if not v}))
raw_log = load(R24 / "raw_live" / "raw_live.json")
chk("live_raw_topics_and_record_neutral", bool(raw_log.get("topicId")) and bool(raw_log.get("projectId")) and bool(raw_log.get("attemptId")) and
    raw_checks.get("run_text_neutral") is True and raw_checks.get("record_text_neutral") is True and
    raw_checks.get("run_hypothesis_unchanged") is True and raw_checks.get("record_hypothesis_criteria_unchanged") is True and
    raw_checks.get("run_not_shared") is True and raw_checks.get("record_not_shared") is True)
recalc = load(R24 / "final_cycle_recalc.json")
chk("live_cycle_recalc_25_of_25", recalc.get("total") == 25 and recalc.get("passed") == 25 and recalc.get("failed") == 0,
    str(recalc.get("failures")))
rc = recalc.get("cycles") or []
c1 = rc[0] if rc else {}; c2 = rc[1] if len(rc) > 1 else {}
chk("live_cycle_c1_open_unpublished", c1.get("allPass") is False and c1.get("decision") == "needs_more_data" and
    c1.get("publishable") is False and c1.get("shared") is False and c1.get("jobOutcome") == "insufficient_data", str(c1.get("decision")))
conds = c1.get("conditions") or []
chk("live_cycle_c1_numeric_factor_offset_applied", len(conds) == 4 and abs(conds[0].get("factor", 0) - 0.85) < 1e-12 and
    abs(conds[0].get("right", 0) - 0.03825) < 1e-12 and conds[0].get("passed") is False and
    conds[1].get("offset") == 20 and abs(conds[1].get("right", 0) - 24.69666355760523) < 1e-9 and conds[1].get("passed") is True and
    conds[2].get("passed") is False and conds[3].get("passed") is False, json.dumps(conds, ensure_ascii=False))
chk("live_cycle_c1_recalc_rates_exact", all(v.get("diff", 1) <= 1e-12 for v in (c1.get("metricRecalc") or {}).values()) and
    set((c1.get("metricRecalc") or {}).keys()) == {"fpr_n", "fpr_w", "rec_n", "rec_w"})
chk("live_cycle_c1_code_evidence_verbatim", c1.get("codeEvidence") == ["R.gauss(0,1)+(i%2)*1.2+R.gauss(0,1)", "ls+=abs(s-th)*10"],
    str(c1.get("codeEvidence")))
chk("live_cycle_c2_author_failure_recorded", c2.get("authorFailed") is True and c2.get("authorAttempts") == 6 and
    "experiment_draft_incomplete" in (c2.get("attemptErrorCodes") or []) and "bad_model_json" in (c2.get("attemptErrorCodes") or []),
    str(c2.get("attemptErrorCodes")))
ret = recalc.get("retraction") or {}
chk("live_cycle_retraction_clean", ret.get("forgetOk") is True and ret.get("diaryBeforeContainsAny") is True and
    ret.get("diaryAfterContainsAny") is False and ret.get("initiativeBeforeContainsAny") is True and
    ret.get("initiativeAfterOpenAny") is False and all(s == "closed" for v in (ret.get("initiativeAfterStatuses") or {}).values() for s in v) and
    "не найден" in str(ret.get("explainAfterText", "")).lower() and "нет" in str(ret.get("journalAfterText", "")).lower() and
    "нет" in str(ret.get("sourcesAfterText", "")).lower(), str({k: ret.get(k) for k in ("forgetOk", "explainAfterText", "journalAfterText", "sourcesAfterText")}))
flog = load(R24 / "final_cycle" / "final_log.json")
fgen = flog.get("generated") or {}
chk("live_cycle_self_question_metadata", bool(fgen.get("id")) and fgen.get("provider") == "opencode-go" and fgen.get("model") == "deepseek-v4.1-flash" and
    len(str(fgen.get("requestSha256", ""))) == 64 and len(str(fgen.get("responseSha256", ""))) == 64 and
    flog.get("topicId") == fgen.get("id") and bool(flog.get("projectId")) and flog.get("connectOk") is True)

out = {"checks": checks, "total": len(checks), "passed": sum(1 for v in checks.values() if v), "failed": len(failures),
       "failures": failures, "package": pkg, "suites": suites,
       "hiddenCaseMix": {"confirm": confirm_n, "honestFail": honest_fail_n, "blocked": blocked_n},
       "freshArithmetic": {"northFpr": fpr_n, "southFpr": fpr_s, "reduction": reduction, "threshold70": t70, "threshold80": t80}}
(R24 / "pass2_independent_checks.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(json.dumps({"total": out["total"], "passed": out["passed"], "failed": out["failed"], "package": pkg, "hiddenCaseMix": out["hiddenCaseMix"]}, ensure_ascii=False))
if failures:
    print(json.dumps(failures, ensure_ascii=False, indent=1)[:4000]); sys.exit(1)
