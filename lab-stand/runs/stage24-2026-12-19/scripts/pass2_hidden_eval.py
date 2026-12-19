# -*- coding: utf-8 -*-
"""Run fresh hidden section-24 evaluator cases against the built jar and compare independent expectations."""
import json, pathlib, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
REV = ROOT / "afina-004-artifacts" / "review24"
H = ROOT / "afina-004-artifacts" / "review20" / "harness"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
CP = ";".join([
    str(H), str(REV / "harness"), str(ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(H / "FreshHiddenAuditRunner.java")], capture_output=True)
assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
cases_file = REV / "pass2_hidden_cases.json"
r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", CP, "FreshHiddenAuditRunner", str(cases_file)], capture_output=True)
assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
rows = {}
for line in r.stdout.decode("utf-8").splitlines():
    if line.strip().startswith("{"):
        o = json.loads(line); rows[o["id"]] = o
cases = json.loads(cases_file.read_text(encoding="utf-8"))
results = {}; failures = []
for cid, case in cases.items():
    o = rows[cid]; exp = case["expect"]
    checks = {}
    for f in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision"):
        if f in exp:
            checks[f] = (o[f] == exp[f])
    audit0 = json.loads(o["auditJson"])
    if "conflictDetected" in exp:
        checks["conflictDetected"] = (audit0.get("conflict_detected") == exp["conflictDetected"])
    for needle in exp.get("blockerContains", []):
        checks[f"blocker:{needle}"] = any(needle in b for b in o["blockers"])
    for name, val in exp.get("verified", {}).items():
        checks[f"verified:{name}"] = (name in o["verified"] and abs(o["verified"][name] - val) <= 1e-9)
    if exp.get("dataBlockersEmpty"):
        checks["dataBlockersEmpty"] = (len(o["dataBlockers"]) == 0)
    if exp.get("dataBlockersNonEmpty"):
        checks["dataBlockersNonEmpty"] = (len(o["dataBlockers"]) > 0)
    audit = json.loads(o["auditJson"])
    checks["schema3"] = (audit.get("audit_schema") == 3)
    checks["verifiedMetrics"] = isinstance(audit.get("verified_metrics"), dict)
    checks["metricChecks"] = isinstance(audit.get("metric_checks"), dict)
    checks["dataBlockersConsistent"] = (audit.get("data_blockers") == o["dataBlockers"])
    passed = all(checks.values())
    results[cid] = {"passed": passed, "checks": checks, "actual": {k: o[k] for k in (
        "canConfirm", "publishable", "criterionPassed", "recommendedDecision", "blockers", "dataBlockers", "verified")}}
    if not passed:
        failures.append({"id": cid, "failedChecks": [k for k, v in checks.items() if not v], "actual": results[cid]["actual"], "expected": exp})
out = {"total": len(cases), "passed": len(cases) - len(failures), "failed": len(failures), "results": results, "failures": failures}
(REV / "pass2_hidden_evaluator_results.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(f"PASS2 hidden evaluator: {out['passed']}/{out['total']} passed, {out['failed']} failed")
if failures:
    print(json.dumps(failures, ensure_ascii=False, indent=1)[:9000])
    sys.exit(1)
