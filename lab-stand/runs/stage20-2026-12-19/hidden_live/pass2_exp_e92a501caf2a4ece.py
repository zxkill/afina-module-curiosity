import json,random
r=random.Random(7);N=4000;b=[]
for i in range(N):
 y=1 if r.random()<0.2 else 0;s=r.gauss(0.9 if y else 0.0,0.5);t=r.expovariate(0.05);b.append((y,s,t))
def ev(th):
 tp=fn=fp=tn=0;L=0.0
 for y,s,t in b:
  d=s>=th
  if y and d:tp+=1;L+=t
  elif y:fn+=1
  elif d:fp+=1
  else:tn+=1
 return tp,fn,fp,tn,L
bb=ev(0.4);cc=ev(0.85)
fprb=bb[2]/(bb[2]+bb[3]);fprc=cc[2]/(cc[2]+cc[3]);rec=cc[0]/(cc[0]+cc[1]);lat=cc[4]/cc[0] if cc[0] else 0.0
ok=fprc<=0.85*fprb and rec>=0.92 and lat<=35
out='success' if ok else 'falsified'
res={'outcome':out,'metrics':{'fpr_b':fprb,'fpr_c':fprc,'rec_c':rec,'lat_c':lat},'observation':'paired synthetic threshold test','evidence':{'hypothesis_check':'fpr_c<=0.85*fpr_b and rec_c>=0.92 and lat_c<=35','metric_definitions':{'fpr_b':'fp/(fp+tn) fraction','fpr_c':'fp/(fp+tn) fraction','rec_c':'tp/(tp+fn) fraction','lat_c':'mean tp detection time ms'},'units':{'fpr':'fraction','rec':'fraction','lat':'ms'},'measurement_protocol':{'feature':'signal score and event time','label':'synthetic anomaly flag','split':'same full synthetic set','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':{'pos':bb[0]+bb[1],'neg':bb[2]+bb[3],'tp':bb[0],'fn':bb[1],'fp':bb[2],'tn':bb[3],'lm':bb[0],'li':bb[1]},'c':{'pos':cc[0]+cc[1],'neg':cc[2]+cc[3],'tp':cc[0],'fn':cc[1],'fp':cc[2],'tn':cc[3],'lm':cc[0],'li':cc[1]}},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85,'offset':0},{'metric':'rec_c','op':'>=','value':0.92},{'metric':'lat_c','op':'<=','value':35}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['zero tp guard'],'applicability':'synthetic stream only','tradeoffs':[]}}
json.dump(res,open('result.json','w'))