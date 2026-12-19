import json,random,math
r=random.Random(7);N=4000;T=[];L=[];S=[]
for i in range(N):
 l=int(r.random()<.5);t=r.random()*1000;s=(1.2 if l else 0)+r.gauss(0,1)+.9*math.sin(2*math.pi*t/1000);T.append(t);L.append(l);S.append(s)
def run(th):
 tp=fn=fp=tn=lm=li=0;sm=0.
 for t,l,s in zip(T,L,S):
  d=s>th
  if l and d:tp+=1;sm+=t;lm+=1
  elif l:fn+=1;li+=1
  elif d:fp+=1
  else:tn+=1
 return {'pos':tp+fn,'neg':fp+tn,'tp':tp,'fn':fn,'fp':fp,'tn':tn,'lm':lm,'li':li},(sm/lm if lm else 0.)
b,lb=run(.9);c,lc=run(1.4);fb=b['fp']/b['neg'];fc=c['fp']/c['neg'];red=(fb-fc)/fb if fb else 0;dl=lc-lb
m={'fpr_b':fb,'fpr_c':fc,'lat_b':lb,'lat_c':lc,'red':red,'dl':dl}
ev={'hypothesis_check':'paired sweep; success iff red>=0.15 and dl<=20','metric_definitions':{'fpr_b':'fp/neg fraction','fpr_c':'fp/neg fraction','lat_b':'mean tp time ms','lat_c':'mean tp time ms','red':'(fpr_b-fpr_c)/fpr_b fraction','dl':'lat_c-lat_b ms'},'units':{'fpr_b':'fraction','fpr_c':'fraction','lat_b':'ms','lat_c':'ms','red':'fraction','dl':'ms'},'measurement_protocol':{'feature':'threshold on synthetic signal; unitless','label':'true speaker activity; binary','split':'same seeded stream for both thresholds','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':b,'c':c},'criterion':{'all_of':[{'metric':'red','op':'>=','value':0.15},{'metric':'dl','op':'<=','value':20}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':{'labels_independent_from_feature':False,'note':'signal drives label'},'counterexamples':['label-correlated signal'],'applicability':'synthetic only','tradeoffs':'higher threshold lowers fpr but raises latency'}
json.dump({'metrics':m,'evidence':ev,'outcome':'success' if red>=.15 and dl<=20 else 'falsified'},open('result.json','w'))