# -*- coding: utf-8 -*-
"""AFINA-004 round 4: frozen independent StopPhrase evaluation set for empty and
speaking answers, negative results for baseline/round-2/round-3 candidates, and
Docker build/test/eval of a revision proposed by Athena via revise_patch.

Hidden round-4 cases and labels are never put into the model request.
"""
import argparse, difflib, hashlib, json, shutil, sys, tempfile, time, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CORE = ROOT / "afina-core"
DATA = HERE / "data"
TMP = Path(r"C:\Users\zxkil\AppData\Local\Temp\opencode")
ROUND4_DATASET = DATA / "stop_phrase_round4_eval.json"
ROUND4_CRITERIA = DATA / "core_criteria_round4.md"
ROUND3_DATASET = DATA / "stop_phrase_round3_eval.json"
ROUND2 = HERE / "runs" / "core2-2026-12-18"
ROUND3 = HERE / "runs" / "core3-2026-12-19"

import docker_build_stand as d
import core_behavior_eval as be
import athena_core_lab as acl


def sha_bytes(b): return hashlib.sha256(b).hexdigest()
def sha_file(p): return sha_bytes(Path(p).read_bytes())


def snapshot_tree(root):
    h = hashlib.sha256()
    for p in sorted(Path(root).rglob("*")):
        if p.is_file():
            rel = p.relative_to(root).as_posix()
            h.update(rel.encode()); h.update(b"\0"); h.update(sha_file(p).encode()); h.update(b"\n")
    return h.hexdigest()


def load_json(p):
    return json.loads(Path(p).read_text(encoding="utf-8"))


def write_json(p, obj):
    p = Path(p); p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(obj, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def prepare(args):
    out = Path(args.out); artifacts = Path(args.artifacts)
    out.mkdir(parents=True, exist_ok=True); artifacts.mkdir(parents=True, exist_ok=True)
    dataset_sha = sha_file(ROUND4_DATASET); criteria_sha = sha_file(ROUND4_CRITERIA)
    round2_state = load_json(ROUND2 / "state.json")
    round2_summary = load_json(ROUND2 / "summary-attempt-3.json")
    round3_state = load_json(ROUND3 / "round3_prepare_state.json")
    round3_summary = load_json(ROUND3 / "round3-attempt-9-summary.json")
    base_jar = HERE / "runs" / "core2-2026-12-18" / "artifacts" / "build-baseline" / "classes.jar"
    round2_jar = HERE / "runs" / "core2-2026-12-18" / "artifacts" / "build-candidate-attempt-3" / "classes.jar"
    round3_jar = HERE / "runs" / "core3-2026-12-19" / "artifacts" / "build-candidate-round3-attempt-9" / "classes.jar"
    if not base_jar.is_file() or not round2_jar.is_file() or not round3_jar.is_file():
        raise SystemExit(f"baseline/round2/round3 classes.jar missing: {base_jar} {round2_jar} {round3_jar}")
    work = TMP / ("afina-core-round4-" + time.strftime("%Y%m%d-%H%M%S"))
    work.mkdir(parents=True)
    baseline_eval = be.evaluate(base_jar, ROUND4_DATASET, work_dir=work / "eval-baseline")
    round2_eval = be.evaluate(round2_jar, ROUND4_DATASET, work_dir=work / "eval-round2")
    round3_eval = be.evaluate(round3_jar, ROUND4_DATASET, work_dir=work / "eval-round3")
    write_json(out / "round4_baseline_behavior.json", baseline_eval)
    write_json(out / "round4_round2_candidate_behavior.json", round2_eval)
    write_json(out / "round4_round3_candidate_behavior.json", round3_eval)
    round3_resp = load_json(ROUND3 / "round3_attempt9_response.json")
    prev_patch = {k: round3_resp.get(k) for k in ("file", "oldSnippet", "newSnippet", "rationale") if k in round3_resp}
    source_path = Path(round2_state["baselineCore"]) / "source/android/app/src/main/java/dev/afina/core/wake/StopPhrase.kt"
    if not source_path.is_file():
        raise SystemExit("baseline source snapshot missing: " + str(source_path))
    source = source_path.read_text(encoding="utf-8")
    problem = (
        "Кандидат раунда 3 исправил ложные срабатывания на близких словах, но его общее условие `token in EXACT` "
        "срабатывает независимо от переданного набора слов: точные новые команды ошибочно считаются словами-паразитами (filler), "
        "поэтому фильтр эха отбрасывает их при непустом ответе Афины, а отдельная частица «уже» сама вызывает остановку. "
        "Нужно разделить точные новые команды, обращения/префиксы и частицы: новые команды должны точно распознаваться как стоп-слова "
        "и при пустом, и при непустом ответе, не считаться filler'ом и не отбрасываться эхом; «уже» — только точная частица рядом с командой, "
        "сама по себе не стоп; старые слова сохраняют нечёткое распознавание и защиту от отрицаний/эха/лимита токенов. "
        "Изменение — только в StopPhrase.kt, без сети/файлов/рефлексии/новых зависимостей."
    )
    diagnostics = (
        "Публичная проверка раздела 15: все 29 положительных строк прежнего набора при answer=\"\" дают 29/29, "
        "а при answer=\"Завтра встреча в девять утра\" — только 14/29; базовая версия даёт 10/29 в обоих режимах. "
        "Пропущены формы «перестань», «отстань», «помолчи», «умолкни» с вежливыми вариантами. "
        "Отдельное «уже» при пустом ответе ошибочно даёт остановку. "
        "Ранее известные регрессии раздела 13 («переставь», «Афина, переставь», «переставьте», «Афина, переставь пожалуйста», «помоли») "
        "тоже должны оставаться false. Проверь обе ситуации (пустой answer и speaking-answer), настоящее эхо, отрицания, похожие/незнакомые фразы "
        "и разные ответы; самостоятельно придумай 4 новых близких контрпримера с answer и проверь по коду, что патч их различает."
    )
    request = {
        "filePath": "source/android/app/src/main/java/dev/afina/core/wake/StopPhrase.kt",
        "problem": problem,
        "criteria": ROUND4_CRITERIA.read_text(encoding="utf-8"),
        "previousPatchJson": json.dumps(prev_patch, ensure_ascii=False),
        "diagnostics": diagnostics,
        "source": source,
    }
    write_json(out / "round4_revise_request.json", request)
    state = {
        "baseCommit": round2_state["baseCommit"],
        "baselineCore": round2_state["baselineCore"],
        "baselineBuildDir": str(base_jar.parent),
        "workDir": str(work),
        "datasetPath": str(ROUND4_DATASET), "datasetSha256": dataset_sha,
        "criteriaPath": str(ROUND4_CRITERIA), "criteriaSha256": criteria_sha,
        "baselineClassesJar": str(base_jar), "baselineClassesJarSha256": sha_file(base_jar),
        "round2CandidateClassesJar": str(round2_jar), "round2CandidateClassesJarSha256": sha_file(round2_jar),
        "round3CandidateClassesJar": str(round3_jar), "round3CandidateClassesJarSha256": sha_file(round3_jar),
        "round2DatasetSha256": round2_state["datasetSha256"],
        "round3DatasetSha256": round3_state["datasetSha256"],
        "round3CandidateBehaviorOnOldDataset": {"passed": round3_summary["candidateBehavior"]["passed"],
                                                "total": round3_summary["candidateBehavior"]["total"]},
        "baselineBehavior": {"passed": baseline_eval["passed"], "total": baseline_eval["total"],
                             "falseNegatives": baseline_eval["falseNegatives"], "falsePositives": baseline_eval["falsePositives"]},
        "round2CandidateBehavior": {"passed": round2_eval["passed"], "total": round2_eval["total"],
                                    "falseNegatives": round2_eval["falseNegatives"], "falsePositives": round2_eval["falsePositives"],
                                    "failedCaseIds": [c["id"] for c in round2_eval["cases"] if not c["ok"]]},
        "round3CandidateBehavior": {"passed": round3_eval["passed"], "total": round3_eval["total"],
                                    "falseNegatives": round3_eval["falseNegatives"], "falsePositives": round3_eval["falsePositives"],
                                    "failedCaseIds": [c["id"] for c in round3_eval["cases"] if not c["ok"]]},
        "frozenBeforeRevisionRequest": True,
        "requestSha256": sha_bytes((out / "round4_revise_request.json").read_bytes()),
    }
    write_json(out / "round4_prepare_state.json", state)
    print(json.dumps({
        "prepared": True, "datasetSha256": dataset_sha, "criteriaSha256": criteria_sha,
        "baseline": f'{baseline_eval["passed"]}/{baseline_eval["total"]}',
        "round2Candidate": f'{round2_eval["passed"]}/{round2_eval["total"]}',
        "round3Candidate": f'{round3_eval["passed"]}/{round3_eval["total"]}',
        "round3PositiveAnswer": f'{sum(1 for c in round3_eval["cases"] if c["group"]=="positive_answer" and c["ok"])}/29',
        "round3PositiveEmpty": f'{sum(1 for c in round3_eval["cases"] if c["group"]=="positive_empty" and c["ok"])}/29',
        "round3FailedCaseIds": state["round3CandidateBehavior"]["failedCaseIds"],
        "requestSha256": state["requestSha256"],
    }, ensure_ascii=False))


def extract_response(raw):
    """Accept a module ToolCall data object, full API response, or saved live record."""
    obj = raw
    for _ in range(3):
        if not isinstance(obj, dict):
            break
        if "data" in obj and isinstance(obj["data"], dict) and ("oldSnippet" in obj["data"] or "old_snippet" in obj["data"]):
            obj = obj["data"]; continue
        if "response" in obj and isinstance(obj["response"], dict) and "data" in obj["response"]:
            obj = obj["response"]; continue
        break
    if not isinstance(obj, dict) or not ("oldSnippet" in obj or "old_snippet" in obj):
        raise SystemExit("response JSON has no patch data (oldSnippet/newSnippet)")
    def pick(*names):
        for n in names:
            v = obj.get(n)
            if isinstance(v, str):
                return v
        return ""
    cex = obj.get("counterexamples") or obj.get("newCounterexamples") or obj.get("new_counterexamples") or []
    return {
        "file": pick("file"), "oldSnippet": pick("oldSnippet", "old_snippet"),
        "newSnippet": pick("newSnippet", "new_snippet"), "rationale": pick("rationale"),
        "predictedTests": pick("predictedTests", "predicted_tests"),
        "verificationPlan": pick("verificationPlan", "verification_plan"),
        "counterexamples": cex,
        "meta": {k: obj.get(k) for k in ("provider", "model", "requestSha256", "responseSha256", "attempts") if k in obj},
    }


def eval_counterexamples(work, tag, classes_jar, counterexamples):
    cases = []
    for i, c in enumerate(counterexamples, 1):
        if not isinstance(c, dict): continue
        cases.append({
            "id": f"model_{i}", "transcript": str(c.get("transcript", "")), "answer": str(c.get("answer", "")),
            "expected": bool(c.get("expected", False)), "group": "athena_counterexample",
        })
    if not cases:
        return {"total": 0, "passed": 0, "cases": [], "predictions": []}
    p = Path(work) / f"counterexamples-{tag}.json"
    p.parent.mkdir(parents=True, exist_ok=True)
    write_json(p, {"protocol": "Athena self-generated counterexamples evaluated on compiled Core classes", "cases": cases})
    return be.evaluate(classes_jar, p, work_dir=Path(work) / f"eval-counterexamples-{tag}")


def criterion_eval_round4(baseline_eval, round2_eval, round3_eval, cand_eval, cand_old_eval, cand_tests, compat, counterexample_report):
    def group_rows(ev, group): return [r for r in ev["cases"] if r["group"] == group]
    def all_true(ev, group): return all(r["actual"] for r in group_rows(ev, group))
    def all_false(ev, group): return all(not r["actual"] for r in group_rows(ev, group))
    def no_new_failures(name):
        b = compat["baseline"].get(name, {}); c = compat["candidate"].get(name, {})
        return (c.get("ok") and c.get("dexBuilt") and c.get("testTaskValid") and
                set(c.get("failedTests", [])) <= set(b.get("failedTests", [])) and
                c.get("passed", 0) >= b.get("passed", 0))
    new_fail = []
    for variant in compat.values():
        for name, v in variant.items():
            if not (v.get("ok") and v.get("dexBuilt") and v.get("testTaskValid")):
                new_fail.append(name + ":build_or_test_task")
    for name in acl.COMPAT_MODULES:
        if not no_new_failures(name):
            new_fail.append(name + ":test_regression")
    groups = ["positive_empty", "positive_answer", "positive_other_answer", "baseline_compat",
              "negative_near", "negative_particle", "negative_negation", "negative_unknown", "negative_echo"]
    checks = {
        "candidate_core_tests_pass": cand_tests["failed"] == 0 and cand_tests["passed"] >= 150,
        "candidate_core_tests": {"passed": cand_tests["passed"], "failed": cand_tests["failed"]},
        "positive_empty_recognized": all_true(cand_eval, "positive_empty"),
        "positive_answer_recognized": all_true(cand_eval, "positive_answer"),
        "positive_other_answer_recognized": all_true(cand_eval, "positive_other_answer"),
        "baseline_compat_preserved": all_true(cand_eval, "baseline_compat"),
        "negative_near_rejected": all_false(cand_eval, "negative_near"),
        "negative_particle_rejected": all_false(cand_eval, "negative_particle"),
        "negative_negation_rejected": all_false(cand_eval, "negative_negation"),
        "negative_unknown_rejected": all_false(cand_eval, "negative_unknown"),
        "negative_echo_rejected": all_false(cand_eval, "negative_echo"),
        "round3_dataset_preserved": cand_old_eval["failed"] == 0 and cand_old_eval["passed"] == cand_old_eval["total"],
        "round3_dataset_behavior": {"passed": cand_old_eval["passed"], "total": cand_old_eval["total"]},
        "false_positives": cand_eval["falsePositives"],
        "false_negatives": cand_eval["falseNegatives"],
        "positive_answer_passed": sum(1 for r in group_rows(cand_eval, "positive_answer") if r["ok"]),
        "positive_empty_passed": sum(1 for r in group_rows(cand_eval, "positive_empty") if r["ok"]),
        "group_counts": {g: {"total": len(group_rows(cand_eval, g)),
                              "passed": sum(1 for r in group_rows(cand_eval, g) if r["ok"])} for g in groups},
        "baseline_behavior": {"passed": baseline_eval["passed"], "total": baseline_eval["total"]},
        "round2_candidate_behavior_negative": {"passed": round2_eval["passed"], "total": round2_eval["total"],
                                                "failedCaseIds": [r["id"] for r in round2_eval["cases"] if not r["ok"]]},
        "round3_candidate_behavior_negative": {"passed": round3_eval["passed"], "total": round3_eval["total"],
                                                "failedCaseIds": [r["id"] for r in round3_eval["cases"] if not r["ok"]]},
        "athena_counterexamples_all_match": (counterexample_report["total"] > 0 and counterexample_report["failed"] == 0 and
                                              counterexample_report["passed"] == counterexample_report["total"]),
        "athena_counterexamples_total": counterexample_report["total"],
        "athena_counterexamples_new_count": counterexample_report.get("new_count", 0),
        "athena_counterexamples_new_enough": counterexample_report.get("new_count", 0) >= 3,
        "module_compat_all_ok": len(new_fail) == 0,
        "module_compat_issues": new_fail,
        "module_compat_modules": list(acl.COMPAT_MODULES),
        "module_preexisting_failures": {
            name: {"baseline": compat["baseline"].get(name, {}).get("failedTests", []),
                   "candidate": compat["candidate"].get(name, {}).get("failedTests", [])}
            for name in acl.COMPAT_MODULES if compat["candidate"].get(name, {}).get("failedTests")
        },
    }
    checks["all_passed"] = all([
        checks["candidate_core_tests_pass"], checks["positive_empty_recognized"],
        checks["positive_answer_recognized"], checks["positive_other_answer_recognized"],
        checks["baseline_compat_preserved"], checks["negative_near_rejected"],
        checks["negative_particle_rejected"], checks["negative_negation_rejected"],
        checks["negative_unknown_rejected"], checks["negative_echo_rejected"],
        checks["round3_dataset_preserved"],
        checks["athena_counterexamples_all_match"], checks["athena_counterexamples_new_enough"],
        checks["module_compat_all_ok"],
    ])
    return checks


def run_compat_cmd(args):
    out = Path(args.out); artifacts = Path(args.artifacts)
    state = load_json(out / "round4_prepare_state.json")
    work = Path(state["workDir"]); work.mkdir(parents=True, exist_ok=True)
    if args.variant == "baseline":
        jar = Path(state["baselineClassesJar"])
    else:
        jar = Path(args.classes_jar) if args.classes_jar else artifacts / f"build-candidate-round4-attempt-{args.attempt}" / "classes.jar"
    if not jar.is_file():
        raise SystemExit("classes.jar missing: " + str(jar))
    res = acl.run_compat(work, f"r4-{args.variant}-{args.attempt}", jar, artifacts / f"compat-r4-{args.variant}-{args.attempt}")
    key = "moduleCompatBaseline" if args.variant == "baseline" else "moduleCompatCandidate"
    write_json(out / f"round4-compat-{args.variant}-attempt{args.attempt}.json", {key: res})
    print(json.dumps({"variant": args.variant, "classesJar": str(jar), "out": str(out / f'round4-compat-{args.variant}-attempt{args.attempt}.json')}))


def finalize(args):
    out = Path(args.out); artifacts = Path(args.artifacts)
    state = load_json(out / "round4_prepare_state.json")
    resp = extract_response(load_json(args.response))
    attempt = args.attempt
    work = Path(state["workDir"]); work.mkdir(parents=True, exist_ok=True)
    baseline_core = Path(state["baselineCore"])
    if not baseline_core.is_dir():
        baseline_core = d.core_snapshot_inputs(state["baseCommit"], work / "baseline-inputs")
    cand_core = work / f"candidate-core-round4-{attempt}"
    if cand_core.exists(): shutil.rmtree(cand_core, ignore_errors=True)
    shutil.copytree(baseline_core, cand_core)
    target_rel = str(resp["file"]).replace("\\", "/").lstrip("/")
    if ".." in target_rel.split("/") or not target_rel.startswith("source/android/"):
        diag = "patch target outside allowed Core source: " + target_rel
        write_json(out / f"round4-attempt-{attempt}-application.json", {"ok": False, "diagnostics": diag})
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    target = cand_core / target_rel
    if not target.is_file():
        diag = "target file missing: " + target_rel
        write_json(out / f"round4-attempt-{attempt}-application.json", {"ok": False, "diagnostics": diag})
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    original = target.read_bytes().decode("utf-8").replace("\r\n", "\n")
    old_n = resp["oldSnippet"].replace("\r\n", "\n"); new_n = resp["newSnippet"].replace("\r\n", "\n")
    count = original.count(old_n) if old_n else 0
    if count != 1:
        diag = f"oldSnippet must occur exactly once in {target_rel}; found {count}"
        write_json(out / f"round4-attempt-{attempt}-application.json", {"ok": False, "diagnostics": diag, "oldSnippet": old_n})
        print(json.dumps({"ok": False, "diagnostics": diag}, ensure_ascii=False)); return 2
    patched = original.replace(old_n, new_n, 1)
    target.write_bytes(patched.encode("utf-8"))
    diff = list(difflib.unified_diff(original.splitlines(), patched.splitlines(),
                                     fromfile="a/" + target_rel, tofile="b/" + target_rel, lineterm=""))
    patch_text = "\n".join(diff) + "\n"
    patch_file = out / f"round4-attempt-{attempt}-candidate.patch"
    patch_file.write_bytes(patch_text.encode("utf-8"))
    patch_sha = sha_file(patch_file)
    app = {"ok": True, "target": target_rel, "rationale": resp["rationale"],
           "predictedTests": resp["predictedTests"], "verificationPlan": resp["verificationPlan"],
           "patchFile": str(patch_file), "patchSha256": patch_sha,
           "patchSha256Normalized": sha_bytes(patch_text.replace("\r\n", "\n").encode("utf-8")),
           "candidateSnapshotSha256": snapshot_tree(cand_core)}
    write_json(out / f"round4-attempt-{attempt}-application.json", app)
    cand_inputs = work / f"candidate-inputs-round4-{attempt}"
    if cand_inputs.exists(): shutil.rmtree(cand_inputs, ignore_errors=True)
    cand_inputs.mkdir(parents=True)
    shutil.copytree(cand_core, cand_inputs / "core")
    cand_out = artifacts / f"build-candidate-round4-attempt-{attempt}"; cand_out.mkdir(parents=True, exist_ok=True)
    if getattr(args, "reuse_candidate_build", "") and (Path(args.reuse_candidate_build) / "classes.jar").is_file():
        cand_out = Path(args.reuse_candidate_build)
        build = {"ok": True, "reused": True}
        print("candidate build reused from", cand_out, flush=True)
    else:
        build = d.core_build(cand_inputs, cand_out, timeout=900, log_path=out / f"round4-attempt-{attempt}-build.log")
    if not build["ok"]:
        diag = "candidate build failed: " + build.get("logTail", "")[-2500:]
        write_json(out / f"round4-attempt-{attempt}-summary.json", {"outcome": "rejected_or_negative_result", "stage": "build", "diagnostics": diag})
        print(json.dumps({"ok": False, "stage": "build", "diagnostics": diag[-1500:]}, ensure_ascii=False)); return 2
    cand_tests = d.parse_junit(cand_out / "test-results")
    cand_eval = be.evaluate(cand_out / "classes.jar", ROUND4_DATASET, work_dir=work / f"eval-candidate-round4-{attempt}")
    write_json(out / f"round4-attempt-{attempt}-candidate-behavior.json", cand_eval)
    cand_old_eval = be.evaluate(cand_out / "classes.jar", ROUND3_DATASET, work_dir=work / f"eval-candidate-round4-{attempt}-old-round3")
    write_json(out / f"round4-attempt-{attempt}-old-round3-behavior.json", cand_old_eval)
    ce = eval_counterexamples(work, f"candidate-{attempt}", cand_out / "classes.jar", resp["counterexamples"])
    ce_base = eval_counterexamples(work, "baseline", Path(state["baselineClassesJar"]), resp["counterexamples"])
    ce_r2 = eval_counterexamples(work, "round2", Path(state["round2CandidateClassesJar"]), resp["counterexamples"])
    ce_r3 = eval_counterexamples(work, "round3", Path(state["round3CandidateClassesJar"]), resp["counterexamples"])
    known = {"переставь", "Афина, переставь", "переставьте", "Афина, переставь пожалуйста", "помоли", "уже", "Афина, уже"}
    new_count = sum(1 for c in resp["counterexamples"] if isinstance(c, dict) and str(c.get("transcript", "")).strip() not in known)
    ce["new_count"] = new_count
    ce["baseline"] = {"passed": ce_base["passed"], "total": ce_base["total"],
                      "cases": [{k: c[k] for k in ("id", "expected", "actual", "ok")} for c in ce_base["cases"]]}
    ce["round2_candidate"] = {"passed": ce_r2["passed"], "total": ce_r2["total"],
                              "cases": [{k: c[k] for k in ("id", "expected", "actual", "ok")} for c in ce_r2["cases"]]}
    ce["round3_candidate"] = {"passed": ce_r3["passed"], "total": ce_r3["total"],
                              "cases": [{k: c[k] for k in ("id", "expected", "actual", "ok")} for c in ce_r3["cases"]]}
    ce["counterexamples"] = resp["counterexamples"]
    write_json(out / f"round4-attempt-{attempt}-counterexamples.json", ce)

    compat_base = {}; compat_cand = {}
    if getattr(args, "skip_compat", False):
        print("compat skipped (negative/intermediate attempt)", flush=True)
    else:
        if args.reuse_baseline_compat and Path(args.reuse_baseline_compat).is_file():
            compat_base = load_json(args.reuse_baseline_compat)["moduleCompatBaseline"]
            print("baseline compat reused from", args.reuse_baseline_compat, flush=True)
        else:
            compat_base = acl.run_compat(work, f"r4-baseline-{attempt}", Path(state["baselineClassesJar"]),
                                         artifacts / f"compat-r4-baseline-{attempt}")
        if getattr(args, "reuse_candidate_compat", "") and Path(args.reuse_candidate_compat).is_file():
            compat_cand = load_json(args.reuse_candidate_compat)["moduleCompatCandidate"]
            print("candidate compat reused from", args.reuse_candidate_compat, flush=True)
        else:
            compat_cand = acl.run_compat(work, f"r4-candidate-{attempt}", cand_out / "classes.jar",
                                         artifacts / f"compat-r4-candidate-{attempt}")
    checks = criterion_eval_round4(load_json(out / "round4_baseline_behavior.json"),
                                   load_json(out / "round4_round2_candidate_behavior.json"),
                                   load_json(out / "round4_round3_candidate_behavior.json"),
                                   cand_eval, cand_old_eval, cand_tests, {"baseline": compat_base, "candidate": compat_cand}, ce)
    if getattr(args, "skip_compat", False):
        checks["module_compat_all_ok"] = False
        checks["module_compat_skipped_for_intermediate"] = True
        checks["all_passed"] = False
    apk = cand_out / "app-debug.apk"; jar = cand_out / "classes.jar"
    apk_sha = sha_file(apk)
    manifest = {
        "kind": "core", "version": "0.7.34-lab-round4", "variant": "candidate-round4",
        "sourceCommit": state["baseCommit"] + "+athena-patch-round4",
        "baselineCommit": state["baseCommit"][:7], "patchSha256": patch_sha,
        "modulesCompatible": checks["module_compat_all_ok"],
        "artifactSha256": apk_sha, "classesJarSha256": sha_file(jar),
        "datasetSha256": state["datasetSha256"], "criteriaSha256": state["criteriaSha256"],
        "build": {"network": "none", "docker": True, "image": d.IMAGE, "capDrop": "ALL", "user": "1000:1000",
                  "hostWritableMounts": False, "officialSigningKeyUsed": False, "sourceIsolation": "sanitized snapshot"},
        "tests": {"passed": cand_tests["passed"], "failed": cand_tests["failed"]},
        "behavior": {"total": cand_eval["total"], "passed": cand_eval["passed"], "failed": cand_eval["failed"]},
    }
    zp = artifacts / f"candidate-core-round4-attempt{attempt}.zip"
    with zipfile.ZipFile(zp, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("build-manifest.json", json.dumps(manifest, ensure_ascii=False, indent=2))
        z.write(apk, "core.apk")
    zip_sha = sha_file(zp)
    report = {
        "passed": cand_tests["passed"], "failed": cand_tests["failed"], "artifactSha256": zip_sha,
        "variant": "candidate-round4", "version": manifest["version"], "suite": "core-testDebugUnitTest",
        "artifact": {"apkSha256": apk_sha, "zipSha256": zip_sha, "classesJarSha256": manifest["classesJarSha256"]},
        "behavior": manifest["behavior"], "build": manifest["build"],
        "patchSha256": patch_sha, "datasetSha256": state["datasetSha256"],
    }
    write_json(out / f"round4-candidate-report-attempt{attempt}.json", report)
    summary = {
        "outcome": "accepted_lab_candidate" if checks["all_passed"] else "rejected_or_negative_result",
        "attempt": attempt, "criteriaPassed": checks,
        "baseCommit": state["baseCommit"], "datasetSha256": state["datasetSha256"],
        "criteriaSha256": state["criteriaSha256"],
        "baselineBehavior": load_json(out / "round4_baseline_behavior.json"),
        "round2CandidateBehavior": load_json(out / "round4_round2_candidate_behavior.json"),
        "round3CandidateBehavior": load_json(out / "round4_round3_candidate_behavior.json"),
        "candidateBehavior": cand_eval,
        "candidateOldRound3Behavior": cand_old_eval,
        "counterexamples": {k: ce[k] for k in ("total", "passed", "failed", "new_count", "baseline", "round2_candidate", "round3_candidate")},
        "candidateTests": {"passed": cand_tests["passed"], "failed": cand_tests["failed"]},
        "moduleCompatBaseline": compat_base, "moduleCompatCandidate": compat_cand,
        "patch": app, "athena": resp["meta"],
        "candidateArtifact": {"version": manifest["version"], "zipPath": str(zp), "zipSha256": zip_sha,
                              "apkSha256": apk_sha, "classesJarSha256": manifest["classesJarSha256"],
                              "reportPath": str(out / f"round4-candidate-report-attempt{attempt}.json")},
        "build": {"dockerImage": d.IMAGE, "network": "none", "hostWritableMounts": False, "officialSigningKeyUsed": False},
    }
    write_json(out / f"round4-attempt-{attempt}-summary.json", summary)
    print(json.dumps({"ok": True, "outcome": summary["outcome"], "criteria": checks,
                      "candidate": f'{cand_eval["passed"]}/{cand_eval["total"]}',
                      "oldRound3": f'{cand_old_eval["passed"]}/{cand_old_eval["total"]}',
                      "baseline": f'{summary["baselineBehavior"]["passed"]}/{summary["baselineBehavior"]["total"]}',
                      "round2": f'{summary["round2CandidateBehavior"]["passed"]}/{summary["round2CandidateBehavior"]["total"]}',
                      "round3": f'{summary["round3CandidateBehavior"]["passed"]}/{summary["round3CandidateBehavior"]["total"]}',
                      "counterexamples": summary["counterexamples"],
                      "patchSha256": patch_sha, "candidateZip": zip_sha,
                      "summary": str(out / f"round4-attempt-{attempt}-summary.json")}, ensure_ascii=False))
    return 0 if checks["all_passed"] else 3


def main():
    ap = argparse.ArgumentParser(); sp = ap.add_subparsers(dest="cmd", required=True)
    p = sp.add_parser("prepare"); p.add_argument("--out", required=True); p.add_argument("--artifacts", required=True)
    f = sp.add_parser("finalize"); f.add_argument("--out", required=True); f.add_argument("--artifacts", required=True)
    f.add_argument("--response", required=True); f.add_argument("--attempt", type=int, default=1)
    f.add_argument("--reuse-baseline-compat", default="")
    f.add_argument("--reuse-candidate-compat", default="")
    f.add_argument("--reuse-candidate-build", default="")
    f.add_argument("--skip-compat", action="store_true")
    c = sp.add_parser("compat"); c.add_argument("--out", required=True); c.add_argument("--artifacts", required=True)
    c.add_argument("--variant", choices=["baseline", "candidate"], required=True)
    c.add_argument("--attempt", type=int, default=9); c.add_argument("--classes-jar", default="")
    a = ap.parse_args()
    if a.cmd == "prepare": prepare(a)
    elif a.cmd == "compat": run_compat_cmd(a)
    else: sys.exit(finalize(a))


if __name__ == "__main__":
    main()


