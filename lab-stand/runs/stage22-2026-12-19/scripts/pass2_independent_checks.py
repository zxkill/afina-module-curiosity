# -*- coding: utf-8 -*-
"""Independent section-22 verification and recalculation on the final package/artifacts."""
import hashlib, json, pathlib, re, shutil, subprocess, sys, time
sys.path.insert(0, r"C:\Users\zxkil\AppData\Local\Temp\opencode")
import afina004_common as c
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
REV = ROOT / "afina-004-artifacts" / "review22"
R20 = ROOT / "afina-004-artifacts" / "review20"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
MOD = ROOT / "afina-module-curiosity"
JAR = MOD / "build" / "libs" / "afina-module.jar"
REL = MOD / "build" / "release"
DEX = MOD / "build" / "dex" / "classes.dex"

def sha(p):
    h = hashlib.sha256(); h.update(pathlib.Path(p).read_bytes()); return h.hexdigest()
def norm(s):
    return re.sub(r"\s+", "", s or "")

checks = {}
failures = []
def chk(name, cond, detail=""):
    checks[name] = bool(cond)
    if not cond:
        failures.append(f"{name}: {detail}")

# 1) Final package manifest/dex/jar and installed module metadata.
release_man = json.loads((REL / "manifest.json").read_text(encoding="utf-8"))
inst = json.loads((c.TMP / "afina004_install_final.json").read_text(encoding="utf-8"))
pkg = {
    "moduleVersion": release_man.get("version"),
    "moduleZipSha256": sha(REL / "module.zip"),
    "dexSha256": sha(DEX),
    "manifestSha256": sha(REL / "manifest.json"),
    "manifestSigSha256": sha(REL / "manifest.sig"),
    "jarSha256": sha(JAR),
    "manifestDexSha256": release_man.get("dexSha256"),
}
chk("package_version_0_3_5", pkg["moduleVersion"] == "0.3.5" and inst.get("module", {}).get("version") == "0.3.5")
chk("package_signature_and_install_ok", inst.get("code") == 200 and inst.get("response", {}).get("signatureOk") is True and inst.get("module", {}).get("status") == "connected")
chk("manifest_dex_hash_matches", pkg["manifestDexSha256"] == pkg["dexSha256"])

# 2) Health, marker, Core/module git state.
hcode, health = c.raw_call("/health", None, "GET", timeout=20)
chk("health_ok_0733", hcode == 200 and health.get("status") == "ok" and health.get("version") == "CORE-000.7.33/0.7.33" and health.get("database") == "ok")
marker = c.adb("shell", "md5sum /sdcard/Android/data/dev.afina.core/files/temp_no_access_lock").strip()
chk("marker_unchanged", marker.startswith("d41d8cd98f00b204e9800998ecf8427e"))
core_commit = subprocess.run(["git", "-C", str(ROOT / "afina-core"), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
core_status = subprocess.run(["git", "-C", str(ROOT / "afina-core"), "status", "--porcelain"], capture_output=True, text=True).stdout.strip()
chk("core_clean_14ae230", core_commit.startswith("14ae230") and core_status == "", f"{core_commit} {core_status}")
mod_head_before = subprocess.run(["git", "-C", str(MOD), "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
mod_status = subprocess.run(["git", "-C", str(MOD), "status", "--short"], capture_output=True, text=True).stdout.strip().splitlines()
chk("module_parent_3e6a59f", mod_head_before.startswith("3e6a59f"))

# 3) JVM tests from final build.
import xml.etree.ElementTree as ET
suites = {}
for xp in sorted((MOD / "build/test-results/test").glob("TEST-*.xml")):
    r = ET.parse(xp).getroot()
    suites[r.attrib["name"]] = [int(r.attrib["tests"]), int(r.attrib["failures"]) + int(r.attrib["errors"])]
total_tests = sum(v[0] for v in suites.values()); total_fail = sum(v[1] for v in suites.values())
chk("jvm_tests_40_pass", total_tests == 40 and total_fail == 0 and suites.get("dev.afina.modules.curiosity.Stage22AcceptanceTest") == [3, 0], str(suites))
def read_text_auto(p):
    b = pathlib.Path(p).read_bytes()
    try:
        return b.decode("utf-16") if b[:2] in (b"\xff\xfe", b"\xfe\xff") else b.decode("utf-8")
    except Exception:
        return b.decode("utf-8", "replace")
exec_log = read_text_auto(REV / "pass1_test_executor.log")
srv_log = read_text_auto(REV / "pass1_test_executor_server.log")
chk("executor_pytest_passed", "ALL EXECUTOR TESTS PASSED" in exec_log)
chk("executor_server_passed", "ALL EXECUTOR SERVER TESTS PASSED" in srv_log)

# 4) Fresh compatibility and round-4 finalize.
compat = {}
for variant, f in (("baseline", "round4-compat-baseline-attempt22.json"), ("candidate", "round4-compat-candidate-attempt22.json")):
    d = json.loads((REV / "round4_finalize" / f).read_text(encoding="utf-8"))
    key = "moduleCompatBaseline" if variant == "baseline" else "moduleCompatCandidate"
    compat[variant] = {k: {"ok": v.get("ok"), "dexBuilt": v.get("dexBuilt"), "passed": v.get("passed"), "failed": v.get("failed"), "failedTests": v.get("failedTests", [])}
                       for k, v in d[key].items()}
chk("compat_curiosity_40_both", compat["baseline"]["curiosity"]["passed"] == 40 and compat["baseline"]["curiosity"]["failed"] == 0 and compat["candidate"]["curiosity"]["passed"] == 40 and compat["candidate"]["curiosity"]["failed"] == 0)
chk("compat_all_modules_ok", all(v["ok"] and v["dexBuilt"] for var in compat.values() for v in var.values()))
r4 = json.loads((REV / "round4_finalize" / "round4-attempt-22-summary.json").read_text(encoding="utf-8"))
chk("round4_accepted_lab_candidate", r4.get("outcome") == "accepted_lab_candidate" and r4["criteriaPassed"].get("all_passed") is True and r4.get("candidateTests") == {"passed": 150, "failed": 0} and r4["candidateBehavior"]["passed"] == 183)

# 5) Fresh hidden evaluator/service/raw cases.
he = json.loads((REV / "pass2_hidden_evaluator_results.json").read_text(encoding="utf-8"))
chk("hidden_evaluator_29_of_29", he.get("total") == 29 and he.get("passed") == 29 and he.get("failed") == 0)
svc_txt = (REV / "pass2_service_results.json").read_text(encoding="utf-8").strip()
svc = json.loads(svc_txt)
chk("hidden_service_all_true", svc.get("ok") is True and all(v is True for v in svc.values()), svc_txt)
raw_checks = json.loads((REV / "raw_live" / "raw_checks.json").read_text(encoding="utf-8"))
chk("raw_live_19_of_19", all(raw_checks.values()) and len(raw_checks) == 19, str(raw_checks))

# 6) Live exact e92/3f independent source/result recalculation and final text checks.
live = json.loads((REV / "live_exact" / "live_exact_log.json").read_text(encoding="utf-8"))
exact_specs = {
    "e92": {
        "script": R20 / "pass2_hidden_live/exp_e92a501caf2a4ece.py",
        "result": R20 / "pass2_hidden_live/c1_job_5c2bba207d3c4314_result.json",
        "workspace": R20 / "pass2_hidden_live/c1_job_5c2bba207d3c4314_workspace_result.json",
        "topic": "top_9c01e2ccfe6a4cf6", "project": "prj_3df7f54ce79c4348",
    },
    "3f": {
        "script": R20 / "live_replay_live5/exp_3f73a117ca004bea.py",
        "result": R20 / "live_replay_live5/job_5c3c053b81ae419b_result.json",
        "workspace": R20 / "live_replay_live5/job_5c3c053b81ae419b_workspace_result.json",
        "topic": "top_17ccfb67af6740cf", "project": "prj_d8d4e739f0f94b90",
    },
}
recalc = {}
runner_input = {}
for tag, sp in exact_specs.items():
    wd = REV / "recalc" / tag
    if wd.exists(): shutil.rmtree(wd)
    wd.mkdir(parents=True)
    shutil.copy2(sp["script"], wd / sp["script"].name)
    r = subprocess.run([sys.executable, "-X", "utf8", sp["script"].name], cwd=str(wd), capture_output=True)
    fresh = json.loads((wd / "result.json").read_text(encoding="utf-8"))
    stored = json.loads(sp["workspace"].read_text(encoding="utf-8"))
    counts_match = fresh.get("outcome") == stored.get("outcome") and fresh.get("metrics") == stored.get("metrics")
    variants_match = fresh.get("evidence", {}).get("variants") == stored.get("evidence", {}).get("variants")
    # independent metrics from stored primary counters
    v = stored["evidence"]["variants"]
    indep = {}
    for vn, vv in v.items():
        pos = vv.get("positives", vv.get("pos"))
        neg = vv.get("negatives", vv.get("neg"))
        tp = vv.get("tp", 0); fp = vv.get("fp", 0); fn = vv.get("fn", 0)
        indep[vn] = {
            "fpr": fp / neg if neg else None,
            "recall": tp / pos if pos else None,
            "fn": fn,
            "pos": pos, "neg": neg, "tp": tp, "fp": fp,
        }
    recalc[tag] = {"scriptSha256": sha(sp["script"]), "storedOutcome": stored.get("outcome"),
                   "freshOutcome": fresh.get("outcome"), "countsAndMetricsExact": counts_match,
                   "variantsExact": variants_match, "independent": indep, "storedMetrics": stored.get("metrics")}
    runner_input[tag] = {"result": json.loads(sp["result"].read_text(encoding="utf-8"))}
chk("exact_e92_replay_match", recalc["e92"]["countsAndMetricsExact"] and recalc["e92"]["variantsExact"])
chk("exact_3f_replay_match", recalc["3f"]["countsAndMetricsExact"] and recalc["3f"]["variantsExact"])
# independent audit through evaluator runner
rin = REV / "recalc" / "exact_results.json"
rin.write_text(json.dumps(runner_input, ensure_ascii=False), encoding="utf-8")
H = R20 / "harness"
CP = ";".join([str(H), str(JAR),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar")])
subprocess.run([str(JDK / "bin/javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(H / "FreshHiddenAuditRunner.java")], check=True, capture_output=True)
rr = subprocess.run([str(JDK / "bin/java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", CP, "FreshHiddenAuditRunner", str(rin)], capture_output=True)
assert rr.returncode == 0, rr.stderr.decode("utf-8", "replace")
audits = {}
for line in rr.stdout.decode("utf-8").splitlines():
    if line.strip().startswith("{"):
        o = json.loads(line); audits[o["id"]] = o

# Live analysis fields/source/texts and diary/initiative replacement.
for tag in ("e92", "3f"):
    log = json.loads((REV / "live_exact" / f"{tag}_log.json").read_text(encoding="utf-8"))
    a = (log[f"analyze_{tag}"]["response"].get("data") or {})
    code = exact_specs[tag]["script"].read_text(encoding="utf-8")
    recalc[tag]["live"] = {k: a.get(k) for k in ("decision", "hypothesisVerdict", "methodFit", "measurementSource", "timeOrigin", "labelDependency", "codeEvidence", "verifiedPart", "publishable", "dataBlockers", "blockers", "shared", "diaryEventId", "initiativeId", "hypothesisVersion", "status")}
    recalc[tag]["independentAudit"] = {k: audits[tag].get(k) for k in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision", "blockers", "dataBlockers", "verified")}
    chk(f"{tag}_audit_matches_live_{tag}", audits[tag]["publishable"] == a.get("publishable") and sorted(audits[tag]["blockers"]) == sorted(a.get("blockers") or []) and audits[tag]["dataBlockers"] == (a.get("dataBlockers") or []))
    chk(f"{tag}_criterion_failed_consistent", audits[tag]["criterionPassed"] is False and audits[tag]["canConfirm"] is False and audits[tag]["publishable"] is True and a.get("publishable") is True)
    chk(f"{tag}_code_evidence_quotes_real_code", bool(a.get("codeEvidence")) and all(norm(x) in norm(code) for x in a.get("codeEvidence") or []), str(a.get("codeEvidence")))
# e92 checks
le = json.loads((REV / "live_exact" / "e92_log.json").read_text(encoding="utf-8"))
ae = le["analyze_e92"]["response"].get("data") or {}
e92_code = exact_specs["e92"]["script"].read_text(encoding="utf-8")
e92_stored = json.loads(exact_specs["e92"]["workspace"].read_text(encoding="utf-8"))
v = e92_stored["evidence"]["variants"]
b_fpr = v["b"]["fp"] / v["b"]["neg"]; c_fpr = v["c"]["fp"] / v["c"]["neg"]
c_rec = v["c"]["tp"] / v["c"]["pos"]
crit_fpr_ok = c_fpr <= 0.85 * b_fpr; crit_rec_ok = c_rec >= 0.92
chk("e92_independent_counts_and_criterion", abs(b_fpr - 0.23035657936257495) < 1e-9 and abs(c_fpr - 0.04891132849479331) < 1e-9 and abs(c_rec - 0.5439229843561973) < 1e-9 and crit_fpr_ok and not crit_rec_ok and e92_stored.get("outcome") == "falsified")
chk("e92_scope_fields_code_grounded", ae.get("decision") == "close_falsified" and ae.get("labelDependency") == "label_to_feature" and ae.get("timeOrigin") == "synthetic_random" and ae.get("measurementSource") == "assigned" and ae.get("methodFit") in ("partial", "direct"))
e92_fields = " ".join(str(x) for x in [ae.get("observation"), ae.get("outcomeReview"), ae.get("verifiedPart"), " ".join(ae.get("flaws") or [])] + [le["explain_e92"]["response"].get("text", "")]).lower()
chk("e92_preserves_recall_conclusion", "recall" in e92_fields and ("0.544" in e92_fields or "0.5439" in e92_fields) and ("0.92" in e92_fields or "92" in e92_fields))
chk("e92_rejects_independence_and_measured_latency", "метки независимы" not in e92_fields and "метки и сигнал из общего rng, но независимы" not in e92_fields and ("expovariate" in e92_fields or "не время обнаружения" in e92_fields or "не зависит от порога" in e92_fields))
# 3f checks
l3 = json.loads((REV / "live_exact" / "3f_log.json").read_text(encoding="utf-8"))
a3 = l3["analyze_3f"]["response"].get("data") or {}
s3 = json.loads(exact_specs["3f"]["workspace"].read_text(encoding="utf-8"))
v3 = s3["evidence"]["variants"]
b3 = s3["metrics"]; fpr3_b = b3["fpr_b"]; fpr3_c = b3["fpr_c"]
chk("3f_independent_criterion", abs(fpr3_c - 0.38181818181818183) < 1e-9 and abs(fpr3_b - 0.4303030303030303) < 1e-9 and not (fpr3_c <= 0.85 * fpr3_b) and s3.get("outcome") == "falsified")
chk("3f_scope_fields_code_grounded", a3.get("labelDependency") == "label_to_feature" and a3.get("timeOrigin") == "synthetic_formula" and a3.get("measurementSource") == "assigned" and a3.get("methodFit") == "mismatch" and a3.get("decision") == "needs_more_data" and a3.get("hypothesisVersion") == 1 and (a3.get("status") == "active"))
t3 = " ".join(str(x) for x in [a3.get("observation"), a3.get("outcomeReview"), a3.get("verifiedPart"), " ".join(a3.get("flaws") or [])] + [l3["explain_3f"]["response"].get("text", "")]).lower()
chk("3f_formula_and_mechanism_caveats", "abs(s-th)" in t3 and "независимы" not in t3 and "abs(y-s)" not in t3 and ("реверберац" in t3 or "говорящ" in t3) and ("0.3818" in t3 or "11.3" in t3))
chk("3f_preserves_verified_part", "0.3818" in str(a3.get("verifiedPart")) or "11.3" in str(a3.get("verifiedPart")) or "15%" in str(a3.get("verifiedPart")))
# Diary/initiative current text and stale replacement.
dtxt = json.dumps((live["steps"]["diary_after"]["response"].get("data") or {}), ensure_ascii=False)
itxt = json.dumps((live["steps"]["initiative_after"]["response"].get("data") or {}), ensure_ascii=False)
dlinked = set()
for e in (live["steps"]["diary_after"]["response"].get("data") or {}).get("entries", []):
    dlinked.update(e.get("linkedEventIds") or [])
new_diary = {ae.get("diaryEventId"), a3.get("diaryEventId")}
new_init = {ae.get("initiativeId"), a3.get("initiativeId")}
chk("diary_has_latest_exact_events", all(x and x in dlinked for x in new_diary), f"{new_diary} not in {sorted(dlinked)}")
chk("diary_stale_old_events_removed", all(x not in dlinked for x in ("evt_560aeba454624e36", "evt_bd5a286dcd844e3f")), str(sorted(dlinked)))
chk("diary_new_lines_have_method_and_no_wrong_old_claim", "время=synthetic_random" in dtxt and "время=synthetic_formula" in dtxt and "метки=label_to_feature" in dtxt and "Метки и сигнал из общего RNG" not in dtxt)
inits = {i.get("id"): i for i in (live["steps"]["initiative_after"]["response"].get("data") or {}).get("initiatives", [])}
chk("initiative_new_queued_with_correct_reason", all(iid in inits and inits[iid].get("status") == "queued" and "метки=label_to_feature" in (inits[iid].get("reason") or "") and ("время=synthetic_random" in (inits[iid].get("reason") or "") or "время=synthetic_formula" in (inits[iid].get("reason") or "")) for iid in new_init if iid), str(new_init))
for tag in ("e92", "3f"):
    log = le if tag == "e92" else l3
    a = ae if tag == "e92" else a3
    ex_text = log[f"explain_{tag}"]["response"].get("text") or ""
    ex_data = log[f"explain_{tag}"]["response"].get("data") or {}
    j_txt = log[f"journal_{tag}"]["response"].get("text") or ""
    chk(f"{tag}_explain_and_journal_expose_scope", all(k in ex_text for k in ("Методика:", "время=", "метки=", "источник=")) and ex_data.get("lastAnalysisDecision") == a.get("decision") and "Методика:" in j_txt and ex_data.get("lastAnalysisTimeOrigin") == a.get("timeOrigin") and ex_data.get("lastAnalysisLabelDependency") == a.get("labelDependency"))

# 7) Full self-chosen live cycle + retraction independent check.
fc = json.loads((REV / "final_cycle" / "final_log.json").read_text(encoding="utf-8"))
gen = fc.get("generated") or {}
chk("cycle_athena_chose_own_question", bool(gen.get("question")) and bool(gen.get("hypothesis")) and bool(gen.get("successCriteria")) and gen.get("provider") == "opencode-go" and bool(gen.get("requestSha256")) and bool(gen.get("responseSha256")))
cyc = fc.get("experimentCycles") or []
chk("cycle_ran_authored_experiments_and_analyzed", len(cyc) >= 1 and all(x.get("experimentId") and x.get("jobId") and (x.get("analyze") or {}).get("ok") for x in cyc), str(len(cyc)))
# audit each cycle result independently and check code evidence/texts
cyc_recalc = []
for x in cyc:
    cnum = x["cycle"]; a = x.get("analysisSummary") or {}
    resfile = REV / "final_cycle" / f"c{cnum}_{x['jobId']}_result.json"
    script_name = (x.get("experiment") or {}).get("scriptName") or ((x.get("experimentId") or "") + ".py")
    script = REV / "final_cycle" / f"c{cnum}_{script_name}"
    okres = resfile.is_file() and script.is_file()
    if okres:
        code = script.read_text(encoding="utf-8")
        ev_ok = all(norm(q) in norm(code) for q in (a.get("codeEvidence") or [])) if a.get("codeEvidence") else True
        cyc_recalc.append({"cycle": cnum, "resultFile": resfile.name, "codeEvidenceMatchesCode": ev_ok,
                           "decision": a.get("decision"), "publishable": a.get("publishable"), "shared": a.get("shared"),
                           "timeOrigin": a.get("timeOrigin"), "labelDependency": a.get("labelDependency"),
                           "verifiedPart": a.get("verifiedPart"),
                           "diaryEventId": a.get("diaryEventId"), "initiativeId": a.get("initiativeId")})
    else:
        cyc_recalc.append({"cycle": cnum, "missing": f"result={resfile.is_file()} script={script is not None}"})
chk("cycle_code_evidence_grounded", all(x.get("codeEvidenceMatchesCode", False) for x in cyc_recalc), str(cyc_recalc))
chk("cycle_unpublishable_cycles_not_delivered", all((x.get("diaryEventId") or x.get("initiativeId") or "") == "" and x.get("shared") is False for x in cyc_recalc if x.get("publishable") is False))
rc = fc.get("retractionCheck") or {}
chk("cycle_retraction_complete", rc.get("forgetOk") is True and rc.get("diaryBeforeContainsAny") is True and rc.get("diaryAfterContainsAny") is False and rc.get("initiativeBeforeContainsAny") is True and rc.get("initiativeAfterOpenAny") is False and rc.get("explainAfterText") == "Проект не найден." and rc.get("journalAfterText") == "Записей проекта нет." and rc.get("sourcesAfterText") == "Источников нет.", str(rc))
(REV / "final_cycle_recalc.json").write_text(json.dumps({"cycles": cyc_recalc, "retraction": rc, "chosen": {k: gen.get(k) for k in ("id", "title", "question", "hypothesis", "successCriteria", "provider", "model", "requestSha256", "responseSha256")}}, ensure_ascii=False, indent=2), encoding="utf-8")

# 8) Roll up.
out = {
    "package": pkg, "install": {"http": inst.get("code"), "response": inst.get("response"), "module": {k: inst.get("module", {}).get(k) for k in ("id", "version", "status", "enabled", "installed")}},
    "health": health, "markerMd5": marker, "coreCommit": core_commit, "coreClean": core_status == "",
    "moduleHeadBeforeCommit": mod_head_before, "moduleChangedFiles": mod_status,
    "jvm": {"suites": suites, "total": total_tests, "failed": total_fail},
    "executor": {"pytest": "ALL EXECUTOR TESTS PASSED" in exec_log, "server": "ALL EXECUTOR SERVER TESTS PASSED" in srv_log},
    "compat": compat,
    "round4": {"outcome": r4.get("outcome"), "allPassed": r4.get("criteriaPassed", {}).get("all_passed"), "candidate": r4.get("candidateBehavior", {}).get("passed"), "candidateTests": r4.get("candidateTests")},
    "hiddenEvaluator": {"passed": he.get("passed"), "total": he.get("total")},
    "hiddenService": svc, "rawLive": raw_checks,
    "exactRecalc": recalc, "finalCycleRecalc": cyc_recalc,
    "checks": checks, "failures": failures, "allChecksOk": all(checks.values()),
}
(REV / "pass2_independent_checks.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("CHECKS", len(checks), "FAILED", len(failures))
for k, v in checks.items():
    if not v: print("FAIL", k)
print("ALL_OK", all(checks.values()))
