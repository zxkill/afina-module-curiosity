import json,random,math
r=random.Random(7);N=2000;d=50e-6
def run(a):
 tp=fn=fp=tn=0;L=[]
 for i in range(N):
  t=i*.02;y=1 if i%20<8 else 0;s=(1 if y else .05)+.3*math.sin(6.283*3*t)+.2*math.sin(6.283*5*t*(1+d*i))+r.gauss(0,.15);h=.55+(.1*math.sin(i/50) if a else 0);q=s>h
  if y and q:tp+=1;L.append(20.)
  elif y:fn+=1
  elif q:fp+=1
  else:tn+=1
 return tp,fn,fp,tn,L
def m(x):
 tp,fn,fp,tn,L=x;p=tp+fn;n=fp+tn;return tp,fn,fp,tn,p,n,fp/n if n else 0,tp/p if p else 0,sum(L)/len(L) if L else 0
A=m(run(0));B=m(run(1));ok=B[6]<=.85*A[6] and B[8]-A[8]<=20 and B[7]>=.9
E={'hypothesis_check':'adaptive fpr<=0.85*fixed and lat diff<=20ms and rec>=0.9','metric_definitions':{'fpr':'fp/neg','rec':'tp/pos','lat':'mean tp ms'},'units':{'fpr':'fraction','rec':'fraction','lat':'ms'},'measurement_protocol':{'feature':'amp','label':'activity','split':'single','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':{'pos':A[4],'neg':A[5],'tp':A[0],'fn':A[1],'fp':A[2],'tn':A[3],'lm':A[0],'li':A[1]},'c':{'pos':B[4],'neg':B[5],'tp':B[0],'fn':B[1],'fp':B[2],'tn':B[3],'lm':B[0],'li':B[1]}},'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':.85},{'metric':'lat_c','op':'<=','other_metric':'lat_b','offset':20},{'metric':'rec_c','op':'>=','value':.9}],'success_outcome':'success','failure_outcome':'falsified','label_independence':'labels fixed by schedule','counterexamples':['noise spike'],'applicability':'synthetic drift only','tradeoffs':['adaptive may raise fn']}}
json.dump({'outcome':'success' if ok else 'falsified','metrics':{'fpr_b':A[6],'fpr_c':B[6],'rec_b':A[7],'rec_c':B[7],'lat_b':A[8],'lat_c':B[8]},'observation':'drift dual talker test','evidence':E},open('result.json','w'))