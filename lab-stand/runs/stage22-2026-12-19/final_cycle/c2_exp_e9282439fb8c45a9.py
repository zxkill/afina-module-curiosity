import json,random
r=random.Random(7)
def run(tone,th):
 tp=fn=fp=tn=0;lat=[]
 for i in range(400):
  y=1 if i%2 else 0
  s=(0.6 if y else 0.1)+r.gauss(0,0.15)+(0.35 if tone else 0)
  d=s>th
  if y and d: tp+=1;lat.append(20+abs(r.gauss(0,10)))
  elif y: fn+=1
  elif d: fp+=1
  else: tn+=1
 return tp,fn,fp,tn,lat
def m(tp,fn,fp,tn,lat):
 return {'fpr':fp/(fp+tn),'lat':sum(lat)/len(lat) if lat else 0}
res={}
for name,tone,th in [('b',0,0.5),('c',1,0.5)]:
 tp,fn,fp,tn,lat=run(tone,th)
 res[name]={'pos':tp+fn,'neg':fp+tn,'tp':tp,'fn':fn,'fp':fp,'tn':tn,'lm':tp,'li':fn}
 res[name+'_m']=m(tp,fn,fp,tn,lat)
red=(res['b_m']['fpr']-res['c_m']['fpr'])/res['b_m']['fpr'] if res['b_m']['fpr'] else 0
dl=res['c_m']['lat']-res['b_m']['lat']
ok=red>=0.15 and dl<=20
out='success' if ok else 'falsified'
metrics={'fpr_b':res['b_m']['fpr'],'fpr_c':res['c_m']['fpr'],'lat_b':res['b_m']['lat'],'lat_c':res['c_m']['lat'],'red':red,'dl':dl}
ev={'hypothesis_check':'tone threshold reduces fpr vs clean with latency growth <=20ms','metric_definitions':{'fpr':'fp/(fp+tn) fraction','lat':'mean detection latency ms on tp','red':'relative fpr reduction fraction','dl':'latency difference ms'},'units':{'fpr':'fraction','lat':'ms','red':'fraction','dl':'ms'},'measurement_protocol':{'feature':'signal amplitude vs threshold','label':'synthetic talker truth','split':'single fixed synthetic stream','latency_measured_on':'tp','latency_imputed_on':'fn','latency_measured_unit':'ms','latency_metric_basis':'detected_only'},'variants':{'b':res['b'],'c':res['c']},'criterion':{'all_of':[{'metric':'red','op':'>=','value':0.15},{'metric':'dl','op':'<=','value':20}],'success_outcome':'success','failure_outcome':'falsified'},'label_independence':False,'counterexamples':['zero fpr edge'],'applicability':'synthetic dual-talker tone only','tradeoffs':['latency may increase']}
json.dump({'outcome':out,'metrics':metrics,'observation':'tone threshold tested','evidence':ev},open('result.json','w'))