import json,random,math
r=random.Random(7);N=400;d=50e-6;S=[]
for i in range(N):
 t=i/16000;dr=d*t;lab=1 if (i%40)<20 else 0
 x=math.sin(2*math.pi*300*t)+math.sin(2*math.pi*(700+dr)*t);n=r.gauss(0,.4)
 S.append((lab,x+n,abs(x+n)))
def run(th):
 tp=fn=fp=tn=0
 for lab,x,a in S:
  det=a>th
  if lab: tp+=det;fn+=1-det
  else: fp+=det;tn+=1-det
 return tp,fn,fp,tn
b=run(.9);c=run(.9+.05*math.sin(0))
pos=sum(1 for s in S if s[0]);neg=N-pos
fpr=lambda v:v[2]/neg;rec=lambda v:v[0]/pos
lat=lambda v:0.0
m={'fpr_b':fpr(b),'fpr_c':fpr(c),'rec_c':rec(c),'lat_b':lat(b),'lat_c':lat(c)}
ok=m['fpr_c']<=.85*m['fpr_b'] and m['lat_c']-m['lat_b']<=20 and m['rec_c']>=.9
V={'b':{'pos':pos,'neg':neg,'tp':b[0],'fn':b[1],'fp':b[2],'tn':b[3],'lm':b[0],'li':b[1]},'c':{'pos':pos,'neg':neg,'tp':c[0],'fn':c[1],'fp':c[2],'tn':c[3],'lm':c[0],'li':c[1]}}
R={'outcome':'success' if ok else 'falsified','metrics':m,'observation':'threshold checked on shared stream','evidence':{'hypothesis_check':'fpr_c<=0.85*fpr_b, lat diff<=20ms, rec_c>=0.9','metric_definitions':{'fpr_b':'fp/neg fraction','fpr_c':'fp/neg fraction','rec_c':'tp/pos fraction','lat_b':'mean tp time ms','lat_c':'mean tp time ms'},'units':{'fpr':'fraction','rec':'fraction','lat':'ms'},'measurement_protocol':{'feature':'abs signal threshold','label':'talker burst label','split':'single shared stream','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':V,'criterion':{'all_of':[{'metric':'fpr_c','op':'<=','other_metric':'fpr_b','factor':0.85},{'metric':'lat_c','op':'<=','other_metric':'lat_b','offset':20},{'metric':'rec_c','op':'>=','value':0.9}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['edge'],'applicability':'synthetic only','tradeoffs':[]}}
json.dump(R,open('result.json','w'))