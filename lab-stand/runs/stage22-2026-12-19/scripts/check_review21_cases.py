# -*- coding: utf-8 -*-
"""Run updated evaluator on all 52 review21 cases and summarize behavior changes."""
import json, pathlib, subprocess, sys
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
REV = ROOT / "afina-004-artifacts" / "review22"
H = ROOT / "afina-004-artifacts" / "review20" / "harness"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
CP = ";".join([
    str(H), str(ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP, str(H / "FreshHiddenAuditRunner.java")], capture_output=True)
assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
review21 = json.loads((ROOT / "afina-004-artifacts/review21/audit.json").read_text(encoding="utf-8-sig"))
inp = REV / "review21_cases_input.json"
inp.write_text(json.dumps({cid: {"result": c["result"]} for cid, c in review21["cases"].items()}, ensure_ascii=False), encoding="utf-8")
r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", CP, "FreshHiddenAuditRunner", str(inp)], capture_output=True)
assert r.returncode == 0, r.stderr.decode("utf-8", "replace")
new = {}
for line in r.stdout.decode("utf-8").splitlines():
    if line.strip().startswith("{"):
        o = json.loads(line); new[o["id"]] = o
changes = []
for cid, c in review21["cases"].items():
    old = json.loads(c["audit"]) if isinstance(c.get("audit"), str) else c.get("audit") or {}
    n = new[cid]
    def old_field(k):
        if k in old: return old[k]
        return None
    old_summary = {
        "canConfirm": old.get("can_confirm"), "publishable": old.get("publishable"),
        "criterionPassed": old.get("criterion_passed"), "recommendedDecision": old.get("recommended_decision"),
    }
    new_summary = {k: n.get(k) for k in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision")}
    if old_summary != new_summary:
        changes.append({"id": cid, "old": old_summary, "new": new_summary, "newBlockers": n.get("blockers")[:8], "newDataBlockers": n.get("dataBlockers")[:8]})
out = {"total": len(new), "changed": changes, "results": new}
(REV / "review21_audit_after.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
print("total", len(new), "changed", len(changes))
for ch in changes:
    print(ch["id"], "OLD", ch["old"], "NEW", ch["new"], "BL", ch["newBlockers"][:4])
for cid in ("fp_incorrect", "ratio_fp_incorrect", "fp_honest_win", "ratio_fp_honest_win", "honest_worse", "hidden_honest_falsification", "valid", "fpr_reduction_honest"):
    n = new[cid]
    print("CASE", cid, {k: n.get(k) for k in ("canConfirm", "publishable", "criterionPassed", "recommendedDecision", "conflictDetected") if k in n}, n.get("blockers")[:6])
