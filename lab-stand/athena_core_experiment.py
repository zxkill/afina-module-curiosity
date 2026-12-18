# -*- coding: utf-8 -*-
"""AFINA-004 part 4.7: build two isolated copies of Core from a tracked source
snapshot (baseline 0.7.32 vs candidate 0.7.33), compare the compiled endpoint
wait policy on the same synthetic held-out sequences, verify module manifest
compatibility and package build-bound artifacts for a proposal.

No .git, secrets, signing keys, local.properties, network or working Core build
outputs are copied into the stands. Gradle runs offline with its dependency
cache and the installed Android SDK/JDK as read-only toolchains. APKs are debug
signed by the isolated Android toolchain, never by the official release key.
"""
import argparse, difflib, hashlib, json, os, re, shutil, subprocess, sys, tempfile, time, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CORE = ROOT / "afina-core"
TMP_ROOT = Path(r"C:\Users\zxkil\AppData\Local\Temp\opencode")

EXTRACT_JAVA = r'''import java.lang.reflect.*;
import java.util.*;
public class ExtractDefault {
  public static void main(String[] a) throws Exception {
    Class<?> c = Class.forName("dev.afina.core.storage.SettingsRegistry");
    Field f = c.getDeclaredField("DEFS"); f.setAccessible(true);
    List<?> defs = (List<?>) f.get(null);
    for (Object d : defs) {
      Method k = d.getClass().getMethod("getKey");
      if ("wake_end_silence_ms".equals(k.invoke(d))) {
        Method g = d.getClass().getMethod("getDefault");
        System.out.println(g.invoke(d));
      }
    }
  }
}
'''

VALIDATE_JAVA = r'''import java.lang.reflect.*;
import java.nio.file.*;
public class ValidateManifests {
  public static void main(String[] a) throws Exception {
    Class<?> mm = Class.forName("dev.afina.core.integrations.ModuleManifests");
    Object inst = mm.getField("INSTANCE").get(null);
    Method parse = mm.getMethod("parse", String.class);
    Method validate = mm.getMethod("validate", Class.forName("dev.afina.core.integrations.ModuleManifest"));
    int ok = 0, bad = 0;
    for (String path : a) {
      String text = new String(Files.readAllBytes(Paths.get(path)), "UTF-8");
      try {
        Object m = parse.invoke(inst, text);
        Object v = validate.invoke(inst, m);
        boolean good = (Boolean) v.getClass().getMethod("getOk").invoke(v);
        if (good) { ok++; System.out.println("OK " + path); }
        else { bad++; System.out.println("BAD " + path + " " + v.getClass().getMethod("getErrors").invoke(v)); }
      } catch (Throwable t) { bad++; System.out.println("ERR " + path + " " + t); }
    }
    System.out.println("SUMMARY ok=" + ok + " bad=" + bad);
    if (bad > 0) System.exit(1);
  }
}
'''

CANDIDATE_TEST = '''package dev.afina.core.wake

import dev.afina.core.storage.SettingDef
import dev.afina.core.storage.SettingsRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class WakeEndSilenceLabTest {
    @Test fun candidateDefaultEndSilenceIs1800ms() {
        val field = SettingsRegistry::class.java.getDeclaredField("DEFS")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val defs = field.get(null) as List<SettingDef>
        val def = defs.first { it.key == "wake_end_silence_ms" }
        assertEquals("1800", def.default)
    }
}
'''


def sha_bytes(b):
    return hashlib.sha256(b).hexdigest()


def sha_file(p):
    return sha_bytes(Path(p).read_bytes())


def tree_sha(root):
    h = hashlib.sha256()
    for p in sorted(Path(root).rglob("*")):
        if p.is_file():
            rel = p.relative_to(root).as_posix()
            h.update(rel.encode("utf-8")); h.update(b"\0"); h.update(sha_file(p).encode()); h.update(b"\n")
    return h.hexdigest()


def run(cmd, cwd, env, log_path):
    with open(log_path, "w", encoding="utf-8", errors="replace") as log:
        p = subprocess.run(cmd, cwd=str(cwd), env=env, stdout=log, stderr=subprocess.STDOUT, text=True)
    return p.returncode


def find_jar(cache, pattern):
    hits = sorted(cache.rglob(pattern))
    if not hits:
        raise SystemExit("jar not found in Gradle cache: " + pattern)
    return str(hits[-1])


def make_rows(seed, prefix):
    rows = []
    for i in range(12):
        kind = i % 3
        if kind == 0:
            pause = 1300 + ((i * 37 + seed * 11) % 201)   # 1300..1500 ms internal pause
        elif kind == 1:
            pause = 0
        else:
            pause = 850 + ((i * 23 + seed * 7) % 201)     # 850..1050 ms
        speech1 = 280 + (i * 13 + seed) % 90
        speech2 = 300 + (i * 17 + seed) % 110
        segments = [speech1]
        flags = [1]
        if pause:
            segments.append(pause); flags.append(0)
        segments.append(speech2); flags.append(1)
        true_end = sum(segments)
        segments.append(4000); flags.append(0)  # trailing silence after true end
        rows.append({"id": f"{prefix}{i}", "segments_ms": segments, "speech_flags": flags, "true_end_ms": true_end})
    return rows


def run_variant(rows, wait_ms):
    # Same rule as the synthetic experiment: any internal silence >= wait before
    # the true phrase end is a premature stop; latency is the wait window itself.
    false_stops = 0
    for row in rows:
        t = 0
        for seg, flag in zip(row["segments_ms"], row["speech_flags"]):
            t += seg
            if flag == 0 and t >= row["true_end_ms"]:
                break
            if flag == 0 and seg >= wait_ms and t < row["true_end_ms"]:
                false_stops += 1
                break
    return {"false_stops": false_stops, "latency_ms": float(wait_ms), "cases": len(rows)}


def compile_java(name, source, work, classpath, java_home):
    src = work / "harness" / (name + ".java")
    src.parent.mkdir(parents=True, exist_ok=True)
    src.write_text(source, encoding="ascii")
    rc = subprocess.run([str(Path(java_home) / "bin/javac.exe"), "-cp", classpath, "-d", str(work / "harness"), str(src)],
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if rc.returncode != 0:
        raise SystemExit("harness compile failed: " + rc.stdout)
    return str(work / "harness")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(HERE / "runs" / "core-2026-12-18"))
    ap.add_argument("--artifacts", default=str(ROOT / "afina-004-artifacts" / "core-2026-12-18"))
    ap.add_argument("--ref", default="HEAD")
    ap.add_argument("--candidate-version", default="0.7.33")
    args = ap.parse_args()
    out = Path(args.out); artifacts = Path(args.artifacts)
    out.mkdir(parents=True, exist_ok=True); artifacts.mkdir(parents=True, exist_ok=True)
    java_home = os.environ.get("JAVA_HOME") or r"C:\Program Files\Android\Android Studio\jbr"
    android_home = os.environ.get("ANDROID_HOME") or str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk")
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME") or (Path.home() / ".gradle"))
    cache = gradle_home / "caches" / "modules-2" / "files-2.1"
    libs = {
        "kotlin": find_jar(cache, "kotlin-stdlib-1.9.24.jar"),
        "ser_json": find_jar(cache, "kotlinx-serialization-json-jvm-1.6.3.jar"),
        "ser_core": find_jar(cache, "kotlinx-serialization-core-jvm-1.6.3.jar"),
    }
    android_jar = str(Path(android_home) / "platforms/android-35/android.jar")

    work = Path(tempfile.mkdtemp(prefix="afina-core-lab-", dir=str(TMP_ROOT)))
    print("work", work, flush=True)
    base_commit = subprocess.run(["git", "-C", str(CORE), "rev-parse", args.ref], capture_output=True, text=True, check=True).stdout.strip()
    archive = work / "snapshot.zip"
    subprocess.run(["git", "-C", str(CORE), "archive", "--format=zip", args.ref, "-o", str(archive)], check=True)
    baseline = work / "baseline"; candidate = work / "candidate"
    baseline.mkdir()
    with zipfile.ZipFile(archive) as z:
        z.extractall(baseline)
    shutil.copytree(baseline, candidate)
    base_tree_sha = tree_sha(baseline)

    # Candidate patch: change real Core endpoint wait default 1200 -> 1800 ms, bump version,
    # add a test proving the compiled candidate default.
    settings_rel = Path("source/android/app/src/main/java/dev/afina/core/storage/SettingsRegistry.kt")
    gradle_rel = Path("source/android/app/build.gradle.kts")
    original_settings = (baseline / settings_rel).read_text(encoding="utf-8")
    needle = ('"wake_end_silence_ms", SettingGroup.WAKE, SettingType.INT, "Пауза до конца мысли",\n'
              '                "Сколько тишины ждать, прежде чем начать выполнение. Короткие паузы внутри фразы не обрывают команду.",\n'
              '                "1200", min = 500.0, max = 3000.0, step = 100.0, unit = "мс"')
    if original_settings.count(needle) != 1:
        raise SystemExit("baseline wake_end_silence_ms default pattern not unique")
    candidate_settings = original_settings.replace(needle, needle.replace('"1200", min', '"1800", min'))
    (candidate / settings_rel).write_text(candidate_settings, encoding="utf-8")
    orig_gradle = (baseline / gradle_rel).read_text(encoding="utf-8")
    cand_gradle = orig_gradle.replace("versionCode = 109", "versionCode = 110").replace('versionName = "0.7.32"', f'versionName = "{args.candidate_version}"')
    if cand_gradle == orig_gradle:
        raise SystemExit("version bump did not apply")
    (candidate / gradle_rel).write_text(cand_gradle, encoding="utf-8")
    test_rel = Path("source/android/app/src/test/java/dev/afina/core/wake/WakeEndSilenceLabTest.kt")
    (candidate / test_rel).write_text(CANDIDATE_TEST, encoding="utf-8")
    candidate_tree_sha = tree_sha(candidate)
    cat_paths = [settings_rel, gradle_rel, test_rel]
    diff = []
    for rel in cat_paths:
        a = (baseline / rel).read_text(encoding="utf-8").splitlines() if (baseline / rel).is_file() else []
        b = (candidate / rel).read_text(encoding="utf-8").splitlines()
        diff += list(difflib.unified_diff(a, b, fromfile="a/" + rel.as_posix(), tofile="b/" + rel.as_posix(), lineterm=""))
    diff_text = "\n".join(diff) + "\n"
    (out / "candidate.patch").write_text(diff_text, encoding="utf-8")
    patch_sha = sha_bytes(diff_text.encode("utf-8"))

    # Snapshot module manifests into the work dir for the compatibility check.
    manifest_snapshot = work / "manifests"; manifest_snapshot.mkdir()
    module_manifest_paths = []
    for repo in ("afina-module-curiosity", "afina-module-memory", "afina-module-tasks", "afina-module-experiments",
                 "afina-module-weather", "afina-module-email", "afina-module-shopping"):
        src = ROOT / repo / "manifest.json"
        packaged = ROOT / repo / "build/release/manifest.json"
        if packaged.is_file():
            src = packaged
        if src.is_file():
            dst = manifest_snapshot / (repo + ".json")
            shutil.copy2(src, dst)
            module_manifest_paths.append(str(dst))

    env = dict(os.environ)
    for key in list(env):
        if key.startswith("AFINA_"):
            env.pop(key, None)
    env["JAVA_HOME"] = java_home
    env["ANDROID_HOME"] = android_home
    env["GRADLE_OPTS"] = "-Dorg.gradle.daemon=false"
    env["ANDROID_USER_HOME"] = str(work / "android-user-home")

    variants = {}
    for name, stand, version in (("baseline", baseline, "0.7.32"), ("candidate", candidate, args.candidate_version)):
        t0 = time.time()
        env["ANDROID_USER_HOME"] = str(work / ("android-user-home-" + name))
        gradlew = stand / "source/android/gradlew.bat"
        log_path = work / f"build-{name}.log"
        rc = run([str(gradlew), "--offline", "--no-daemon", ":app:testDebugUnitTest", ":app:assembleDebug"],
                 stand / "source/android", env, log_path)
        if rc != 0:
            tail = log_path.read_text(encoding="utf-8", errors="replace")[-5000:]
            print(tail); raise SystemExit(f"{name} build failed rc={rc}")
        elapsed = round(time.time() - t0, 1)
        apk = stand / "source/android/app/build/outputs/apk/debug/app-debug.apk"
        classes_jar = stand / "source/android/app/build/intermediates/compile_app_classes_jar/debug/bundleDebugClassesToCompileJar/classes.jar"
        if not apk.is_file() or not classes_jar.is_file():
            raise SystemExit(f"{name} build outputs missing")
        # Parse JUnit XML results from the isolated build.
        import xml.etree.ElementTree as ET
        tests = []; failed = 0
        for xml in sorted((stand / "source/android/app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")):
            root = ET.parse(xml).getroot()
            for tc in root.findall("testcase"):
                bad = tc.find("failure") is not None or tc.find("error") is not None
                if bad: failed += 1
                tests.append({"class": tc.attrib.get("classname", ""), "name": tc.attrib.get("name", ""), "passed": not bad})
        passed = sum(1 for t in tests if t["passed"])
        if failed != 0 or passed <= 0:
            raise SystemExit(f"{name} tests failed: {passed}/{failed}")
        cp = ";".join([str(classes_jar), libs["kotlin"], libs["ser_json"], libs["ser_core"], android_jar])
        harness_dir = compile_java("ExtractDefault", EXTRACT_JAVA, work, cp, java_home)
        r = subprocess.run([str(Path(java_home) / "bin/java.exe"), "-cp", harness_dir + ";" + cp, "ExtractDefault"],
                           capture_output=True, text=True)
        if r.returncode != 0:
            raise SystemExit("ExtractDefault failed: " + r.stdout + r.stderr)
        threshold = int(r.stdout.strip().splitlines()[-1])
        # Module manifest compatibility against this build's compiled SDK classes.
        vharness = compile_java("ValidateManifests", VALIDATE_JAVA, work, cp, java_home)
        vr = subprocess.run([str(Path(java_home) / "bin/java.exe"), "-cp", vharness + ";" + cp, "ValidateManifests"] + module_manifest_paths,
                            capture_output=True, text=True)
        if vr.returncode != 0:
            raise SystemExit(f"{name} module compatibility failed:\n{vr.stdout}\n{vr.stderr}")
        manifest_ok = len([l for l in vr.stdout.splitlines() if l.startswith("OK ")])
        apk_sha = sha_file(apk)
        build_manifest = {
            "kind": "core", "version": version, "variant": name,
            "sourceCommit": base_commit[:7] if name == "baseline" else base_commit[:7] + "+candidate",
            "baselineCommit": base_commit[:7], "patchSha256": patch_sha if name == "candidate" else "",
            "modulesCompatible": True, "compatibleModuleManifestsChecked": manifest_ok,
            "artifactSha256": apk_sha, "classesJarSha256": sha_file(classes_jar),
            "sourceSnapshotSha256": base_tree_sha if name == "baseline" else candidate_tree_sha,
            "endpointWaitMs": threshold,
            "build": {"network": "offline", "debugSigned": True, "officialSigningKeyUsed": False,
                      "toolchain": "JDK 17 (Android Studio JBR) + Android SDK 35 + Gradle offline cache",
                      "sourceIsolation": "tracked git archive snapshot; no .git, secrets, local.properties or working build outputs"},
            "tests": {"passed": passed, "failed": failed},
            "elapsedSec": elapsed,
        }
        # Pack artifact zip with build-manifest.json and binary core.apk.
        zip_path = artifacts / f"{name}-core.zip"
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("build-manifest.json", json.dumps(build_manifest, ensure_ascii=False, indent=2))
            z.write(apk, "core.apk")
        zip_sha = sha_file(zip_path)
        report = {
            "passed": passed, "failed": failed, "artifactSha256": zip_sha,
            "variant": name, "version": version, "suite": "core-testDebugUnitTest",
            "tests": [f"{t['class']}.{t['name']}" for t in tests],
            "artifact": {"apkSha256": apk_sha, "zipSha256": zip_sha, "classesJarSha256": build_manifest["classesJarSha256"]},
            "moduleManifests": {"checked": manifest_ok, "allValid": True},
            "endpointWaitMs": threshold,
            "isolation": build_manifest["build"],
        }
        (out / f"{name}-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (out / f"{name}-build-manifest.json").write_text(json.dumps(build_manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        variants[name] = {
            "version": version, "threshold": threshold, "passed": passed, "failed": failed,
            "apkSha256": apk_sha, "zipSha256": zip_sha, "zipPath": str(zip_path), "reportPath": str(out / f"{name}-report.json"),
            "buildManifestPath": str(out / f"{name}-build-manifest.json"), "elapsedSec": elapsed,
            "classesJarSha256": build_manifest["classesJarSha256"],
        }
        print(f"{name} done: threshold={threshold} tests={passed} elapsed={elapsed}s apkSha={apk_sha[:12]} zipSha={zip_sha[:12]}", flush=True)

    train = make_rows(7, "tr")
    heldout = make_rows(42, "ho")
    base_t = variants["baseline"]["threshold"]; cand_t = variants["candidate"]["threshold"]
    base_metrics = {**run_variant(heldout, base_t), "train_false_stops": run_variant(train, base_t)["false_stops"]}
    cand_metrics = {**run_variant(heldout, cand_t), "train_false_stops": run_variant(train, cand_t)["false_stops"]}
    # Public metrics used by curiosity_update compare: only common numeric metrics.
    b_pub = {"false_stops": base_metrics["false_stops"], "latency_ms": base_metrics["latency_ms"]}
    c_pub = {"false_stops": cand_metrics["false_stops"], "latency_ms": cand_metrics["latency_ms"]}
    improvements = []; regressions = []
    for k in sorted(b_pub):
        if c_pub[k] < b_pub[k]:
            improvements.append(f"{k}: {b_pub[k]} -> {c_pub[k]}")
        elif c_pub[k] > b_pub[k]:
            regressions.append(f"{k}: {b_pub[k]} -> {c_pub[k]}")
    tradeoff = (f"Компромисс: преждевременных остановок {b_pub['false_stops']} → {c_pub['false_stops']} "
                f"ценой роста задержки ожидания {b_pub['latency_ms']} → {c_pub['latency_ms']} мс. "
                "Задержка равна порогу ожидания, взятому из скомпилированной сборки; это синтетический порог, "
                "а не измерение отклика Core или телефона. Проверка на телефоне ещё предстоит.")
    comparison = {
        "baselineLabel": "Core 0.7.32 (wake_end_silence_ms=1200)", "candidateLabel": f"Core {args.candidate_version} (wake_end_silence_ms=1800)",
        "baselineThresholdMs": base_t, "candidateThresholdMs": cand_t,
        "baselineMetrics": b_pub, "candidateMetrics": c_pub,
        "baselineFull": base_metrics, "candidateFull": cand_metrics,
        "improvements": improvements, "regressions": regressions, "tradeoff": tradeoff,
        "comparable": True, "phoneChecksPending": True,
        "latencyNote": "latency_ms equals the compiled wait threshold by construction; not measured Core/phone response latency",
        "builds": variants,
    }
    (out / "comparison.json").write_text(json.dumps(comparison, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    summary = {"baselineCommit": base_commit, "candidateVersion": args.candidate_version,
               "baseline": variants["baseline"], "candidate": variants["candidate"],
               "comparison": comparison, "moduleManifestsChecked": len(module_manifest_paths),
               "workDirRemoved": False}
    shutil.rmtree(work, ignore_errors=True)
    summary["workDirRemoved"] = True
    (out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"out": str(out), "artifacts": str(artifacts), "baseline": variants["baseline"]["zipSha256"],
                      "candidate": variants["candidate"]["zipSha256"], "improvements": improvements,
                      "regressions": regressions}, ensure_ascii=False))


if __name__ == "__main__":
    main()
