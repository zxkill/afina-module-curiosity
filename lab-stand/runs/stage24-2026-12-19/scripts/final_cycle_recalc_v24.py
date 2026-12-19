# -*- coding: utf-8 -*-
"""Independent recalculation/verification for section-24 live cycle artifacts."""
import hashlib, json, pathlib, sys
sys.stdout.reconfigure(encoding="utf-8")
ROOT = pathlib.Path(r"C:\Projects\AI_Jarvis")
R24 = ROOT / "afina-004-artifacts" / "review24"
CYC = R24 / "final_cycle"
log = json.loads((CYC / "final_log.json").read_text(encoding="utf-8"))
checks = {}; failures = []
def chk(name, cond, detail=""):
    checks[name] = bool(cond)
    if not cond: failures.append(f"{name}: {detail}")
def sha(p): return hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest()

gen = log.get("generated") or {}
chk("cycle_connect_docker", log.get("connectOk") is True)
chk("cycle_self_question_created", bool(gen.get("id")) and gen.get("id") == log.get("topicId") and
    bool(gen.get("question")) and bool(gen.get("hypothesis")) and bool(gen.get("successCriteria")) and
    bool(gen.get("stopCondition")) and gen.get("provider") == "opencode-go" and gen.get("model") == "deepseek-v4.1-flash" and
    len(str(gen.get("requestSha256", ""))) == 64 and len(str(gen.get("responseSha256", ""))) == 64)
chk("cycle_generated_trace_saved", (CYC / "choose_prompt.txt").stat().st_size > 500)
exd = log.get("exploreData") or {}
chk("cycle_explore_created_project", bool(exd.get("projectId")) and exd.get("projectId") == log.get("projectId"))
cycles = log.get("experimentCycles") or []
chk("cycle_experiments_present", len(cycles) >= 1, f"cycles={len(cycles)}")
recalc_cycles = []
for c in cycles:
    cyc = c.get("cycle")
    exp_id = c.get("experimentId", "") or ""; job_id = c.get("jobId", "") or ""
    ad = c.get("analysisSummary") or {}
    if c.get("authorFailed") or not exp_id:
        chk(f"c{cyc}_author_failed_recorded", c.get("authorFailed") is True and not exp_id and len(c.get("authorAttempts") or []) >= 1,
            f"attempts={len(c.get('authorAttempts') or [])}")
        recalc_cycles.append({"cycle": cyc, "authorFailed": True, "authorAttempts": len(c.get("authorAttempts") or []),
                              "attemptErrorCodes": [((a.get("response") or {}).get("errorCode") or "") for a in (c.get("authorAttempts") or [])]})
        continue
    chk(f"c{cyc}_ids_present", bool(exp_id) and bool(job_id), str(c.get("authorFailed")))
    script_p = CYC / f"c{cyc}_exp_{exp_id[4:]}.py"
    res_p = CYC / f"c{cyc}_{job_id}_result.json"
    ws_p = CYC / f"c{cyc}_{job_id}_workspace_result.json"
    job_p = CYC / f"c{cyc}_{job_id}_job.json"
    prov_p = CYC / f"c{cyc}_{job_id}_provenance.json"
    chk(f"c{cyc}_artifact_files_present", all(p.is_file() for p in (script_p, res_p, ws_p, job_p, prov_p)))
    result = json.loads(res_p.read_text(encoding="utf-8"))
    ws = json.loads(ws_p.read_text(encoding="utf-8"))
    code = script_p.read_text(encoding="utf-8")
    chk(f"c{cyc}_executor_docker_isolation", result.get("isolation") == "docker")
    chk(f"c{cyc}_script_sha_matches", result.get("scriptSha256") == sha(script_p) and result.get("job", {}).get("scriptSha256") == sha(script_p))
    prov = json.loads(prov_p.read_text(encoding="utf-8"))
    chk(f"c{cyc}_workspace_result_sha_matches", result.get("resultSha256") == sha(ws_p) and prov.get("resultSha256") == sha(ws_p),
        f"result={result.get('resultSha256')} prov={prov.get('resultSha256')} ws={sha(ws_p)}")
    # The result file hashes the workspace result content in provenance/job; verify byte hashes where recorded.
    ev = (result.get("metrics") or {}).get("evidence") or {}
    crit = ev.get("criterion") or {}
    variants = ev.get("variants") or {}
    metrics = (result.get("metrics") or {}).get("metrics") or {}
    # Independent arithmetic from raw counts for each declared condition.
    recomputed = {}
    for name, v in variants.items():
        neg = v.get("neg"); pos = v.get("pos"); tp = v.get("tp"); fn = v.get("fn"); fp = v.get("fp"); tn = v.get("tn")
        if all(isinstance(x, (int, float)) for x in (neg, pos, tp, fn, fp, tn)) and neg and pos:
            recomputed[f"fpr_{name}"] = fp / (fp + tn) if (fp + tn) else None
            recomputed[f"rec_{name}"] = tp / (tp + fn) if (tp + fn) else None
    cond_results = []
    def val_for(metric):
        # take declared metric value, but independently derived fpr/rec must agree with raw counters
        return metrics.get(metric)
    all_pass = True; eval_ok = True
    for cond in crit.get("all_of", []):
        m = cond.get("metric", ""); op = cond.get("op", ""); other = cond.get("other_metric")
        try:
            left = metrics.get(m)
            base = metrics.get(other) if other else cond.get("value")
            factor = cond.get("factor", 1.0); offset = cond.get("offset", 0.0)
            if left is None or base is None: eval_ok = False; break
            right = base * factor + offset
            passed = {"<=": left <= right, "<": left < right, ">=": left >= right, ">": left > right,
                      "==": abs(left - right) < 1e-12, "!=": abs(left - right) >= 1e-12}[op]
            all_pass = all_pass and passed
            cond_results.append({"metric": m, "op": op, "other_metric": other, "factor": factor, "offset": offset,
                                 "left": left, "right": right, "passed": passed})
        except Exception as e:
            eval_ok = False; cond_results.append({"error": str(e)}); break
    # Cross-check declared fpr/rec metrics against raw counts where those exact canonical names are used.
    metric_recalc = {}
    for k, v in metrics.items():
        if k.startswith("fpr_") and k in recomputed and isinstance(v, (int, float)) and recomputed[k] is not None:
            metric_recalc[k] = {"declared": v, "recalc": recomputed[k], "diff": abs(v - recomputed[k])}
        if k.startswith("rec_") and k in recomputed and isinstance(v, (int, float)) and recomputed[k] is not None:
            metric_recalc[k] = {"declared": v, "recalc": recomputed[k], "diff": abs(v - recomputed[k])}
    chk(f"c{cyc}_recalc_rates_match", all(x["diff"] <= 1e-12 for x in metric_recalc.values()), str(metric_recalc))
    expected_outcome = crit.get("success_outcome") if all_pass else crit.get("failure_outcome")
    job_outcome = result.get("job", {}).get("outcome")
    declared_outcome = (result.get("metrics") or {}).get("outcome")
    chk(f"c{cyc}_criterion_recalc_consistent", eval_ok and bool(cond_results), str(cond_results))
    # Decision/analysis consistency: open/failed criterion cannot confirm/publish.
    decision = ad.get("decision", "")
    publishable = ad.get("publishable")
    shared = ad.get("shared")
    chk(f"c{cyc}_decision_consistent_with_criterion",
        decision != "confirm" and (all_pass is not None) and
        ((not all_pass and publishable is not True) or (all_pass and decision in ("confirm", "needs_more_data", "revise_hypothesis"))),
        f"all_pass={all_pass} decision={decision} publishable={publishable} shared={shared} cond={cond_results}")
    chk(f"c{cyc}_no_false_publication", not (decision == "confirm" and not all_pass) and not (decision in ("needs_more_data",) and shared is True),
        f"decision={decision} shared={shared} publishable={publishable}")
    if decision == "needs_more_data":
        chk(f"c{cyc}_open_not_shared", publishable is not True and shared is not True and not ad.get("diaryEventId") and not ad.get("initiativeId"),
            f"publishable={publishable} shared={shared} diary={ad.get('diaryEventId')} ini={ad.get('initiativeId')}")
        diary_r = json.dumps((log["steps"].get(f"c{cyc}_diary") or {}).get("response") or {}, ensure_ascii=False)
        chk(f"c{cyc}_open_absent_from_diary", gen.get("question", "") not in diary_r and gen.get("title", "") not in diary_r and ad.get("observation", "") not in diary_r)
    # code_evidence must be verbatim code snippets from the saved script.
    code_ev = ad.get("codeEvidence") or []
    chk(f"c{cyc}_code_evidence_verbatim", all(isinstance(s, str) and s in code for s in code_ev) and bool(code_ev), str(code_ev))
    # Explain/journal response for this cycle must be present in saved log.
    ex = (log["steps"].get(f"c{cyc}_explain") or {}).get("response") or {}
    jr = (log["steps"].get(f"c{cyc}_journal") or {}).get("response") or {}
    chk(f"c{cyc}_explain_journal_ok", ex.get("ok") is True and jr.get("ok") is True and bool(jr.get("text")))
    exd_data = ex.get("data") or {}
    chk(f"c{cyc}_explain_matches_decision",
        exd_data.get("lastAnalysisPublishable") is False and
        (str(exd_data.get("lastAnalysisDecision", "")) == decision or
         (str(exd_data.get("lastAnalysisDecision", "")) == "" and exd_data.get("lastAnalysisUnverified") is True)),
        f"explain={exd_data.get('lastAnalysisDecision')} publishable={exd_data.get('lastAnalysisPublishable')} unverified={exd_data.get('lastAnalysisUnverified')} decision={decision}")
    recalc_cycles.append({"cycle": cyc, "experimentId": exp_id, "jobId": job_id, "jobOutcome": job_outcome,
                          "declaredOutcome": declared_outcome, "expectedOutcome": expected_outcome,
                          "allPass": all_pass, "conditions": cond_results, "metricRecalc": metric_recalc,
                          "decision": decision, "publishable": publishable, "shared": shared,
                          "codeEvidence": code_ev})

ret = log.get("retractionCheck") or {}
chk("retraction_forget_ok", ret.get("forgetOk") is True)
chk("retraction_diary_before_missing", ret.get("diaryBeforeContainsAny") is True, str(ret.get("experimentDiaryInitiativeIds")))
chk("retraction_diary_after_clean", ret.get("diaryAfterContainsAny") is False)
chk("retraction_initiative_closed", ret.get("initiativeAfterOpenAny") is False and all(s == "closed" for v in ret.get("initiativeAfterStatuses", {}).values() for s in v))
chk("retraction_explain_journal_sources_clean", "не найден" in str(ret.get("explainAfterText", "")).lower() and
    ("нет" in str(ret.get("journalAfterText", "")).lower()) and ("нет" in str(ret.get("sourcesAfterText", "")).lower()),
    f"{ret.get('explainAfterText')} {ret.get('journalAfterText')} {ret.get('sourcesAfterText')}")

out = {"total": len(checks), "passed": sum(1 for v in checks.values() if v), "failed": len(failures),
       "checks": checks, "failures": failures, "cycles": recalc_cycles, "retraction": ret}
(R24 / "final_cycle_recalc.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(json.dumps({"total": out["total"], "passed": out["passed"], "failed": out["failed"], "cycles": len(cycles),
                  "cycleSummary": [{"cycle": c["cycle"], "allPass": c.get("allPass"), "decision": c.get("decision"),
                                    "publishable": c.get("publishable"), "shared": c.get("shared")} for c in recalc_cycles]},
                 ensure_ascii=False))
if failures:
    print(json.dumps(failures, ensure_ascii=False, indent=1)[:4000]); sys.exit(1)
