# -*- coding: utf-8 -*-
"""Final full live cycle on final package: Athena self-chosen question/method, criteria before run,
isolated executor, model analysis, saved state, diary/initiative, retraction."""
import json, pathlib, shutil, sys, time
sys.path.insert(0, r"C:\Users\zxkil\AppData\Local\Temp\opencode")
import afina004_common as c
sys.stdout.reconfigure(encoding="utf-8")
OUT = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\review22\final_cycle")
OUT.mkdir(parents=True, exist_ok=True)
EXEC = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\executor-server\root")
qa = c.load(c.TMP / 'afina004_qa_round7.json')
st, login = c.raw_call('/v1/integrations', None, 'GET', qa.get('user_token',''), timeout=20)
if st == 401:
    st, login = c.raw_call('/v1/auth/login', {'userId': qa['userId'], 'pin': qa['pin']}, 'POST', qa['device_token'], replay=False)
    assert st == 200
    qa['user_token'] = login['userToken']; c.save(c.TMP / 'afina004_qa_round7.json', qa)
tok = qa['user_token']
log = {'steps': {}, 'experimentCycles': []}

def call(label, tool, args, timeout=300):
    t0 = time.time(); code, res = c.tool(tok, tool, args, timeout=timeout); el = round(time.time() - t0, 2)
    log['steps'][label] = {'http': code, 'elapsedSec': el, 'response': res}
    print(label, code, el, res.get('ok'), res.get('errorCode'), c.short(res)[:280].replace('\n', ' | '), flush=True)
    return res

# Lab config + isolated executor connection (existing local isolated QA executor on port 8444).
call('configure', 'curiosity:curiosity_lab', {'action': 'configure', 'researchEnabled': True, 'budgetUnits': 1000,
    'allowedCpu': 1, 'allowedMemoryMb': 256, 'allowedTimeoutSec': 30, 'allowedDiskMb': 32})
token = open(r"C:\Users\zxkil\AppData\Local\Temp\opencode\afina004_executor_token.txt").read().strip()
pin = open(r"C:\Users\zxkil\AppData\Local\Temp\opencode\afina004_executor_pin.txt").read().strip().splitlines()[-1].strip()
call('connect_executor', 'curiosity:curiosity_lab', {'action': 'connect_executor', 'executorUrl': 'https://192.168.31.231:8444',
    'executorToken': token, 'executorCertSha256': pin}, timeout=60)

# 1) Athena chooses her own new question through the active model path (no developer hints).
gen = None; gen_step = ''
for i in range(1, 9):
    r = call(f'choose_{i}', 'curiosity:curiosity_topics', {'action': 'choose'}, timeout=180)
    if r.get('ok'):
        d = r.get('data') or {}
        if d.get('generated'):
            gen = d; gen_step = f'choose_{i}'
            break
    time.sleep(6)
if not gen:
    (OUT / 'final_log_failed.json').write_text(json.dumps(log, ensure_ascii=False, indent=2), encoding='utf-8')
    raise SystemExit('NO_GENERATED_TOPIC')
log['generated'] = gen; log['generatedStep'] = gen_step
(OUT / 'choose.json').write_text(json.dumps({'steps': {gen_step: log['steps'][gen_step]}, 'generated': gen}, ensure_ascii=False, indent=2), encoding='utf-8')
(OUT / 'choose_prompt.txt').write_text(str(gen.get('generationTrace') or ''), encoding='utf-8')
tid = gen['id']; log['topicId'] = tid
print('CHOSEN', json.dumps({k: gen.get(k) for k in ('id','title','question','hypothesis','successCriteria','stopCondition','resumeCondition','provider','model','requestSha256','responseSha256')}, ensure_ascii=False), flush=True)

# 2) Public explore (also records a literature review + criteria/project); fallback to project creation from generated plan.
pid = ''
ex = call('explore', 'curiosity:curiosity_topics', {'action': 'explore', 'topicId': tid}, timeout=300)
(OUT / 'explore.json').write_text(json.dumps({'response': ex}, ensure_ascii=False, indent=2), encoding='utf-8')
log['exploreData'] = ex.get('data') or {}
if ex.get('ok') and (ex.get('data') or {}).get('projectId'):
    pid = ex['data']['projectId']
else:
    pr = call('create_project', 'curiosity:curiosity_project', {
        'action': 'create', 'topicId': tid, 'question': gen.get('question', ''),
        'motivation': gen.get('motivation', 'собственный вопрос Афины'), 'hypothesis': gen.get('hypothesis', ''),
        'successCriteria': gen.get('successCriteria', ''), 'stopCondition': gen.get('stopCondition', ''),
    })
    pid = (pr.get('data') or {}).get('projectId', '')
if not pid:
    (OUT / 'final_log_failed.json').write_text(json.dumps(log, ensure_ascii=False, indent=2), encoding='utf-8')
    raise SystemExit('NO_PROJECT')
log['projectId'] = pid
print('PROJECT', pid, flush=True)

# 3) Experiment cycle(s) via active path; no developer choice of method/code/decision.
diag = ''
for cyc in range(1, 4):
    cyc_log = {'cycle': cyc, 'authorAttempts': []}
    exp_id = ''; job_id = ''; exp_data = None
    for ai in range(1, 8):
        args = {'action': 'author_experiment', 'projectId': pid, 'attempt': cyc * 10 + ai}
        if diag:
            args['diagnostics'] = diag
        t0 = time.time(); code, res = c.tool(tok, 'curiosity:curiosity_lab', args, timeout=300); el = round(time.time() - t0, 2)
        attempt_rec = {'attempt': cyc * 10 + ai, 'diagnosticsSent': diag, 'http': code, 'elapsedSec': el, 'response': res}
        cyc_log['authorAttempts'].append(attempt_rec)
        print(f'author_c{cyc}_a{ai}', code, el, res.get('ok'), res.get('errorCode'), (res.get('text') or '')[:240], flush=True)
        if res.get('ok'):
            exp_data = res.get('data') or {}
            exp_id = exp_data.get('experimentId', '')
            (OUT / f'c{cyc}_author_prompt.txt').write_text(exp_data.get('requestText') or '', encoding='utf-8')
            (OUT / f'c{cyc}_author_response.txt').write_text(exp_data.get('rawResponse') or '', encoding='utf-8')
            cyc_log['experiment'] = {k: exp_data.get(k) for k in ('experimentId','name','scriptName','inputName','plan','method','scriptSha256','inputSha256','provider','model','requestSha256','responseSha256','attempts','registered')}
            break
        # Technical failure only: do not feed the previous raw tail back (it biases the model toward long repeats).
        diag = (str(res.get('errorCode') or '') + ': ' + str(res.get('text') or ''))[:400]
        time.sleep(2)
    if not exp_id:
        cyc_log['authorFailed'] = True
        log['experimentCycles'].append(cyc_log)
        break
    cyc_log['experimentId'] = exp_id
    for src in (EXEC / 'experiments' / f'{exp_id}.py', EXEC / 'inputs' / f'exp_input_{exp_id[4:]}.json'):
        if src.is_file(): shutil.copy2(src, OUT / f'c{cyc}_{src.name}')
    # Run isolated Docker experiment.
    run = call(f'c{cyc}_run_experiment', 'curiosity:curiosity_lab', {
        'action': 'run_experiment', 'projectId': pid, 'experimentId': exp_id,
        'attemptKey': f'final_cycle_{int(time.time())}_{cyc}', 'limitUnits': 20, 'cpu': 1,
        'memoryMb': 256, 'timeoutSec': 30, 'diskMb': 32,
    }, timeout=300)
    cyc_log['run'] = run
    job_id = (run.get('data') or {}).get('jobId', '')
    cyc_log['jobId'] = job_id
    if job_id:
        jd = EXEC / 'jobs' / job_id
        for fn in ('job.json', 'result.json', 'provenance.json'):
            if (jd / fn).is_file(): shutil.copy2(jd / fn, OUT / f'c{cyc}_{job_id}_{fn}')
        wr = jd / 'workspace' / 'result.json'
        if wr.is_file(): shutil.copy2(wr, OUT / f'c{cyc}_{job_id}_workspace_result.json')
    if not job_id or not run.get('ok'):
        log['experimentCycles'].append(cyc_log)
        break
    # Analyze via Athena's active path (no developer decision).
    an = call(f'c{cyc}_analyze_experiment', 'curiosity:curiosity_lab', {
        'action': 'analyze_experiment', 'projectId': pid, 'jobId': job_id,
    }, timeout=300)
    cyc_log['analyze'] = an
    ad = an.get('data') or {}
    if ad.get('requestText'): (OUT / f'c{cyc}_analyze_prompt.txt').write_text(ad['requestText'], encoding='utf-8')
    if ad.get('rawResponse'): (OUT / f'c{cyc}_analyze_response.txt').write_text(ad['rawResponse'], encoding='utf-8')
    cyc_log['analysisSummary'] = {k: ad.get(k) for k in (
        'decision','hypothesisVerdict','outcomeReview','observation','newHypothesis','nextStep','methodFit',
        'measurementSource','timeOrigin','labelDependency','codeEvidence','verifiedPart','flaws','missedEvents','latencyAccounting','independence','counterexamples','tradeoffs',
        'hypothesisVersion','status','publishable','shared','dataBlockers','diaryEventId','initiativeId',
        'requestSha256','responseSha256','attempts') if k in ad}
    call(f'c{cyc}_explain', 'curiosity:curiosity_project', {'action': 'explain', 'projectId': pid})
    call(f'c{cyc}_journal', 'curiosity:curiosity_journal', {'projectId': pid})
    call(f'c{cyc}_diary', 'memory:memory_diary', {'diary': 'afina_diary'})
    call(f'c{cyc}_initiative', 'tasks:organizer_initiative', {'action': 'list'})
    log['experimentCycles'].append(cyc_log)
    if an.get('ok') and ad.get('publishable') and ad.get('shared'):
        if ad.get('decision') in ('confirm', 'revise_hypothesis', 'close_falsified', 'close_inconclusive'):
            print('FINAL CYCLE BOUNDED CONCLUSION', cyc, ad.get('decision'), ad.get('methodFit'), ad.get('measurementSource'), flush=True)
            break
    # If needs_more_data or unshared, allow one more active cycle using Athena's own nextStep context.
    diag = ''
    time.sleep(2)

# 4) Retraction via owner feedback forget; verify diary retracted and initiative closed.
call('diary_before_forget', 'memory:memory_diary', {'diary': 'afina_diary'})
call('initiative_before_forget', 'tasks:organizer_initiative', {'action': 'list'})
call('explain_before_forget', 'curiosity:curiosity_project', {'action': 'explain', 'projectId': pid})
call('journal_before_forget', 'curiosity:curiosity_journal', {'projectId': pid})
fr = call('forget', 'curiosity:curiosity_topics', {'action': 'feedback', 'topicId': tid, 'feedback': 'забудь'}, timeout=180)
call('diary_after_forget', 'memory:memory_diary', {'diary': 'afina_diary'})
call('initiative_after_forget', 'tasks:organizer_initiative', {'action': 'list'})
call('explain_after_forget', 'curiosity:curiosity_project', {'action': 'explain', 'projectId': pid})
call('journal_after_forget', 'curiosity:curiosity_journal', {'projectId': pid})
call('sources_after_forget', 'curiosity:curiosity_sources', {'action': 'list', 'topicId': tid})
call('topics_after_forget', 'curiosity:curiosity_topics', {'action': 'list'})

# Build experiment/literature diary/initiative ids from analysis responses.
ids = []
exd = log.get('exploreData') or {}
if exd.get('diaryEventId') or exd.get('initiativeId'):
    ids.append({'cycle': 'explore', 'diaryEventId': exd.get('diaryEventId', ''), 'initiativeId': exd.get('initiativeId', '')})
for cyc in log['experimentCycles']:
    ad = cyc.get('analysisSummary') or {}
    if ad.get('diaryEventId') or ad.get('initiativeId'):
        ids.append({'cycle': cyc['cycle'], 'diaryEventId': ad.get('diaryEventId', ''), 'initiativeId': ad.get('initiativeId', '')})
log['retractionIds'] = ids
diary_before = json.dumps(log['steps']['diary_before_forget']['response'], ensure_ascii=False)
diary_after = json.dumps(log['steps']['diary_after_forget']['response'], ensure_ascii=False)
init_before = json.dumps(log['steps']['initiative_before_forget']['response'], ensure_ascii=False)
init_after = json.dumps(log['steps']['initiative_after_forget']['response'], ensure_ascii=False)
check = {
    'topicId': tid, 'projectId': pid, 'experimentDiaryInitiativeIds': ids,
    'forgetOk': bool(fr.get('ok')), 'forgetText': fr.get('text'),
    'diaryBeforeContainsAny': any((x['diaryEventId'] and x['diaryEventId'] in diary_before) for x in ids),
    'diaryAfterContainsAny': any((x['diaryEventId'] and x['diaryEventId'] in diary_after) for x in ids),
    'initiativeBeforeContainsAny': any((x['initiativeId'] and x['initiativeId'] in init_before) for x in ids),
    'initiativeAfterOpenAny': any((x['initiativeId'] and any(it.get('id') == x['initiativeId'] and it.get('status') != 'closed' for it in (log['steps']['initiative_after_forget']['response'].get('data') or {}).get('initiatives', []))) for x in ids),
    'initiativeAfterStatuses': {x['initiativeId']: [it.get('status') for it in (log['steps']['initiative_after_forget']['response'].get('data') or {}).get('initiatives', []) if it.get('id') == x['initiativeId']] for x in ids if x['initiativeId']},
    'explainAfterText': log['steps']['explain_after_forget']['response'].get('text'),
    'journalAfterText': log['steps']['journal_after_forget']['response'].get('text'),
    'sourcesAfterText': log['steps']['sources_after_forget']['response'].get('text'),
}
log['retractionCheck'] = check
(OUT / 'final_log.json').write_text(json.dumps(log, ensure_ascii=False, indent=2), encoding='utf-8')
(OUT / 'retraction_check.json').write_text(json.dumps(check, ensure_ascii=False, indent=2), encoding='utf-8')
print('RETRACTION', json.dumps(check, ensure_ascii=False)[:1500], flush=True)
print('SAVED final cycle', tid, pid, flush=True)
