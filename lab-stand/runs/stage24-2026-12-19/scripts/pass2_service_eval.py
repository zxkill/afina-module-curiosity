# -*- coding: utf-8 -*-
"""Compile/run the fresh hidden section-24 service/reanalysis runner and save its result."""
import json, pathlib, subprocess, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
REV = ROOT / "afina-004-artifacts" / "review24"
JDK = pathlib.Path(r"C:\Program Files\Android\Android Studio\jbr")
K = pathlib.Path(r"C:\Users\zxkil\.gradle\caches\modules-2\files-2.1")
CP = ";".join([
    str(REV / "harness"), str(ROOT / "afina-module-curiosity" / "build" / "libs" / "afina-module.jar"),
    str(K / r"org.jetbrains.kotlin\kotlin-stdlib\1.9.24\9928532f12c66ad816a625b3f9984f8368ca6d2b\kotlin-stdlib-1.9.24.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-json-jvm\1.6.3\2241746853abf04073e3ab0dcd9e6729d363b313\kotlinx-serialization-json-jvm-1.6.3.jar"),
    str(K / r"org.jetbrains.kotlinx\kotlinx-serialization-core-jvm\1.6.3\6b6c17d0312ba7192893adea9d52959941d0119b\kotlinx-serialization-core-jvm-1.6.3.jar"),
])
r = subprocess.run([str(JDK / "bin" / "javac.exe"), "-encoding", "UTF-8", "-cp", CP,
                    str(REV / "harness" / "Stage24HiddenServiceRunner.java")], capture_output=True)
if r.returncode != 0:
    sys.stderr.write(r.stderr.decode("utf-8", "replace")); raise SystemExit(r.returncode)
r = subprocess.run([str(JDK / "bin" / "java.exe"), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-cp", CP, "Stage24HiddenServiceRunner", str(REV / "pass2_service_cases.json")], capture_output=True)
stdout = r.stdout.decode("utf-8", "replace"); stderr = r.stderr.decode("utf-8", "replace")
line = next((l for l in stdout.splitlines() if l.strip().startswith("{")), None)
if line is None:
    print("NO OUTPUT rc=", r.returncode, stderr[:3000]); raise SystemExit(1)
obj = json.loads(line)
(REV / "pass2_service_results.json").write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("PASS2 hidden service:", "OK" if obj.get("ok") else "FAILED", "checks=", obj.get("checks"))
if not obj.get("ok"):
    print(obj.get("error")); print(stderr[:3000]); raise SystemExit(1)
for k in ("validText", "validDiary", "validInitiative", "negativeText", "negativeDiary", "negativeInitiative"):
    print(k, "=", obj[k][:240])
