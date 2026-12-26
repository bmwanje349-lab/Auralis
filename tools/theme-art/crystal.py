from lib import *
x,y=grid(); F=1300.0; CY=1150.0; FLOOR=-3.2
dx=(x-W/2)/F; dy=(CY-y)/F
img=ramp(y/H,[(0,0x07051A),(0.35,0x120C36),(0.55,0x2A2670),(0.66,0x151242),(1,0x05040F)])
# rock walls in soft layers, darker toward the edges
for k,(sc,c_,open_) in enumerate(((300,0x171244,0.20),(190,0x0E0A2C,0.34),(120,0x070515,0.47))):
    n=fbm(x/sc+k*9,y/sc+k*4,6,0.55)
    wall=np.abs((x-W/2)/W)+(n-0.5)*0.55+0.22*smooth(500,0,y)
    m=smooth(open_,open_+0.012,wall)
    tex=ridged(x/(sc*0.45)+k,y/(sc*0.8),5)
    lit=np.clip((tex-np.roll(tex,7,1)*1.0)*np.sign(x-W/2)*3,0,1)
    cc=col(c_)*(0.55+0.9*tex)[...,None]+col(0x4A48C0)*(lit*0.22)[...,None]
    img=mix(img,cc,m)
img+=(np.exp(-(((x-W/2)/260)**2+((y-1100)/330)**2))*0.55)[...,None]*col(0x5A78FF)
def crystal(base,axis,rad,length,color,glow=1.0,seed=0):
    """hexagonal prism with a pointed tip, intersected exactly with the camera rays"""
    global img
    base=np.array(base,np.float32); a=np.array(axis,np.float32); a/=np.linalg.norm(a)
    u=np.cross(a,[0.3,0.1,1]); u/=np.linalg.norm(u); v=np.cross(a,u)
    planes=[]
    tip=rad*1.7
    r2=np.random.default_rng(seed+11)
    turn=r2.random()*6.28
    for i in range(6):
        g=turn+i*np.pi/3
        n=np.cos(g)*u+np.sin(g)*v
        rr=rad*(0.86+0.28*r2.random())
        planes.append((n,n@base+rr))
        nt=n*tip+a*rr; nt/=np.linalg.norm(nt)
        planes.append((nt,nt@(base+a*(length-tip)+n*rr)))
    planes.append((-a,-a@base))
    # screen bounds
    pts=[base+u*s*rad*1.6+v*t*rad*1.6+a*l for s in (-1,1) for t in (-1,1) for l in (0,length*1.02)]
    px=[W/2+F*p[0]/max(p[2],1) for p in pts]; py=[CY-F*p[1]/max(p[2],1) for p in pts]
    x0,x1=int(max(min(px),0)),int(min(max(px),W)); y0,y1=int(max(min(py),0)),int(min(max(py),H))
    if x1<=x0 or y1<=y0: return
    D=np.stack([dx[y0:y1,x0:x1],dy[y0:y1,x0:x1],np.ones((y1-y0,x1-x0),np.float32)],-1)
    tn=np.zeros(D.shape[:2],np.float32); tf=np.full(D.shape[:2],1e9,np.float32)
    idx=np.zeros(D.shape[:2],np.int8); second=np.zeros(D.shape[:2],np.float32)
    for i,(n,d) in enumerate(planes):
        den=D@n.astype(np.float32); den=np.where(np.abs(den)<1e-6,1e-6,den)
        t=d/den
        ent=den<0
        newer=ent&(t>tn)
        second=np.where(newer,tn,np.where(ent,np.maximum(second,t),second))
        idx=np.where(newer,i,idx); tn=np.where(newer,t,tn)
        tf=np.where(~ent,np.minimum(tf,t),tf)
    m=(tn<tf)&(tn>0)
    if not m.any(): return
    t=tn[m]; Dm=D[m]; P=Dm*t[:,None]
    N=np.stack([p[0] for p in planes]).astype(np.float32)[idx[m]]
    V=-Dm/np.linalg.norm(Dm,axis=1,keepdims=True)
    ndv=np.abs((N*V).sum(1))
    along=np.clip((P-base)@a/length,0,1)
    L=np.array([-0.45,0.7,-0.55],np.float32); L/=np.linalg.norm(L)
    dif=np.clip(N@L,0,1)
    R=2*(N@L)[:,None]*N-L; spec=np.clip((R*V).sum(1),0,1)**24
    chord=(tf[m]-t)/(rad*2)
    inner=fbm(P[:,0]*1.3/rad+P[:,2]*0.6/rad+seed,P[:,1]*0.5/rad,4)
    streak=noise((P@u.astype(np.float32))*5/rad+idx[m]*3,(P@a.astype(np.float32))*0.5/rad)
    C=col(color)
    body=C*(0.10+0.50*dif+0.55*glow*(1-along)**2.2+0.25*along**3)[:,None]
    body*=(0.55+0.55*inner+0.3*streak*chord.clip(0,1))[:,None]
    body+=C*((inner**4)*glow*0.9*chord.clip(0,1))[:,None]
    body+=mix(C,np.ones(3,np.float32),0.6)*(((1-ndv)**3)*0.55)[:,None]
    body+=spec[:,None]*0.8
    # bright facet edges
    edge=np.exp(-((tn[m]-second[m])*F/np.maximum(t,1)/(rad*0.045+0.008))**2)
    body+=mix(C,np.ones(3,np.float32),0.65)*(edge*(0.22+0.5*dif))[:,None]
    fog=np.clip(1-np.exp(-((P[:,2]-14)/55).clip(0)),0,0.9)[:,None]
    body=mix(body,col(0x2C2C86),fog)
    sub=img[y0:y1,x0:x1]
    soft=gaussian_filter(m.astype(np.float32),1.0)[...,None]
    full=sub.copy(); full[m]=body
    e=gaussian_filter(full,(0.6,0.6,0))
    img[y0:y1,x0:x1]=sub*(1-m[...,None])+np.where(m[...,None],e*0.35+full*0.65,0)
def at(sx,sy,z): return ((sx-W/2)/F*z,(CY-sy)/F*z,z)
VIOLET,AQUA,BLUE,PINK,MINT=0xA455F0,0x35D8E8,0x4A7BFF,0xE060C8,0x45E8B0
r3=np.random.default_rng(5)
def cluster(sx,sy,z,color,size,lean,n,seed):
    global img
    size=size*(1.3 if z<50 else 1.0)
    base=np.array(at(sx,sy,z))
    rr_=F*size*0.55/z
    img=img+(np.exp(-(((x-sx)/rr_)**2+((y-(sy-rr_*0.4*np.cos(lean)))/rr_)**2))*0.28)[...,None]*col(color)
    r4=np.random.default_rng(seed)
    items=[]
    for i in range(n):
        ang=lean+(r4.random()-0.5)*1.5*(i>0)
        ax=(np.sin(ang),np.cos(ang),(r4.random()-0.6)*0.6)
        ln=size*(1.0 if i==0 else 0.3+0.5*r4.random())
        off=np.array([(r4.random()-0.5)*size*0.35*(i>0),(r4.random()-0.5)*size*0.08,(r4.random()-0.5)*size*0.2-(0.05*size*i>0)])
        items.append((base+off,ax,ln*(0.11 if i==0 else 0.13),ln,color,1.0,seed*20+i))
    for it in sorted(items,key=lambda q:-q[0][2]): crystal(*it)
# far to near
cluster(440,1470,40,PINK,3.5,-0.1,6,31); cluster(690,1500,34,MINT,3.8,0.3,6,32)
cluster(330,1330,48,BLUE,7,0.25,6,1); cluster(760,1310,44,VIOLET,8,-0.3,6,2); cluster(560,1350,70,AQUA,6,0.05,5,3)
cluster(170,1420,30,VIOLET,6.5,0.45,7,4); cluster(930,1400,28,AQUA,6,-0.5,7,5)
cluster(330,60,24,BLUE,3.6,3.14+0.3,5,9); cluster(800,0,20,PINK,3.2,3.14-0.25,5,10); cluster(560,-40,34,AQUA,4.2,3.14,4,12)
cluster(-20,900,18,AQUA,3.6,1.15,5,13); cluster(1100,760,17,VIOLET,3.8,-1.05,5,14)
cluster(30,1760,13,AQUA,4.6,0.38,8,6); cluster(1060,1720,12,VIOLET,4.8,-0.36,8,7)
img+=(np.exp(-((y-1490)/90.0)**2)*smooth(0.35,0.75,fbm(x/220,y/50,5))*0.20)[...,None]*col(0x7090FF)
img=img.astype(np.float32)
img=lake(img,1520,0.72,0x04040F,1.1)
# light falling from the roof
beams=np.zeros((H,W),np.float32)
for cx,wd,sl,a in ((430,60,0.22,0.5),(560,28,0.16,0.35),(690,90,-0.12,0.35)):
    beams+=a*np.exp(-((x-cx-sl*y)/(wd+y*0.07))**2)*smooth(1600,300,y)*(0.6+0.8*fbm((x-sl*y)/40,y/600,3))
img+=beams[...,None]*col(0x7FA8FF)*0.22
cluster(60,2190,9,BLUE,2.4,0.55,5,21); cluster(1040,2200,9,PINK,2.3,-0.6,5,22)
finish(img.astype(np.float32),'crystal',centre=0.15,th=0.55,amt=0.7)
