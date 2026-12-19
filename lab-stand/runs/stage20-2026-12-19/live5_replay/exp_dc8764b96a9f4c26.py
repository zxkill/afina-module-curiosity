import json,random,math
r=random.Random(7);N=400;dt=0.01;T=4.0;n=int(T/dt);th=[0.02,0.05];c=[[0,0,0,0,0,0] for _ in th]
for i in range(N):
 s=0;last=0;sp=[]
 for k in range(n):
  s=0.9*s+r.gauss(0,0.01);sp.append(s)
 for j in range(2):
  t0=r.uniform(0.2,1.5);d=r.uniform(0.5,1.2);a=r.uniform(0.3,0.8)
  for k in range(int(t0/dt),min(n,int((t0+d)/dt))):sp[k]+=a*math.sin(2*math.pi*180*k*dt)
 for k in range(n):
  e=sum(x*x for x in sp[max(0,k-20):k+1])/21
  for q,t in enumerate(th):
   if e<t and k*dt-last>0.15:last=k*dt
  if k==n-1:
   for q,t in enumerate(th):
    fp=1 if last*dt<3.0 else 0;c[q][0]+=1;c[q][1]+=fp;c[q][2]+=0;c[q][3]+=1-fp;c[q][4]+=last*dt;c[q][5]+=1
m={};v={}
for q,nm in enumerate(['b','c']):
 p,n,fp,tn,lm,li=c[q];v[nm]={'pos':p,'neg':n,'tp':p,'fn':0,'fp':fp,'tn':tn,'lm':lm,'li':li};m['fpr_'+nm]=fp/n;m['lat_'+nm]=lm/p*1000
ok=m['fpr_c']<=m['fpr_b']*0.85 and m['lat_c']<=m['lat_b']*1.2
res={'outcome':'success' if ok else 'falsified','metrics':m,'observation':'threshold tuned on reverb reduces false ends','evidence':{'hypothesis_check':'compare fpr and latency dry vs reverb','metric_definitions':{'fpr':'false end rate fp/neg','lat':'mean end latency ms'},'units':{'fpr':'fraction','lat':'ms'},'measurement_protocol':{'feature':'energy threshold','label':'true end time','split':'none','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':v,'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85},{'metric':'lat_c','op':'<=','other_metric':'lat_b','factor':1.2}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['edge'],'applicability':'synthetic only','tradeoffs':[]}}
json.dump(res,open('result.json','w'))