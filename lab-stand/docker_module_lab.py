# -*- coding: utf-8 -*-
"""Build one module (for example, one authored by Athena) inside the isolated Docker build stand."""
import argparse, hashlib, json, shutil, tempfile, time, zipfile
from pathlib import Path
import docker_build_stand as d

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CORE = ROOT / "afina-core"
SDK_JAR = CORE / "source/android/app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"


def sha_file(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def build_module(module_dir, out_dir, sdk_jar=SDK_JAR, timeout=600, extra=None):
    module_dir = Path(module_dir).resolve(); out_dir = Path(out_dir); out_dir.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="afina-module-inputs-"))
    try:
        inputs = work / "inputs"; (inputs / "sdk").mkdir(parents=True)
        shutil.copytree(CORE / "scripts/module-build", inputs / "module-build",
                        ignore=shutil.ignore_patterns(".gradle", "build"))
        shutil.copytree(module_dir, inputs / "module", ignore=shutil.ignore_patterns("build", ".gradle"))
        shutil.copy2(sdk_jar, inputs / "sdk" / "classes.jar")
        sdk_sha = sha_file(inputs / "sdk" / "classes.jar")
        build_out = work / "out"
        result = d.module_build(inputs, build_out, timeout=timeout, log_path=out_dir / "build.log")
        # Always preserve JUnit results when Gradle reached the test task so repair
        # diagnostics include the concrete failing assertion (expected/actual).
        test_results = out_dir / "test-results"
        if test_results.exists():
            shutil.rmtree(test_results, ignore_errors=True)
        junit_failure_lines = []
        if (build_out / "test-results").exists():
            shutil.copytree(build_out / "test-results", test_results)
            import xml.etree.ElementTree as ET
            for xf in sorted(test_results.glob("TEST-*.xml")):
                try:
                    root = ET.parse(xf).getroot()
                    for tc in root.findall("testcase"):
                        for bad in list(tc.findall("failure")) + list(tc.findall("error")):
                            msg = (bad.attrib.get("message") or "").strip()
                            text = (bad.text or "").strip().splitlines()
                            junit_failure_lines.append(f"FAIL {tc.attrib.get('classname','')}.{tc.attrib.get('name','')}: {msg or (text[0] if text else 'assertion failed')}")
                except Exception:
                    pass
        if not result["ok"]:
            diag = "\n".join(junit_failure_lines + [result["logTail"]])
            return {"ok": False, "exit": result["exit"], "elapsedSec": result["elapsedSec"],
                    "diagnostics": diag, "sdkSha256": sdk_sha}
        dex = build_out / "classes.dex"
        shutil.copy2(dex, out_dir / "classes.dex")
        junit = d.parse_junit(test_results) if test_results.exists() else {"passed": 0, "failed": 0, "tests": []}
        if junit["failed"] != 0 or junit["passed"] <= 0:
            diag = "\n".join(junit_failure_lines) or ("Tests failed: passed=%d failed=%d" % (junit["passed"], junit["failed"]))
            return {"ok": False, "exit": 1, "elapsedSec": result["elapsedSec"],
                    "diagnostics": diag,
                    "junit": junit, "sdkSha256": sdk_sha}
        manifest_path = module_dir / "manifest.json"
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
        manifest["dexSha256"] = sha_file(dex)
        manifest_text = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
        (out_dir / "manifest.json").write_text(manifest_text, encoding="utf-8", newline="\n")
        zip_path = out_dir / "module.zip"
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("manifest.json", manifest_text.encode("utf-8"))
            z.write(dex, "classes.dex")
        zip_sha = sha_file(zip_path)
        report = {
            "passed": junit["passed"], "failed": junit["failed"], "artifactSha256": zip_sha,
            "tests": [t["name"] for t in junit["tests"]], "suite": manifest.get("id", ""),
            "artifact": {"moduleId": manifest.get("id", ""), "version": manifest.get("version", ""),
                         "dexSha256": manifest["dexSha256"], "zipSha256": zip_sha},
            "sdk": {"classesJarSha256": sdk_sha, "coreVersion": "0.7.33"},
            "build": {"image": d.IMAGE, "network": "none", "capDrop": "ALL", "user": "1000:1000",
                      "memory": "2g", "cpus": "2", "pidsLimit": 512, "inputsMount": "read-only",
                      "dockerSocket": False, "secrets": False, "signed": False},
            "elapsedSec": result["elapsedSec"],
        }
        if extra:
            report["trace"] = extra
        (out_dir / "test-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return {"ok": True, "artifact": str(zip_path), "report": str(out_dir / "test-report.json"),
                "passed": junit["passed"], "failed": junit["failed"], "zipSha256": zip_sha,
                "dexSha256": manifest["dexSha256"], "elapsedSec": result["elapsedSec"], "sdkSha256": sdk_sha}
    finally:
        shutil.rmtree(work, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--module-dir", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--sdk", default=str(SDK_JAR))
    ap.add_argument("--extra-json", default="")
    a = ap.parse_args()
    extra = json.loads(Path(a.extra_json).read_text(encoding="utf-8")) if a.extra_json else None
    r = build_module(a.module_dir, a.out, a.sdk, extra=extra)
    print(json.dumps(r, ensure_ascii=False))


if __name__ == "__main__":
    main()
