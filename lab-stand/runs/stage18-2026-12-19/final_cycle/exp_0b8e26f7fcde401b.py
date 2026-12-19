import json,random
R=random.Random(7);N=400
s=[(R.random()<0.5,R.random()) for _ in range(N)]
def run(rev,th):
 tp=fn=fp=tn=0;lm=[]
 for y,x in s:
  v=x+(0.25*R.random() if rev else 0)
  d=v>th
  if y:
   if d: tp+=1;lm.append(20+ (8 if rev else 0))
   else: fn+=1
  else:
   if d: fp+=1
   else: tn+=1
 return dict(pos=tp+fn,neg=fp+tn,tp=tp,fn=fn,fp=fp,tn=tn,lm=tp,li=fn,lat=sum(lm)/tp if tp else 0)
b=run(False,0.5);c=run(True,0.62)
m={'fpr_b':b['fp']/b['neg'],'fpr_c':c['fp']/c['neg'],'lat_b':b['lat'],'lat_c':c['lat'],'rec_b':b['tp']/b['pos'],'rec_c':c['tp']/c['pos']}
ok=m['fpr_c']<=m['fpr_b']*0.85 and m['lat_c']<=m['lat_b']*1.2
res={'outcome':'success' if ok else 'falsified','metrics':m,'observation':'paired dry vs reverb threshold test','evidence':{'hypothesis_check':'FPR drop >=15% and latency rise <=20%','metric_definitions':{'fpr':'fp/neg fraction','lat':'mean tp latency ms','rec':'tp/pos fraction'},'units':{'fpr':'fraction','lat':'ms','rec':'fraction'},'measurement_protocol':{'feature':'reverb flag','label':'speech end truth','split':'same synthetic set','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':{k:b[k] for k in ('pos','neg','tp','fn','fp','tn','lm','li')},'c':{k:c[k] for k in ('pos','neg','tp','fn','fp','tn','lm','li')}},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85,'offset':0},{'metric':'lat_c','op':'<=','other_metric':'lat_b','factor':1.2,'offset':0}],'success_outcome':'success','failure_outcome':'falsified'},'comparisons':[{'metric':'fpr','baseline':m['fpr_b'],'candidate':m['fpr_c'],'better':'lower'},{'metric':'lat','baseline':m['lat_b'],'candidate':m['lat_c'],'better':'lower'}],'label_independence':False,'counterexamples':['tp=0 guard'],'applicability':'synthetic only','tradeoffs':['recall may fall']}}
json.dump(res,open('result.json','w'))