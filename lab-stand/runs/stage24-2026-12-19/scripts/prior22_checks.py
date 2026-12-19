# -*- coding: utf-8 -*-
"""Re-run prior section-22 hidden evaluator/service harnesses against the current built jar without touching review22 files."""
import json, pathlib, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
R22 = ROOT / "afina-004-artifacts" / "review22"
R24 = ROOT / "afina-004-artifacts" / "review24"
H20 = ROOT / "afina-004-artifacts" / "review20" / "harness"
H22 = R22 / "harness"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
JAR = ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"
CP = ";".join([
    str(H20), str(H22), str(JAR),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
for src in [H20 / "FreshHiddenAuditRunner.java", H22 / "Stage22HiddenServiceRunner.java"]:
    r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(src)], capture_output=True)
    assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
cases_file = R22 / "pass2_hidden_cases.json"
# Evaluator check with independent original review22 expectations.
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
    o = rows[cid]; exp = case["expect"]; checks = {}
    for f in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision"):
        if f in exp: checks[f] = (o[f] == exp[f])
    for needle in exp.get("blockerContains", []):
        checks[f"blocker:{needle}"] = any(needle in b for b in o["blockers"])
    for name, val in exp.get("verified", {}).items():
        checks[f"verified:{name}"] = (name in o["verified"] and abs(o["verified"][name] - val) <= 1e-9)
    if exp.get("dataBlockersEmpty"): checks["dataBlockersEmpty"] = (len(o["dataBlockers"]) == 0)
    if exp.get("dataBlockersNonEmpty"): checks["dataBlockersNonEmpty"] = (len(o["dataBlockers"]) > 0)
    audit = json.loads(o["auditJson"])
    checks["schema3"] = (audit.get("audit_schema") == 3)
    checks["dataBlockersConsistent"] = (audit.get("data_blockers") == o["dataBlockers"])
    passed = all(checks.values())
    results[cid] = {"passed": passed, "failedChecks": [k for k, v in checks.items() if not v]}
    if not passed: failures.append({"id": cid, "failed": results[cid]["failedChecks"], "actual": o, "expected": exp})
out = {"total": len(cases), "passed": len(cases) - len(failures), "failed": len(failures), "results": results, "failures": failures}
(R24 / "pass1_prior22_hidden_results.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("prior22 hidden evaluator:", out["passed"], "/", out["total"], "failed", out["failed"])
if failures: print(json.dumps(failures, ensure_ascii=False, indent=1)[:4000])

r2 = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                     "-cp", CP, "Stage22HiddenServiceRunner", str(cases_file)], capture_output=True)
svc_txt = r2.stdout.decode("utf-8", "replace").strip()
svc = json.loads(svc_txt) if svc_txt.startswith("{") else {"ok": False, "raw": svc_txt, "stderr": r2.stderr.decode("utf-8", "replace")}
(R24 / "pass1_prior22_service.json").write_text(json.dumps(svc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("prior22 service:", json.dumps(svc, ensure_ascii=False)[:1000])
if r2.returncode != 0 or not svc.get("ok"): sys.exit(1)
