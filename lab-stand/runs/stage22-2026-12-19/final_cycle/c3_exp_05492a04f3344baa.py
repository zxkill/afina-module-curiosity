import json,random,math
r=random.Random(7);N=4000;th=[0.35,0.45,0.55];res={}
for k,t in enumerate(th):
 tp=fn=fp=tn=0;L=0.0
 for i in range(N):
  y=1 if i%2==0 else 0;x=(0.9 if y else 0.0)+r.gauss(0,0.35)+(0.25 if k==2 else 0.0)*math.sin(i*0.1)
  d=x>t
  if y and d:tp+=1;L+=abs(i%17)
  elif y:fn+=1
  elif d:fp+=1
  else:tn+=1
 res['v%d'%k]={'pos':tp+fn,'neg':fp+tn,'tp':tp,'fn':fn,'fp':fp,'tn':tn,'lm':tp,'li':fn,'L':L}
json.dump(res,open('result.json','w'))