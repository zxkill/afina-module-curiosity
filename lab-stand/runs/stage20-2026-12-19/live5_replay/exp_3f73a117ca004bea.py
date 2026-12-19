import json,random,math
R=random.Random(7);N=400;T=0.02;rt=0.4;d=[]
for i in range(N):
 y=1 if R.random()<0.5 else 0;e=sum(math.exp(-k*T/rt) for k in range(20));s=(1.0 if y else 0.15)+R.gauss(0,0.12)*e;d.append((y,s))
def ev(th):
 tp=fn=fp=tn=0;L=[]
 for y,s in d:
  p=s>th
  if y and p:tp+=1;L.append(20.0+10.0*abs(s-th))
  elif y:fn+=1
  elif p:fp+=1
  else:tn+=1
 return tp,fn,fp,tn,L
b=ev(0.55);c=ev(0.75)
def m(v):
 tp,fn,fp,tn,L=v;return {'fpr':fp/(fp+tn),'lat':sum(L)/max(1,len(L))}
mb=m(b);mc=m(c);ok=mc['fpr']<=0.85*mb['fpr'] and mc['lat']<=1.2*mb['lat']
res={'outcome':'success' if ok else 'falsified','metrics':{'fpr_b':mb['fpr'],'fpr_c':mc['fpr'],'lat_b':mb['lat'],'lat_c':mc['lat']},'observation':'threshold tradeoff tested','evidence':{'hypothesis_check':'c fpr<=0.85*b and lat<=1.2*b','metric_definitions':{'fpr':'false positive rate fp/(fp+tn)','lat':'mean detection delay ms on tp'},'units':{'fpr':'fraction','lat':'ms'},'measurement_protocol':{'feature':'signal threshold','label':'talker truth','split':'single synthetic stream','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':{'pos':b[0]+b[1],'neg':b[2]+b[3],'tp':b[0],'fn':b[1],'fp':b[2],'tn':b[3],'lm':b[0],'li':b[1]},'c':{'pos':c[0]+c[1],'neg':c[2]+c[3],'tp':c[0],'fn':c[1],'fp':c[2],'tn':c[3],'lm':c[0],'li':c[1]}},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85},{'metric':'lat_c','op':'<=','other_metric':'lat_b','factor':1.2}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['edge'],'applicability':'synthetic only','tradeoffs':[]}}
json.dump(res,open('result.json','w'))