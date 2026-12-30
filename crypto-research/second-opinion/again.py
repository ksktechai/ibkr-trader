"""C1, C2 and C3 written a second time, independently of the Java program. Prints end value, round trips, fees, matched end, worst fall."""
import csv,sys,math,glob
from datetime import date,timedelta
E0=date(1970,1,1)
def load(d,h):
    D={int(r[0])//86400:float(r[4]) for r in csv.reader(open(d)) if r}
    H={int(r[0]):float(r[1]) for r in csv.reader(open(h)) if r}
    return D,H
def other(rule,D,t,held,since,blocked):
    """Returns (action, blocked after a time-limit sale). blocked is lifted by a close at or above its 20-day mean."""
    c=D[t-1]
    if rule=='C2':
        if held: return ('sell' if c<min(D[k] for k in range(t-11,t-1) if k in D) else None),False
        prior=[D.get(k) for k in range(t-21,t-1)]
        return ('buy' if None not in prior and all(c>x for x in prior) else None),False
    w=[D[k] for k in range(t-20,t) if k in D]; mean=sum(w[::-1])/len(w)
    if c>=mean: return ('sell' if held else None),False
    if held: return ('sell',True) if t-since>=20 else (None,False)
    var=sum((x-mean)**2 for x in w[::-1])/len(w)
    return ('buy' if len(w)==20 and not blocked and c<mean-2*math.sqrt(var) else None),blocked

def run(coins,share,fee,gap,minfee=0,weekday=False,rule='C1'):
    s=(date(2018,1,1)-E0).days; e=(date(2026,9,30)-E0).days
    cash=1000.; q=[0.,0.]; known=[]; 
    for D,H in coins:
        k=s-1
        while k not in D:k-=1
        known.append(D[k])
    eq=[];sh=[];trips=0;fees=0;since=[None,None];blocked=[False,False]
    for t in range(s,e+1):
        acc=cash+sum(a*b for a,b in zip(q,known)); act=[]
        for n,(D,H) in enumerate(coins):
            if rule=='C3' and blocked[n] and t-1 in D:
                z=[D[k] for k in range(t-20,t) if k in D]; blocked[n]=D[t-1]<sum(z[::-1])/len(z)
            y=t-1; wd=(E0+timedelta(y)).weekday()<5
            if y not in D or (weekday and not wd): act.append(None);continue
            if rule!='C1':
                a,b=other(rule,D,t,q[n]>0,since[n],blocked[n]); blocked[n]=b; act.append(a); continue
            w=[D[k] for k in range(t-100,t) if k in D]
            up=D[y]>sum(w[::-1])/len(w)
            act.append('sell' if not up else ('buy' if len(w)>=98 else None))
        for side in('sell','buy'):
            for i,(D,H) in enumerate(coins):
                if act[i]!=side or (side=='sell')!=(q[i]>0): continue
                p=next((H[t*86400+h*3600] for h in range(1,24) if t*86400+h*3600 in H),None)
                if p is None: continue
                if side=='sell':
                    v=q[i]*p*(1-gap); f=max(v*fee,minfee); cash+=v-f; q[i]=0; trips+=1; fees+=f; since[i]=None
                else:
                    m=min(share/2*acc,cash); v=min(m/(1+fee),m-minfee)
                    n=math.floor(v/(p*(1+gap))*1e6+1e-9)/1e6; v=n*p*(1+gap)
                    if v<10: continue
                    f=max(v*fee,minfee); cash-=v+f; q[i]=n; fees+=f; since[i]=t
        for i,(D,H) in enumerate(coins):
            if t in D: known[i]=D[t]
        val=[a*b for a,b in zip(q,known)]; tot=cash+sum(val); sh.append([v/tot for v in val] if t<e else None)
        if t==e:
            sold=0
            for i in(0,1):
                if q[i]>0: v=q[i]*known[i]*(1-gap); f=max(v*fee,minfee); sold+=v-f; fees+=f; trips+=1
            sh[-1]=[v/tot for v in val]; tot=cash+sold
        eq.append(tot)
    w=[sum(x[i] for x in sh)/len(sh) for i in(0,1)]
    m=1000.; 
    prev=[]
    for D,H in coins:
        k=s-1
        while k not in D:k-=1
        prev.append(D[k])
    for t in range(s,e+1):
        r=0
        for i,(D,H) in enumerate(coins):
            if t in D: r+=w[i]*(D[t]/prev[i]-1); prev[i]=D[t]
        m*=1+r
    top=1000;dd=0
    for x in eq: top=max(top,x); dd=max(dd,1-x/top)
    return eq[-1],trips,fees,m,dd
if __name__=='__main__':
    d=sys.argv[1]; c=[load(f'{d}/{x}_1440.csv',f'{d}/{x}_60.csv') for x in('XBTUSD','ETHUSD')]
    for rule in sys.argv[2:] or ['C1']:
        print(rule)
        for s in(.15,.25,.5,1.):
            for f,g,mf in((.001,.0005,0),(.002,.001,0),(.001,.0005,2),(.008,.0005,0)):
                print(s,f,g,mf,'%.2f %d %.2f %.2f %.6f'%run(c,s,f,g,mf,False,rule))
        print('weekday','%.2f %d %.2f %.2f %.6f'%run(c,.15,.001,.0005,0,True,rule))
