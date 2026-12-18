# -*- coding: utf-8 -*-
"""AFINA-004 section 11 core lab: isolated Docker builds, Athena-proposed patch,
independent behavior evaluation of compiled Core classes, and existing module
compatibility builds (tests + DEX) against both versions.

Subcommands:
  prepare  -- create baseline snapshot/build/evaluation and patch-request.json
  finalize -- apply Athena patch JSON, build candidate, evaluate, package, compare
"""
import argparse, concurrent.futures, difflib, hashlib, json, os, shutil, subprocess, sys, tempfile, time, zipfile
from pathlib import Path
import docker_build_stand as d
import core_behavior_eval as be

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CORE = ROOT / "afina-core"
DATA = HERE / "data"
TMP = Path(r"C:\Users\zxkil\AppData\Local\Temp\opencode")


def sha_bytes(b): return hashlib.sha256(b).hexdigest()
def sha_file(p): return sha_bytes(Path(p).read_bytes())


def snapshot_tree(root):
    h = hashlib.sha256()
    for p in sorted(Path(root).rglob("*")):
        if p.is_file():
            rel = p.relative_to(root).as_posix()
            h.update(rel.encode()); h.update(b"\0"); h.update(sha_file(p).encode()); h.update(b"\n")
    return h.hexdigest()


def state_path(out): return Path(out) / "state.json"


def prepare(args):
    out = Path(args.out); artifacts = Path(args.artifacts)
    out.mkdir(parents=True, exist_ok=True); artifacts.mkdir(parents=True, exist_ok=True)
    cases = DATA / "stop_phrase_eval.json"; criteria = DATA / "core_criteria.md"
    dataset_sha = sha_file(cases); criteria_sha = sha_file(criteria)
    base_commit = subprocess.run(["git", "-C", str(CORE), "rev-parse", args.base_ref], capture_output=True, text=True, check=True).stdout.strip()
    work = TMP / ("afina-core-lab2-" + time.strftime("%Y%m%d-%H%M%S"))
    work.mkdir(parents=True)
    baseline_inputs = work / "baseline-inputs"; baseline_core = d.core_snapshot_inputs(args.base_ref, baseline_inputs)
    base_snapshot_sha = snapshot_tree(baseline_core)
    baseline_out = artifacts / "build-baseline"; baseline_out.mkdir(parents=True, exist_ok=True)
    reuse = None
    if args.reuse_baseline and (Path(args.reuse_baseline) / "classes.jar").is_file():
        for f in ["app-debug.apk", "classes.jar"]:
            shutil.copy2(Path(args.reuse_baseline) / f, baseline_out / f)
        if (Path(args.reuse_baseline) / "test-results").exists():
            shutil.copytree(Path(args.reuse_baseline) / "test-results", baseline_out / "test-results", dirs_exist_ok=True)
        if Path(args.reuse_baseline_log).is_file():
            shutil.copy2(args.reuse_baseline_log, out / "build-baseline.log")
        reuse = True
    if not reuse:
        build = d.core_build(baseline_inputs, baseline_out, timeout=900, log_path=out / "build-baseline.log")
        if not build["ok"]:
            raise SystemExit("baseline Docker build failed: " + build["logTail"][-1500:])
    if not (baseline_out / "test-results").exists():
        raise SystemExit("baseline test-results missing")
    junit = d.parse_junit(baseline_out / "test-results")
    baseline_eval = be.evaluate(baseline_out / "classes.jar", cases, work_dir=work / "eval-baseline")
    (out / "baseline-behavior.json").write_text(json.dumps(baseline_eval, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    state = {
        "baseRef": args.base_ref, "baseCommit": base_commit, "workDir": str(work),
        "baselineCore": str(baseline_core), "baselineInputs": str(baseline_inputs),
        "baselineBuildDir": str(baseline_out), "baselineSnapshotSha256": base_snapshot_sha,
        "datasetSha256": dataset_sha, "criteriaSha256": criteria_sha,
        "baselineTests": {"passed": junit["passed"], "failed": junit["failed"]},
        "baselineBehavior": {"passed": baseline_eval["passed"], "failed": baseline_eval["failed"],
                             "falseNegatives": baseline_eval["falseNegatives"], "falsePositives": baseline_eval["falsePositives"]},
    }
    state_path(out).write_text(json.dumps(state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    source = (baseline_core / "source/android/app/src/main/java/dev/afina/core/wake/StopPhrase.kt").read_text(encoding="utf-8")
    problem = (
        "StopPhrase.matches не распознаёт короткие разговорные команды остановки речи «перестань», «Афина, перестань», "
        "«отстань», «помолчи», «умолкни», «хватит уже», «замолчи уже». Нужно расширить распознавание этих коротких команд, "
        "не принимая за остановку обычные команды, вопросы с словом «стоп», отрицания («не стоп», «не перестань…»), "
        "эхо ответа Афины и длинные фразы. Изменение — только в StopPhrase.kt, без сети/файлов/рефлексии/новых зависимостей."
    )
    request = {
        "filePath": "source/android/app/src/main/java/dev/afina/core/wake/StopPhrase.kt",
        "problem": problem,
        "criteria": criteria.read_text(encoding="utf-8")[:3500],
        "source": source,
        "datasetSha256": dataset_sha, "criteriaSha256": criteria_sha,
    }
    (out / "patch-request.json").write_text(json.dumps(request, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"prepared": True, "baseCommit": base_commit, "baselineTests": state["baselineTests"],
                      "baselineBehavior": state["baselineBehavior"], "datasetSha256": dataset_sha,
                      "criteriaSha256": criteria_sha, "patchRequest": str(out / "patch-request.json")}, ensure_ascii=False))


def module_compat_inputs(work, name, core_jar):
    inp = work / ("compat-" + name)
    if inp.exists(): shutil.rmtree(inp, ignore_errors=True)
    (inp / "sdk").mkdir(parents=True)
    shutil.copytree(CORE / "scripts/module-build", inp / "module-build", ignore=shutil.ignore_patterns(".gradle", "build"))
    mod_root = ROOT / ("afina-module-" + name)
    mod = inp / "module"
    # Only source + manifest (never build output, git, signing keys or secrets)
    if (mod_root / "src").exists(): shutil.copytree(mod_root / "src", mod / "src")
    if (mod_root / "manifest.json").exists(): shutil.copy2(mod_root / "manifest.json", mod / "manifest.json")
    shutil.copy2(core_jar, inp / "sdk/classes.jar")
    return inp


COMPAT_MODULES = ["curiosity", "email", "experiments", "memory", "shopping", "tasks", "weather"]


def run_compat(work, variant, core_jar, out_dir):
    results = {}
    out_dir = Path(out_dir); out_dir.mkdir(parents=True, exist_ok=True)
    def one(name):
        inp = module_compat_inputs(work / ("compat-" + variant + "-" + name), name, core_jar)
        o = Path(tempfile.mkdtemp(prefix="compat-out-" + variant + "-" + name + "-"))
        r = d.module_build(inp, o, timeout=600, log_path=out_dir / f"{name}.log")
        dex_built = (o / "classes.dex").is_file()
        has_junit = (o / "test-results").exists()
        j = d.parse_junit(o / "test-results") if has_junit else {"passed": 0, "failed": 0, "tests": []}
        module_tests = list((inp / "module/src/test").rglob("*.kt")) if (inp / "module/src/test").exists() else []
        # Compiling+dexing a module without JUnit sources (for instance shopping) is valid;
        # modules with tests must produce a JUnit result (pass or known baseline failure).
        return name, {"ok": dex_built, "dexBuilt": dex_built, "taskExit": r["exit"],
                      "passed": j["passed"], "failed": j["failed"],
                      "tests": [t["name"] for t in j.get("tests", []) if t["passed"]],
                      "failedTests": [f"{t['class']}.{t['name']}" for t in j.get("tests", []) if not t["passed"]],
                      "elapsedSec": r["elapsedSec"],
                      "testTaskValid": (not module_tests) or (has_junit and (j["passed"] + j["failed"]) > 0),
                      "diagnostics": "" if (dex_built and r["exit"] == 0) else r["logTail"][-800:]}
    # Two containers at a time to stay bounded.
    with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
        for name, res in ex.map(one, COMPAT_MODULES):
            results[name] = res
            print("compat", variant, name, "ok=", res["ok"], "tests", res["passed"], "/", res["failed"], flush=True)
    return results


def criterion_eval(baseline, candidate, candidate_tests_failed, module_compat):
    targets = [r for r in candidate["cases"] if r["group"] == "target_improvement"]
    controls = [r for r in candidate["cases"] if r["group"] == "baseline_control"]
    safety = [r for r in candidate["cases"] if r["group"] == "safety"]
    def no_new_failures(name):
        b = module_compat["baseline"].get(name, {})
        c = module_compat["candidate"].get(name, {})
        return (c.get("ok") and c.get("dexBuilt") and c.get("testTaskValid") and
                set(c.get("failedTests", [])) <= set(b.get("failedTests", [])) and
                (not c.get("failedTests") or set(c.get("failedTests", [])) == set(b.get("failedTests", []))) and
                c.get("passed", 0) >= b.get("passed", 0))
    new_fail = []
    for variant in module_compat.values():
        for name, v in variant.items():
            if not (v.get("ok") and v.get("dexBuilt") and v.get("testTaskValid")):
                new_fail.append(name + ":build_or_test_task")
    for name in COMPAT_MODULES:
        if not no_new_failures(name):
            new_fail.append(name + ":test_regression")
    checks = {
        "candidate_core_tests_pass": candidate_tests_failed == 0,
        "all_target_commands_recognized": all(r["actual"] for r in targets),
        "target_count": len(targets),
        "target_recognized": sum(1 for r in targets if r["actual"]),
        "baseline_controls_preserved": all(r["actual"] for r in controls),
        "safety_no_false_accepts": all(not r["actual"] for r in safety),
        "safety_false_accepts": sum(1 for r in safety if r["actual"]),
        "module_compat_all_ok": len(new_fail) == 0,
        "module_compat_issues": new_fail,
        "module_compat_modules": list(COMPAT_MODULES),
        "module_preexisting_failures": {
            name: {"baseline": module_compat["baseline"].get(name, {}).get("failedTests", []),
                   "candidate": module_compat["candidate"].get(name, {}).get("failedTests", [])}
            for name in COMPAT_MODULES
            if module_compat["candidate"].get(name, {}).get("failedTests")
        },
    }
    checks["all_passed"] = all([checks["candidate_core_tests_pass"], checks["all_target_commands_recognized"],
        checks["baseline_controls_preserved"], checks["safety_no_false_accepts"], checks["module_compat_all_ok"]])
    return checks


def finalize(args):
    out = Path(args.out); artifacts = Path(args.artifacts)
    state = json.loads(state_path(out).read_text(encoding="utf-8"))
    work = Path(state["workDir"]); baseline_core = Path(state["baselineCore"])
    patch_resp = json.loads(Path(args.patch_json).read_text(encoding="utf-8"))
    meta = patch_resp.get("meta", {})
    data = patch_resp.get("data", patch_resp)
    attempt = args.attempt
    # Copy baseline snapshot to candidate.
    cand_core = work / "candidate-core"
    if cand_core.exists(): shutil.rmtree(cand_core, ignore_errors=True)
    shutil.copytree(baseline_core, cand_core)
    target_rel = str(data.get("file", "")).replace("\\", "/").lstrip("/")
    old = data.get("oldSnippet", ""); new = data.get("newSnippet", "")
    if ".." in target_rel.split("/") or not target_rel.startswith("source/android/"):
        diag = "patch target outside allowed Core source: " + target_rel
        (out / f"attempt-{attempt}-application.json").write_text(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    target = cand_core / target_rel
    if not target.is_file():
        diag = "target file missing: " + target_rel
        (out / f"attempt-{attempt}-application.json").write_text(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    original_bytes = target.read_bytes()
    original = original_bytes.decode("utf-8").replace("\r\n", "\n")
    old_n = old.replace("\r\n", "\n"); new_n = new.replace("\r\n", "\n")
    count = original.count(old_n) if old_n else 0
    if count != 1:
        diag = f"oldSniplet must occur exactly once in {target_rel}; found {count}"
        (out / f"attempt-{attempt}-application.json").write_text(json.dumps({"ok": False, "diagnostics": diag, "oldSnippet": old_n}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    patched = original.replace(old_n, new_n, 1)
    target.write_bytes(patched.encode("utf-8"))
    diff = list(difflib.unified_diff(original.splitlines(), patched.splitlines(),
                                     fromfile="a/" + target_rel, tofile="b/" + target_rel, lineterm=""))
    patch_text = "\n".join(diff) + "\n"
    patch_bytes = patch_text.encode("utf-8")
    patch_file = out / f"attempt-{attempt}-candidate.patch"
    patch_file.write_bytes(patch_bytes)
    patch_sha = sha_bytes(patch_bytes)
    cand_snapshot_sha = snapshot_tree(cand_core)
    app = {"ok": True, "target": target_rel, "rationale": data.get("rationale", ""),
           "predictedTests": data.get("predictedTests", ""), "patchFile": str(patch_file),
           "patchSha256": patch_sha, "patchSha256Normalized": sha_bytes(patch_text.replace("\r\n", "\n").encode("utf-8")),
           "candidateSnapshotSha256": cand_snapshot_sha}
    (out / f"attempt-{attempt}-application.json").write_text(json.dumps(app, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    # Build candidate in Docker stand.
    cand_inputs = work / f"candidate-inputs-{attempt}"
    if cand_inputs.exists(): shutil.rmtree(cand_inputs, ignore_errors=True)
    cand_inputs.mkdir(parents=True)
    shutil.copytree(cand_core, cand_inputs / "core")
    cand_out = artifacts / f"build-candidate-attempt-{attempt}"; cand_out.mkdir(parents=True, exist_ok=True)
    build = d.core_build(cand_inputs, cand_out, timeout=900, log_path=out / f"attempt-{attempt}-build-candidate.log")
    if not build["ok"]:
        diag = "candidate build failed: " + build["logTail"][-2500:]
        (out / f"attempt-{attempt}-build-result.json").write_text(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(json.dumps({"ok": False, "stage": "build", "diagnostics": diag[-1500:]}, ensure_ascii=False)); return 2
    junit = d.parse_junit(cand_out / "test-results")
    cand_eval = be.evaluate(cand_out / "classes.jar", DATA / "stop_phrase_eval.json", work_dir=work / f"eval-candidate-{attempt}")
    baseline_eval = json.loads((out / "baseline-behavior.json").read_text(encoding="utf-8"))
    (out / f"attempt-{attempt}-candidate-behavior.json").write_text(json.dumps(cand_eval, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    # Module compatibility tests/DEX against both Core SDK builds.
    if args.reuse_baseline_compat and Path(args.reuse_baseline_compat).is_file():
        prev = json.loads(Path(args.reuse_baseline_compat).read_text(encoding="utf-8"))
        compat_base = prev["moduleCompatBaseline"]
        print("compat baseline reused from", args.reuse_baseline_compat, flush=True)
    else:
        compat_base = run_compat(work, f"baseline-{attempt}", Path(state["baselineBuildDir"]) / "classes.jar", artifacts / f"compat-baseline-{attempt}")
    compat_cand = run_compat(work, f"candidate-{attempt}", cand_out / "classes.jar", artifacts / f"compat-candidate-{attempt}")
    checks = criterion_eval(baseline_eval, cand_eval, junit["failed"], {"baseline": compat_base, "candidate": compat_cand})
    # Package both core archives.
    def core_zip(variant, build_dir, version, source_commit, patch_sha_val, tests):
        apk = Path(build_dir) / "app-debug.apk"; jar = Path(build_dir) / "classes.jar"
        if not apk.is_file():
            raise SystemExit("missing apk " + str(apk))
        apk_sha = sha_file(apk)
        manifest = {
            "kind": "core", "version": version, "variant": variant, "sourceCommit": source_commit,
            "baselineCommit": state["baseCommit"][:7], "patchSha256": patch_sha_val,
            "modulesCompatible": checks["module_compat_all_ok"], "compatibleModuleManifestsChecked": len(COMPAT_MODULES),
            "artifactSha256": apk_sha, "classesJarSha256": sha_file(jar),
            "sourceSnapshotSha256": state["baselineSnapshotSha256"] if variant == "baseline" else app["candidateSnapshotSha256"],
            "build": {"network": "none", "docker": True, "image": d.IMAGE, "capDrop": "ALL",
                      "user": "1000:1000", "memory": "4g", "cpus": "2", "pidsLimit": 512,
                      "inputsMount": "read-only", "dockerSocket": False, "officialSigningKeyUsed": False,
                      "sourceIsolation": "git archive snapshot copied inside container; no host writable mount"},
            "tests": tests,
            "behavior": {"total": (baseline_eval if variant == "baseline" else cand_eval)["total"],
                         "passed": (baseline_eval if variant == "baseline" else cand_eval)["passed"],
                         "failed": (baseline_eval if variant == "baseline" else cand_eval)["failed"]},
        }
        zp = Path(args.artifacts) / f"{variant}-core-attempt{attempt}.zip"
        with zipfile.ZipFile(zp, "w", zipfile.ZIP_DEFLATED) as z:
            z.writestr("build-manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2))
            z.write(apk, "core.apk")
        zip_sha = sha_file(zp)
        report = {
            "passed": tests["passed"], "failed": tests["failed"], "artifactSha256": zip_sha,
            "variant": variant, "version": version, "suite": "core-testDebugUnitTest",
            "tests": [f"{t['class']}.{t['name']}" for t in tests.get("tests", [])] if isinstance(tests, dict) else [],
            "artifact": {"apkSha256": apk_sha, "zipSha256": zip_sha, "classesJarSha256": manifest["classesJarSha256"]},
            "behavior": manifest["behavior"],
            "build": manifest["build"],
            "patchSha256": patch_sha_val,
        }
        (out / f"{variant}-report-attempt{attempt}.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        (out / f"{variant}-build-manifest-attempt{attempt}.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return {"version": version, "zipPath": str(zp), "zipSha256": zip_sha, "apkSha256": apk_sha,
                "classesJarSha256": manifest["classesJarSha256"], "reportPath": str(out / f"{variant}-report-attempt{attempt}.json"),
                "testsPassed": tests["passed"], "testsFailed": tests["failed"]}
    base_tests = d.parse_junit(Path(state["baselineBuildDir"]) / "test-results")
    cand_tests = junit
    base_art = core_zip("baseline", Path(state["baselineBuildDir"]), "0.7.33", state["baseCommit"][:7], "", base_tests)
    cand_art = core_zip("candidate", cand_out, "0.7.34", state["baseCommit"][:7] + "+athena-patch", patch_sha, cand_tests)
    summary = {
        "outcome": "accepted_lab_candidate" if checks["all_passed"] else "rejected_or_negative_result",
        "criteriaPassed": checks, "attempt": attempt,
        "baseCommit": state["baseCommit"], "datasetSha256": state["datasetSha256"], "criteriaSha256": state["criteriaSha256"],
        "baselineBehavior": baseline_eval, "candidateBehavior": cand_eval,
        "baselineTests": {"passed": base_tests["passed"], "failed": base_tests["failed"]},
        "candidateTests": {"passed": cand_tests["passed"], "failed": cand_tests["failed"]},
        "moduleCompatBaseline": compat_base, "moduleCompatCandidate": compat_cand,
        "patch": app, "athena": meta, "baselineArtifact": base_art, "candidateArtifact": cand_art,
        "build": {"dockerImage": d.IMAGE, "network": "none", "hostWritableMounts": False, "officialSigningKeyUsed": False},
    }
    (out / f"summary-attempt-{attempt}.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"ok": True, "outcome": summary["outcome"], "criteria": checks,
                      "baseline": f'{baseline_eval["passed"]}/{baseline_eval["total"]}',
                      "candidate": f'{cand_eval["passed"]}/{cand_eval["total"]}',
                      "patchSha256": patch_sha, "candidateZip": cand_art["zipSha256"],
                      "summary": str(out / f"summary-attempt-{attempt}.json")}, ensure_ascii=False))
    return 0 if checks["all_passed"] else 3


def main():
    ap = argparse.ArgumentParser(); sp = ap.add_subparsers(dest="cmd", required=True)
    p = sp.add_parser("prepare"); p.add_argument("--out", required=True); p.add_argument("--artifacts", required=True)
    p.add_argument("--base-ref", default="HEAD"); p.add_argument("--reuse-baseline", default=""); p.add_argument("--reuse-baseline-log", default="")
    f = sp.add_parser("finalize"); f.add_argument("--out", required=True); f.add_argument("--artifacts", required=True)
    f.add_argument("--patch-json", required=True); f.add_argument("--attempt", type=int, default=1)
    f.add_argument("--reuse-baseline-compat", default="")
    a = ap.parse_args()
    if a.cmd == "prepare": prepare(a)
    else: sys.exit(finalize(a))


if __name__ == "__main__":
    main()
