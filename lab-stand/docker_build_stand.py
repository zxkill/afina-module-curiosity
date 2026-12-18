# -*- coding: utf-8 -*-
"""Isolated Docker build stand for AFINA-004 untrusted/generated code.

Builds run in the locally prepared `afina-lab-build:2026-12-18` image with
--network none, no capabilities, no-new-privileges, non-root uid 1000, pids and
memory/cpu limits. The host exposes only a read-only minimal input directory
(module-build script, sanitized source snapshot, SDK jar). The working copy is
inside the ephemeral container; only selected build/test outputs are copied out.
No working repo, home directory, Android device, signing keys, secrets or Docker
socket are mounted.
"""
import io, json, os, shutil, subprocess, tarfile, tempfile, time, uuid, zipfile
from pathlib import Path

IMAGE = "afina-lab-build:2026-12-18"
ROOT = Path(__file__).resolve().parents[2]
CORE = ROOT / "afina-core"
HERE = Path(__file__).resolve().parent


def run(cmd, timeout=900, cwd=None):
    p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    return p.returncode, p.stdout.decode("utf-8", "replace")


def docker_base(name):
    return [
        "docker", "run", "--name", name, "--network", "none", "--cap-drop", "ALL",
        "--security-opt", "no-new-privileges", "--pids-limit", "512",
        "--memory", "2g", "--cpus", "2", "--user", "1000:1000",
        "-v", "{INPUTS}:/inputs:ro",
        IMAGE, "bash", "-lc",
    ]


def docker_cp(container, src, dst):
    p = subprocess.run(["docker", "cp", f"{container}:{src}", str(dst)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return p.returncode == 0


def docker_rm(name):
    subprocess.run(["docker", "rm", "-f", name], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def module_build(inputs_dir, out_dir, timeout=600, log_path=None):
    """Run module-build test moduleDex in Docker. inputs_dir has module-build/, module/, sdk/classes.jar."""
    inputs_dir = Path(inputs_dir).resolve(); out_dir = Path(out_dir); out_dir.mkdir(parents=True, exist_ok=True)
    name = "afina-build-" + uuid.uuid4().hex[:10]
    cmd_tpl = docker_base(name)
    cmd = [c.replace("{INPUTS}", str(inputs_dir)) for c in cmd_tpl]
    script = (
        "set -o pipefail; mkdir -p /work && cd /work && "
        "cp -a /inputs/module-build /work/module-build && cp -a /inputs/module /work/module && "
        "HOME=/tmp GRADLE_USER_HOME=/opt/gradle-home /opt/gradle-8.7/bin/gradle --offline --no-daemon "
        "-p /work/module-build -PmoduleDir=/work/module -PcoreSdk=/inputs/sdk/classes.jar "
        "-PbuildToolsVersion=37.0.0 test moduleDex"
    )
    cmd.append(script)
    t0 = time.time()
    try:
        rc, out = run(cmd, timeout=timeout)
    except subprocess.TimeoutExpired:
        rc, out = 124, "DOCKER_BUILD_TIMEOUT"
    elapsed = round(time.time() - t0, 1)
    if log_path:
        Path(log_path).write_text(out, encoding="utf-8")
    out_dir.mkdir(parents=True, exist_ok=True)
    dex_ok = docker_cp(name, "/work/module/build/dex/classes.dex", out_dir / "classes.dex")
    if not dex_ok and (out_dir / "classes.dex").exists():
        try: (out_dir / "classes.dex").unlink()
        except Exception: pass
    # Copy diagnostics/results even when tests failed so a known pre-existing test
    # failure is distinguishable from a compile/DEX failure.
    for sub, dstname in [("/work/module/build/test-results/test", "test-results"),
                         ("/work/module/build/libs", "libs")]:
        dst = out_dir / dstname
        if dst.exists():
            shutil.rmtree(dst, ignore_errors=True)
        if not docker_cp(name, sub, dst) and dst.exists():
            shutil.rmtree(dst, ignore_errors=True)
    docker_rm(name)
    return {"ok": rc == 0 and dex_ok, "exit": rc, "elapsedSec": elapsed,
            "logTail": out[-4000:] if rc != 0 else out[-800:],
            "dexPath": str(out_dir / "classes.dex") if dex_ok else ""}


def parse_junit(test_results_dir):
    import xml.etree.ElementTree as ET
    tests = []
    d = Path(test_results_dir)
    for f in sorted(d.glob("TEST-*.xml")):
        r = ET.parse(f).getroot()
        for tc in r.findall("testcase"):
            bad = tc.find("failure") is not None or tc.find("error") is not None
            tests.append({"class": tc.attrib.get("classname", ""), "name": tc.attrib.get("name", ""), "passed": not bad})
    passed = sum(1 for t in tests if t["passed"])
    failed = len(tests) - passed
    return {"tests": tests, "passed": passed, "failed": failed}


def core_snapshot_inputs(ref, out_inputs, candidate_patch_fn=None, work_parent=None):
    """Create a sanitized tracked source snapshot via git archive for a Core build."""
    out_inputs = Path(out_inputs)
    if out_inputs.exists():
        shutil.rmtree(out_inputs)
    out_inputs.mkdir(parents=True)
    archive = out_inputs / "snapshot.zip"
    rc = subprocess.run(["git", "-C", str(CORE), "archive", "--format=zip", ref, "-o", str(archive)],
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if rc.returncode != 0:
        raise RuntimeError("git archive failed: " + rc.stdout.decode("utf-8", "replace"))
    import zipfile as zf
    with zf.ZipFile(archive) as z:
        z.extractall(out_inputs / "core")
    archive.unlink()
    return out_inputs / "core"


def core_build(inputs_dir, out_dir, timeout=900, warm=False, log_path=None, network=False):
    """Run :app:testDebugUnitTest :app:assembleDebug in Docker on an isolated source snapshot.
    inputs_dir/core contains sanitized source tree; no host writable mounts."""
    inputs_dir = Path(inputs_dir).resolve(); out_dir = Path(out_dir); out_dir.mkdir(parents=True, exist_ok=True)
    name = "afina-core-build-" + uuid.uuid4().hex[:10]
    cmd = [c.replace("{INPUTS}", str(inputs_dir)) for c in docker_base(name)]
    cmd = [c for c in cmd]
    # memory/cpu for Android/Kotlin build
    for i, c in enumerate(cmd):
        if c == "--memory": cmd[i + 1] = "4g"
        if c == "--cpus": cmd[i + 1] = "2"
    if network:
        cmd.remove("--network"); cmd.remove("none")
    script = (
        "set -o pipefail; mkdir -p /work && cp -a /inputs/core/. /work/ && cd /work/source/android && "
        "HOME=/tmp GRADLE_USER_HOME=/opt/gradle-home /opt/gradle-8.7/bin/gradle --no-daemon "
        "-Pandroid.aapt2FromMavenOverride=/opt/android/build-tools/34.0.0/aapt2 "
        ":app:testDebugUnitTest :app:assembleDebug"
    )
    if not network:
        script = script.replace("/opt/gradle-8.7/bin/gradle --no-daemon", "/opt/gradle-8.7/bin/gradle --offline --no-daemon")
    cmd.append(script)
    t0 = time.time()
    try:
        rc, out = run(cmd, timeout=timeout)
    except subprocess.TimeoutExpired:
        rc, out = 124, "DOCKER_CORE_BUILD_TIMEOUT"
    elapsed = round(time.time() - t0, 1)
    if log_path:
        Path(log_path).write_text(out, encoding="utf-8")
    apk_ok = False; jar_ok = False
    if rc == 0:
        apk_ok = docker_cp(name, "/work/source/android/app/build/outputs/apk/debug/app-debug.apk", out_dir / "app-debug.apk")
        docker_cp(name, "/work/source/android/app/build/test-results/testDebugUnitTest", out_dir / "test-results")
        docker_cp(name, "/work/source/android/app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar", out_dir / "classes.jar")
        jar_ok = (out_dir / "classes.jar").is_file()
    docker_rm(name)
    return {"ok": rc == 0 and apk_ok and jar_ok, "exit": rc, "elapsedSec": elapsed,
            "logTail": out[-5000:] if rc != 0 else out[-800:],
            "apkPath": str(out_dir / "app-debug.apk") if apk_ok else "",
            "classesJar": str(out_dir / "classes.jar") if jar_ok else ""}


if __name__ == "__main__":
    print(json.dumps({"image": IMAGE, "core": str(CORE)}))
