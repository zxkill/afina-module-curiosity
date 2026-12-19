# -*- coding: utf-8 -*-
"""Live raw-result path check: no conclusion/hypothesis revision before audited analysis."""
import json, pathlib, sys, time
sys.path.insert(0, r"C:\Users\zxkil\AppData\Local\Temp\opencode")
import afina004_common as c
sys.stdout.reconfigure(encoding="utf-8")
OUT = pathlib.Path(r"C:\Projects\AI_Jarvis\afina-004-artifacts\review24\raw_live")
OUT.mkdir(parents=True, exist_ok=True)
qa = c.load(c.TMP / 'afina004_qa_round24.json')
tok = qa['user_token']
def call(label, tool, args, timeout=180):
    t0=time.time(); code,res=c.tool(tok,tool,args,timeout=timeout); el=round(time.time()-t0,2)
    print(label, code, el, res.get('ok'), res.get('errorCode'), c.short(res)[:260].replace('\n',' | '), flush=True)
    return {'http':code,'elapsedSec':el,'response':res}
log={'steps':{}}
stamp=int(time.time())
log['steps']['topic']=call('topic','curiosity:curiosity_topics',{'action':'create','title':f'Сырой путь проверки {stamp}','originType':'free_choice','originNote':'тест сырого пути §24','explicitOwnerRequest':True})
tid=((log['steps']['topic']['response'].get('data') or {}).get('id') or '')
log['topicId']=tid
log['steps']['project']=call('project','curiosity:curiosity_project',{'action':'create','topicId':tid,
  'question':'Можно ли по сырому результату опыта до анализа объявлять гипотезу опровергнутой?',
  'motivation':'проверка границы до анализа','hypothesis':'Исходная гипотеза о бесплатном улучшении',
  'successCriteria':'исходный критерий проекта','stopCondition':'стоп'})
pid=((log['steps']['project']['response'].get('data') or {}).get('projectId') or '')
log['projectId']=pid
log['steps']['run']=call('run','curiosity:curiosity_lab',{'action':'run','projectId':pid,
  'attemptKey':f'raw_run_{stamp}','command':'python pause_experiment.py',
  'newHypothesis':'НЕВЕРНО: исходная гипотеза опровергнута и заменена до анализа',
  'observation':'Исходная гипотеза опровергнута: обрывов меньше ценой задержки.'}, timeout=300)
log['steps']['explain_after_run']=call('explain_run','curiosity:curiosity_project',{'action':'explain','projectId':pid})
log['steps']['journal_after_run']=call('journal_run','curiosity:curiosity_journal',{'projectId':pid})
log['steps']['share_after_run']=call('share_run','curiosity:curiosity_project',{'action':'share','projectId':pid})
# Direct record path with conclusion text and replacement hypothesis/criteria.
log['steps']['start_attempt']=call('start','curiosity:curiosity_project',{'action':'start_attempt','projectId':pid,
  'step':'Сырая попытка до анализа','attemptKey':f'raw_att_{stamp}','command':'python pause_experiment.py',
  'dataRefs':'synthetic_sequences.json','limitUnits':20,'timeoutSec':20,'cpu':1,'memoryMb':256,'diskMb':32})
att=((log['steps']['start_attempt']['response'].get('data') or {}).get('attemptId') or '')
log['attemptId']=att
log['steps']['record']=call('record','curiosity:curiosity_project',{'action':'record','projectId':pid,'attemptId':att,
  'outcome':'success','observation':'Гипотеза подтверждена и опровергнута, успех!',
  'newHypothesis':'НЕВЕРНО: новая гипотеза из сырого результата','newSuccessCriteria':'другой критерий до анализа'})
log['steps']['explain_after_record']=call('explain_record','curiosity:curiosity_project',{'action':'explain','projectId':pid})
log['steps']['journal_after_record']=call('journal_record','curiosity:curiosity_journal',{'projectId':pid})
log['steps']['share_after_record']=call('share_record','curiosity:curiosity_project',{'action':'share','projectId':pid})
log['steps']['diary_after']=call('diary','memory:memory_diary',{'diary':'afina_diary'},timeout=60)
log['steps']['initiative_after']=call('initiative','tasks:organizer_initiative',{'action':'list'},timeout=60)
(OUT/'raw_live.json').write_text(json.dumps(log,ensure_ascii=False,indent=2),encoding='utf-8')
# Independent structural checks
run_data=(log['steps']['run']['response'].get('data') or {})
ex_run=(log['steps']['explain_after_run']['response'].get('data') or {})
rec=log['steps']['record']['response']; rec_data=rec.get('data') or {}
ex_rec=(log['steps']['explain_after_record']['response'].get('data') or {})
j_run=(log['steps']['journal_after_run']['response'].get('displayText') or log['steps']['journal_after_run']['response'].get('text') or '')
j_rec=(log['steps']['journal_after_record']['response'].get('displayText') or log['steps']['journal_after_record']['response'].get('text') or '')
bad_words=['опровергн','подтвержден','подтверждён','компромисс','успех!']
checks={
 'run_text_neutral': not any(w in (log['steps']['run']['response'].get('text') or '').lower() for w in bad_words),
 'run_display_neutral': not any(w in (log['steps']['run']['response'].get('displayText') or log['steps']['run']['response'].get('text') or '').lower() for w in bad_words),
 'run_observation_neutral': not any(w in (run_data.get('observation') or '').lower() for w in bad_words),
 'run_observation_has_metrics_provenance': ('Метрики:' in (run_data.get('observation') or '') and 'Провенанс:' in (run_data.get('observation') or '')) or 'Отложенные синтетические примеры' in (run_data.get('observation') or ''),
 'run_hypothesis_unchanged': (run_data.get('hypothesisVersion')==1 and ex_run.get('hypothesis')=='Исходная гипотеза о бесплатном улучшении' and str(ex_run.get('version'))=='1'),
 'run_not_shared': (run_data.get('shared')==False and not run_data.get('diaryEventId') and not run_data.get('initiativeId')),
 'run_share_silent': ((log['steps']['share_after_run']['response'].get('data') or {})=={} or 'тишину' in (log['steps']['share_after_run']['response'].get('text') or '')),
 'run_explain_no_analysis': (ex_run.get('lastAnalysisDecision')=='' and ex_run.get('lastAnalysisPublishable')==False),
 'run_attempts_observation_neutral': all(not any(w in str(a.get('observation','')).lower() for w in bad_words) for a in (ex_run.get('attempts') or [])),
 'run_journal_neutral': all(x not in j_run.lower() for x in ('[hypothesis_changed]','[conclusion]','[analysis]')) and 'ожидает научного анализа' in j_run.lower() and not any(x in j_run.lower() for x in ('подтверждено','компромисс')),
 'record_accepted': (log['steps']['record']['response'].get('ok')==True and bool(att)),
 'record_text_neutral': not any(w in (rec.get('text') or '').lower() for w in bad_words),
 'record_hypothesis_criteria_unchanged': (ex_rec.get('hypothesis')=='Исходная гипотеза о бесплатном улучшении' and str(ex_rec.get('version'))=='1' and 'новая гипотеза' not in (ex_rec.get('hypothesis') or '').lower() and 'criteria_changed' not in j_rec.lower()),
 'record_not_shared': (rec_data.get('analysisPending')==True and ((log['steps']['share_after_record']['response'].get('data') or {})=={} or 'тишину' in (log['steps']['share_after_record']['response'].get('text') or ''))),
 'record_explain_no_analysis': (ex_rec.get('lastAnalysisDecision')=='' and ex_rec.get('lastAnalysisPublishable')==False),
 'record_attempts_observation_neutral': all(not any(w in str(a.get('observation','')).lower() for w in bad_words) for a in (ex_rec.get('attempts') or [])),
 'record_journal_neutral': all(x not in j_rec.lower() for x in ('[hypothesis_changed]','[conclusion]','[analysis]')) and 'результат ожидает научного анализа' in j_rec.lower(),
}
# Diary/initiative do not gain an entry for this topic
topic_line=[l for l in (log['steps']['diary_after']['response'].get('data') or {}).get('entries',[]) if 'Сырой путь проверки' in (l.get('content') or '')]
checks['diary_no_new_topic_entry']=len(topic_line)==0
init_text=json.dumps((log['steps']['initiative_after']['response'].get('data') or {}),ensure_ascii=False)
checks['initiative_no_new_topic_entry']='Сырой путь проверки' not in init_text
(OUT/'raw_checks.json').write_text(json.dumps(checks,ensure_ascii=False,indent=2),encoding='utf-8')
print('CHECKS', checks)
print('ALL', all(checks.values()))
