# -*- coding: utf-8 -*-
"""Reanalyze exact saved e92/3f programs/results through active analyze_experiment path on final module."""
import json, pathlib, sys, time
sys.path.insert(0, r"C:\Users\zxkil\AppData\Local\Temp\opencode")
import afina004_common as c
sys.stdout.reconfigure(encoding="utf-8")
OUT = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\review22\live_exact")
OUT.mkdir(parents=True, exist_ok=True)

def ensure_token():
    qa = c.load(c.TMP / 'afina004_qa_round7.json')
    tok = qa.get('user_token', '')
    code, _ = c.raw_call('/v1/integrations', None, 'GET', tok)
    if code == 200:
        return tok, qa
    st, login = c.raw_call('/v1/auth/login', {'userId': qa['userId'], 'pin': qa['pin']}, 'POST', qa['device_token'], replay=True)
    assert st == 200, ('login', st, login)
    qa['user_token'] = login['userToken']; qa['expires_at'] = login.get('expiresAt')
    c.save(c.TMP / 'afina004_qa_round7.json', qa)
    return qa['user_token'], qa

tok, qa = ensure_token()

def call(label, tool, args, timeout=300):
    t0 = time.time(); code, res = c.tool(tok, tool, args, timeout=timeout); el = round(time.time() - t0, 2)
    print(label, code, el, res.get('ok'), res.get('errorCode'), c.short(res)[:420].replace('\n', ' | '), flush=True)
    return {'http': code, 'elapsedSec': el, 'response': res}

log = {'userId': qa['userId'], 'steps': {}}
# Snapshot diary/initiative before (lists only; no delivery side effects).
log['steps']['diary_before'] = call('diary_before', 'memory:memory_diary', {'diary': 'afina_diary'}, timeout=60)
log['steps']['initiative_before'] = call('init_before', 'tasks:organizer_initiative', {'action': 'list'}, timeout=60)
cases = [
    ('e92', 'prj_3df7f54ce79c4348', 'job_5c2bba207d3c4314'),
    ('3f', 'prj_d8d4e739f0f94b90', 'job_5c3c053b81ae419b'),
]
for tag, pid, jid in cases:
    step = call(f'analyze_{tag}', 'curiosity:curiosity_lab', {
        'action': 'analyze_experiment', 'projectId': pid, 'jobId': jid,
    }, timeout=300)
    log['steps'][f'analyze_{tag}'] = step
    data = (step['response'].get('data') or {})
    if data.get('requestText'):
        (OUT / f'{tag}_analyze_prompt.txt').write_text(data['requestText'], encoding='utf-8')
    if data.get('rawResponse'):
        (OUT / f'{tag}_analyze_response.txt').write_text(data['rawResponse'], encoding='utf-8')
    for k in ('decision','hypothesisVerdict','observation','outcomeReview','newHypothesis','nextStep','flaws',
              'methodFit','measurementSource','timeOrigin','labelDependency','codeEvidence','verifiedPart',
              'publishable','dataBlockers','blockers','shared','diaryEventId','initiativeId','hypothesisVersion','status',
              'requestSha256','responseSha256','attempts','provider','model'):
        if k in data: print(tag, k, '=', str(data.get(k))[:600])
    log['steps'][f'explain_{tag}'] = call(f'explain_{tag}', 'curiosity:curiosity_project', {'action': 'explain', 'projectId': pid}, timeout=60)
    log['steps'][f'journal_{tag}'] = call(f'journal_{tag}', 'curiosity:curiosity_journal', {'projectId': pid}, timeout=60)
    (OUT / f'{tag}_log.json').write_text(json.dumps({k: log['steps'][k] for k in log['steps'] if k.endswith('_'+tag)}, ensure_ascii=False, indent=2), encoding='utf-8')
log['steps']['diary_after'] = call('diary_after', 'memory:memory_diary', {'diary': 'afina_diary'}, timeout=60)
log['steps']['initiative_after'] = call('init_after', 'tasks:organizer_initiative', {'action': 'list'}, timeout=60)
(OUT / 'live_exact_log.json').write_text(json.dumps(log, ensure_ascii=False, indent=2), encoding='utf-8')
print('SAVED', OUT)
