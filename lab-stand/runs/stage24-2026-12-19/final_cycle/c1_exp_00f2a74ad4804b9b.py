import json,random
R=random.Random(7);T=[(i%2,[R.gauss(0,1)+(i%2)*1.2+R.gauss(0,1) for _ in range(8)]) for i in range(400)]
def run(nb):
 th=1.0;tp=fn=fp=tn=0;ls=0.0
 for y,x in T:
  s=(sum(x[2:6])/4) if nb else (sum(x)/8);d=s>th
  if y and d:tp+=1;ls+=abs(s-th)*10
  elif y:fn+=1
  elif d:fp+=1
  else:tn+=1
 return tp,fn,fp,tn,ls/tp if tp else 0.0
a=run(0);b=run(1)
def m(z):
 tp,fn,fp,tn,l=z;return {'pos':tp+fn,'neg':fp+tn,'tp':tp,'fn':fn,'fp':fp,'tn':tn,'lm':l,'li':0.0}
V={'w':m(a),'n':m(b)}
met={'fpr_w':V['w']['fp']/V['w']['neg'],'fpr_n':V['n']['fp']/V['n']['neg'],'rec_w':V['w']['tp']/V['w']['pos'],'rec_n':V['n']['tp']/V['n']['pos'],'lat_w':V['w']['lm'],'lat_n':V['n']['lm']}
ok=met['fpr_n']<=0.85*met['fpr_w'] and met['lat_n']-met['lat_w']<=20 and met['rec_n']>=0.9 and met['rec_w']>=0.9
E={'hypothesis_check':'paired fpr and latency criteria','metric_definitions':{'fpr':'fp/(fp+tn) fraction','rec':'tp/(tp+fn) fraction','lat':'mean abs(s-th)*10 ms over tp'},'units':{'fpr':'fraction','rec':'fraction','lat':'ms'},'measurement_protocol':{'feature':'band energy score','label':'synthetic talker event','split':'single fixed set','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':V,'criterion':{'all_of':[{'metric':'fpr_n','op':'<=','other_metric':'fpr_w','factor':0.85},{'metric':'lat_n','op':'<=','other_metric':'lat_w','offset':20},{'metric':'rec_n','op':'>=','value':0.9},{'metric':'rec_w','op':'>=','value':0.9}],'success_outcome':'success','failure_outcome':'failure'},'label_independence':'labels fixed synthetic parity','counterexamples':['noise shift may inflate fpr'],'applicability':'synthetic only','tradeoffs':'latency vs recall'}
json.dump({'ok':ok,'metrics':met,'evidence':E},open('result.json','w'))