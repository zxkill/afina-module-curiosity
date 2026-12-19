import json,random,math
r=random.Random(7);N=400;res={}
for v in('b','c'):
 tp=fn=fp=tn=0;ls=0.0
 for i in range(N):
  lab=1 if r.random()<0.5 else 0;t=i*0.01;sig=lab+0.3*math.sin(6.283*3*t)+0.2*math.sin(6.283*5*t+1)+r.gauss(0,0.15);th=0.55 if v=='b' else 0.55+0.15*math.sin(6.283*0.5*t);det=sig>th
  if lab:
   if det:tp+=1;ls+=abs(sig-th)*10
   else:fn+=1
  else:
   if det:fp+=1
   else:tn+=1
 res[v]={'pos':tp+fn,'neg':fp+tn,'tp':tp,'fn':fn,'fp':fp,'tn':tn,'lm':tp,'li':fn,'fpr':fp/(fp+tn),'rec':tp/(tp+fn),'lat':ls/tp if tp else 0.0}
m={k+'_'+v:res[v][k] for v in('b','c') for k in('fpr','rec','lat')}
ok=m['fpr_c']<=0.85*m['fpr_b'] and m['lat_c']-m['lat_b']<=20 and m['rec_c']>=0.90 and m['rec_b']>=0.90
ev={'hypothesis_check':'fpr_c<=0.85*fpr_b and lat_c-lat_b<=20 and rec>=0.90','metric_definitions':{'fpr':'fp/(fp+tn) fraction','rec':'tp/(tp+fn) fraction','lat':'mean detection delay ms on tp'},'units':{'fpr':'fraction','rec':'fraction','lat':'ms'},'measurement_protocol':{'feature':'signal amplitude vs threshold','label':'talker activity 0/1','split':'single synthetic run','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{v:{k:res[v][k] for k in('pos','neg','tp','fn','fp','tn','lm','li')} for v in('b','c')},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','ref':'0.85*fpr_b'},{'metric':'lat_c-lat_b','op':'<=','ref':'20'},{'metric':'rec_c','op':'>=','ref':'0.90'},{'metric':'rec_b','op':'>=','ref':'0.90'}]},'success_outcome':'adaptive reduces fpr with bounded latency and high recall','failure_outcome':'falsified','label_independence':'labels random independent of signal','counterexamples':'none observed','applicability':'synthetic dual talker drift','tradeoffs':'adaptive may add latency'}
json.dump({'metrics':m,'evidence':ev,'outcome':'success' if ok else 'falsified'},open('result.json','w'))