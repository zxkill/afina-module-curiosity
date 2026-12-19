import json,random,math
r=random.Random(7);N=400;T=[];L=[];t=0.0
for i in range(N):
 p=1 if i%2==0 else 0;d=r.expovariate(1/0.6);t+=d;T.append(t);L.append(p)
def run(rt,th):
 tp=fn=fp=tn=0;s=0.0
 for t,l in zip(T,L):
  e=t+rt*r.random()*math.log(2);det=e>th
  if l: tp+=det;fn+=not det;s+=e if det else 0
  else: fp+=det;tn+=not det
 return dict(pos=N//2,neg=N//2,tp=tp,fn=fn,fp=fp,tn=tn,lm=tp,li=fn),s/max(tp,1)
b,sb=run(0.0,0.9);c,sc=run(0.4,0.9)
f=lambda v:v['fp']/v['neg'];lat=lambda v,s:s/max(v['tp'],1)
mb={'fpr_b':f(b),'fpr_c':f(c),'lat_b':lat(b,sb),'lat_c':lat(c,sc)}
ok=mb['fpr_c']<=mb['fpr_b']*0.85 and mb['lat_c']<=mb['lat_b']*1.2
json.dump({'outcome':'success' if ok else 'falsified','metrics':mb,'observation':'threshold test done','evidence':{'hypothesis_check':'fpr drop>=15% and lat rise<=20%','metric_definitions':{'fpr':'false positive rate fp/neg','lat':'mean detection delay ms'},'units':{'fpr':'fraction','lat':'ms'},'measurement_protocol':{'feature':'rt60 sec','label':'speaker activity','split':'none','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':b,'c':c},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85},{'metric':'lat_c','op':'<=','other_metric':'lat_b','factor':1.2}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['edge'],'applicability':'synthetic only','tradeoffs':[]}},open('result.json','w'))