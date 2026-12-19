# -*- coding: utf-8 -*-
"""Final-jar reproduction of section-24 audit/service checks, all 92 review23 cases and 52 review21 cases."""
import hashlib, json, pathlib, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
R24 = ROOT / "afina-004-artifacts" / "review24"
R22 = ROOT / "afina-004-artifacts" / "review22"
R21 = ROOT / "afina-004-artifacts" / "review21"
R23 = ROOT / "afina-004-artifacts" / "review23"
H20 = ROOT / "afina-004-artifacts" / "review20" / "harness"
H24 = R24 / "harness"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
JAR = ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"
CP = ";".join([
    str(H20), str(H24), str(JAR),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
OUT = R24 / "final"; OUT.mkdir(parents=True, exist_ok=True)
for src in [H20 / "FreshHiddenAuditRunner.java", H24 / "ThresholdServiceProbe.java"]:
    r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(src)], capture_output=True)
    assert r.returncode == 0, r.stderr.decode("utf-8", "replace")

def run_audit(cases_file, out_file):
    r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-cp", CP, "FreshHiddenAuditRunner", str(cases_file)], capture_output=True)
    assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
    out = {}
    for line in r.stdout.decode("utf-8").splitlines():
        if line.strip().startswith("{"):
            o = json.loads(line); out[o["id"]] = o
    out_file.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return out

def run_service(cases_file, out_file):
    r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-cp", CP, "ThresholdServiceProbe", str(cases_file)], capture_output=True)
    assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
    out = {}
    for line in r.stdout.decode("utf-8").splitlines():
        if line.strip().startswith("{"):
            o = json.loads(line); out[o["id"]] = o
    out_file.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return out

def sha(p): return hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest()
review23_before = {p.name: sha(p) for p in (R23 / "audit.json", R23 / "threshold_service.json")}

aud = run_audit(R24 / "threshold_cases_input.json", OUT / "audit.json")
svc = run_service(R24 / "threshold_cases_input.json", OUT / "threshold_service.json")
all_final = run_audit(R24 / "all_review23_cases_input.json", OUT / "all_review23_audit.json")
meta = {"jarSha256": sha(JAR), "dexSha256": sha(ROOT / "afina-module-curiosity" / "build" / "dex" / "classes.dex"),
        "manifest": json.loads((ROOT / "afina-module-curiosity" / "manifest.json").read_text(encoding="utf-8")).get("version"),
        "auditCases": len(aud), "serviceCases": len(svc), "allReview23": len(all_final)}
(OUT / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

# Compare all 92 review23 cases baseline (old jar) -> final.
base_all = json.loads((R24 / "baseline" / "all_review23_audit.json").read_text(encoding="utf-8"))
fields = ("canConfirm", "publishable", "criterionPassed", "recommendedDecision")
diff = []
for cid in sorted(all_final):
    b = base_all[cid]; n = all_final[cid]
    changed = {f: {"before": b.get(f), "after": n.get(f)} for f in fields if b.get(f) != n.get(f)}
    if changed:
        diff.append({"id": cid, "changed": changed, "beforeBlockers": b.get("blockers"), "afterBlockers": n.get("blockers"),
                     "afterConflictDetected": json.loads(n["auditJson"]).get("conflict_detected")})
(OUT / "review23_diff.json").write_text(json.dumps({"total": len(all_final), "changedCount": len(diff), "changed": diff}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

# Compare review23 threshold service baseline -> final.
base_svc = json.loads((R24 / "baseline" / "threshold_service.json").read_text(encoding="utf-8"))
svc_diff = {}
for cid, b in base_svc.items():
    n = svc[cid]
    svc_diff[cid] = {"beforeAccepted": b["accepted"], "afterAccepted": n["accepted"], "beforeDecision": b["decision"], "afterDecision": n["decision"],
                     "beforeAfter": b["after"], "afterAfter": n["after"], "beforeTextHasConfirm": "подтверждено" in b.get("text", ""),
                     "afterTextHasConfirm": "подтверждено" in n.get("text", ""), "afterErrorCode": n.get("errorCode")}
(OUT / "threshold_service_diff.json").write_text(json.dumps(svc_diff, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

# Review21 52 cases on final jar.
review21 = json.loads((R21 / "audit.json").read_text(encoding="utf-8-sig"))
r21_input = OUT / "review21_cases_input.json"
r21_input.write_text(json.dumps({cid: {"result": c["result"]} for cid, c in review21["cases"].items()}, ensure_ascii=False), encoding="utf-8")
r21_new = run_audit(r21_input, OUT / "review21_audit_after.json")
r21_changes = []
for cid, c in review21["cases"].items():
    old = json.loads(c["audit"]) if isinstance(c.get("audit"), str) else (c.get("audit") or {})
    old_summary = {"canConfirm": old.get("can_confirm"), "publishable": old.get("publishable"),
                   "criterionPassed": old.get("criterion_passed"), "recommendedDecision": old.get("recommended_decision")}
    new_summary = {k: r21_new[cid].get(k) for k in fields}
    if old_summary != new_summary:
        r21_changes.append({"id": cid, "old": old_summary, "new": new_summary})
(OUT / "review21_summary.json").write_text(json.dumps({"total": len(r21_new), "changed": r21_changes}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

review23_after = {p.name: sha(p) for p in (R23 / "audit.json", R23 / "threshold_service.json")}
report = {"meta": meta, "review23Changed": [d["id"] for d in diff],
          "review23OriginalsUnchanged": review23_before == review23_after,
          "review23OriginalHashes": review23_before, "review23HashesAfter": review23_after,
          "serviceSummary": svc_diff, "review21Changed": [c["id"] for c in r21_changes],
          "review21Total": len(r21_new)}
(OUT / "repro_summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(json.dumps({"meta": meta, "review23Changed": report["review23Changed"], "originalsUnchanged": report["review23OriginalsUnchanged"],
                  "review21Changed": report["review21Changed"], "review21Total": report["review21Total"]}, ensure_ascii=False))
for cid in ("threshold_numeric_claim", "threshold_comma", "threshold_invalid", "threshold_malformed_offset", "threshold_strict", "threshold_valid_offset"):
    a = aud[cid]
    print(" AUD", cid, {x: a[x] for x in fields}, a["blockers"])
    s = svc[cid]
    print(" SVC", cid, "accepted=", s["accepted"], "decision=", s["decision"], "before=", s["before"], "after=", s["after"],
          "textHasConfirm=", "подтверждено" in s.get("text", ""), "err=", s.get("errorCode"))
