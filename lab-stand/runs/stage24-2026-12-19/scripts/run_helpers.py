# -*- coding: utf-8 -*-
"""Compile/run Java harness helpers against the current module JAR and save baseline/final artifacts."""
import hashlib, json, pathlib, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
REV24 = ROOT / "afina-004-artifacts" / "review24"
REV20H = ROOT / "afina-004-artifacts" / "review20" / "harness"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
JAR = ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"
CP = ";".join([
    str(REV24 / "harness"), str(REV20H), str(JAR),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
for src in [REV20H / "FreshHiddenAuditRunner.java", REV24 / "harness" / "ThresholdServiceProbe.java"]:
    r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(src)], capture_output=True)
    if r.returncode != 0:
        sys.stderr.write(r.stderr.decode("utf-8", "replace")); raise SystemExit(r.returncode)

def run_audit(cases_file, out_file):
    r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-cp", CP, "FreshHiddenAuditRunner", str(cases_file)], capture_output=True)
    if r.returncode != 0:
        sys.stderr.write(r.stderr.decode("utf-8", "replace")); raise SystemExit(r.returncode)
    out = {}
    for line in r.stdout.decode("utf-8").splitlines():
        if line.strip().startswith("{"):
            o = json.loads(line); out[o["id"]] = o
    json.dump(out, open(out_file, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    return out

def run_service(cases_file, out_file):
    r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-cp", CP, "ThresholdServiceProbe", str(cases_file)], capture_output=True)
    if r.returncode != 0:
        sys.stderr.write(r.stderr.decode("utf-8", "replace")); raise SystemExit(r.returncode)
    out = {}
    for line in r.stdout.decode("utf-8").splitlines():
        if line.strip().startswith("{"):
            o = json.loads(line); out[o["id"]] = o
    json.dump(out, open(out_file, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    return out

if __name__ == "__main__":
    mode = sys.argv[1] if len(sys.argv) > 1 else "baseline"
    outdir = REV24 / mode
    outdir.mkdir(parents=True, exist_ok=True)
    src_dir = outdir
    if mode == "baseline":
        cases = REV24 / "baseline" / "threshold_cases_input.json"
        allcases = REV24 / "baseline" / "all_review23_cases_input.json"
    else:
        cases = REV24 / "threshold_cases_input.json"
        allcases = REV24 / "all_review23_cases_input.json"
    aud = run_audit(cases, outdir / "audit.json")
    svc = run_service(cases, outdir / "threshold_service.json")
    allaud = run_audit(allcases, outdir / "all_review23_audit.json")
    meta = {"jarSha256": hashlib.sha256(JAR.read_bytes()).hexdigest(), "auditCases": len(aud), "serviceCases": len(svc), "allReview23": len(allaud)}
    json.dump(meta, open(outdir / "meta.json", "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    print(mode, json.dumps(meta, ensure_ascii=False))
    for k in ("threshold_numeric_claim", "threshold_comma", "threshold_invalid", "threshold_malformed_offset"):
        if k in aud:
            a = aud[k]
            print(" AUD", k, {x: a.get(x) for x in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision")}, a.get("blockers"))
        if k in svc:
            s = svc[k]
            print(" SVC", k, "accepted=", s["accepted"], "decision=", s["decision"], "before=", s["before"], "after=", s["after"], "text=", s["text"][:180])
