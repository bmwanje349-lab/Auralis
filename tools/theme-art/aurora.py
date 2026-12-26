from lib import *
x,y=grid(); horizon=1420; line=1520
sky=ramp(y/horizon,[(0,0x02050F),(0.45,0x07142B),(0.8,0x0E3249),(1,0x1D5560)])
# stars
for n,s,b in ((5200,0.55,0.55),(700,0.9,0.85),(70,1.7,1.0)):
    layer=np.zeros((H,W),np.float32)
    sx=rng.integers(0,W,n); sy=(rng.random(n)**1.3*1250).astype(int)
    layer[sy,sx]=rng.random(n)*b
    layer=gaussian_filter(layer,s)*(2*np.pi*s*s)
    sky+=np.clip(layer,0,1)[...,None]*col(0xDCEBFF)
def curtain(base,amp,freq,tall,colors,gain,seed):
    warp=(fbm(x/W*2.2+seed,y/H*0.6+seed,4)-0.5)*260
    xx=x+warp
    b=base+amp*np.sin(xx/W*freq+seed)+ (fbm(xx/W*3.1+seed,x*0+seed,4)-0.5)*amp*2.4
    d=b-y
    up=np.exp(-np.clip(d,0,None)/tall)*smooth(-24,18,d)
    rays=0.35+1.0*fbm(xx/22+seed*3,y/700,3)**2.2+0.9*smooth(0.55,0.85,noise(xx/9,y/900+seed))*0.5
    patch=smooth(0.28,0.72,fbm(xx/W*3.4+seed*5,x*0,3))
    I=up*rays*(0.25+patch)*gain
    c=ramp(np.clip(d/(tall*2.2),0,1),colors)
    return I[...,None]*c
sky+=curtain(690,120,5.2,250,[(0,0x3CFFB0),(0.25,0x1FD9A8),(0.6,0x2A78C8),(1,0x7A3FD0)],0.95,1.3)
sky+=curtain(420,90,7.0,190,[(0,0x58F0D0),(0.35,0x3D8FE0),(1,0xA040C8)],0.55,4.1)
sky+=curtain(940,90,4.0,200,[(0,0x7CFFC8),(0.5,0x1FA890),(1,0x174A78)],0.45,8.6)
img=sky.copy()
def mountains(cx_scale,camh,f,znear,zfar,hfun,fogc,fog_d,snow_h,light):
    global img
    m,X,Z=terrain(hfun,camh,horizon,f,znear,zfar)
    xs=X[m]; zs=Z[m]; hh=hfun(xs,zs)
    n=normals(hfun,xs,zs)
    L=np.array(light,np.float32); L/=np.linalg.norm(L)
    dif=np.clip(n@L,0,1)
    detail=fbm(xs*0.09,zs*0.09,5)
    snow=smooth(snow_h*0.55,snow_h,hh+(detail-0.5)*60)*smooth(0.35,0.75,n[:,1]+(fbm(xs*0.3,zs*0.3,3)-0.5)*0.5)
    rock=mix(col(0x0A1424),col(0x1E2D45),detail[:,None])
    base=mix(rock,col(0xB9D6EA),snow[:,None])
    amb=col(0x1B4A5C)*(0.55+0.45*n[:,1:2])
    c=base*(amb*1.35+col(0xBFF4EA)*dif[:,None]*1.35)
    c+=col(0x35C79A)*(np.clip(n[:,0],0,1)*snow*0.10)[:,None]
    fog=1-np.exp(-(zs/fog_d)**1.6)
    low=np.exp(-np.clip(hh,0,None)/28)
    fog=np.clip(fog+low*smooth(zfar*0.08,zfar*0.6,zs)*0.55,0,1)
    c=mix(c,col(fogc),fog[:,None])
    img[m]=c
def h_main(px,pz):
    r=ridged(px/420+3.1,pz/420+1.7,6)
    big=fbm(px/700+9,pz/700+2,3)
    valley=0.28+0.72*smooth(20,520,np.abs(px+(pz-600)*0.05))
    far=smooth(350,900,pz)
    return (r**1.5)*(520+420*big)*valley*(0.12+0.88*far)-8
mountains(1,26,1350,150,2600,h_main,0x1A4655,2500,150,(-0.8,0.42,-0.25))
# drifting mist
mist=fbm(x/260,y/55,5)
img=mix(img,col(0x2F7C80),np.clip(np.exp(-((y-1440)/55.0)**2)*smooth(0.35,0.75,mist)*0.75,0,1))
img=lake(img,line,0.82,0x020A14,0.8)
# forested shores
S=2
from PIL import ImageDraw
tm=Image.new('L',(W*S,H*S),0); d=ImageDraw.Draw(tm)
def pine(px,base,tall):
    px*=S; base*=S; tall*=S
    d.line([(px,base),(px,base-tall)],fill=255,width=max(2,int(tall*0.02)))
    n=int(16+tall/S/14)
    for k in range(n):
        t=k/n; yy=base-tall*(0.1+0.9*t); half=tall*0.17*(1-t)**0.85+2
        j=lambda: rng.random()
        d.polygon([(px,yy-tall*0.07),(px+half*(0.7+0.6*j()),yy+tall*0.025*j()),(px+half*0.25,yy),(px,yy+tall*0.012),(px-half*0.25,yy),(px-half*(0.7+0.6*j()),yy+tall*0.025*j())],fill=255)
for side in (0,1):
    def shore(u): return 1690+ 300*(1-u)**2.2 if True else 0
    for i in range(130):
        u=rng.random()**1.1
        px=u*330 if side==0 else W-u*330
        base=1540+ (1-u)**1.6*430 + rng.random()*40
        tall=(60+260*(1-u)**1.5)*(0.6+0.7*rng.random())
        pine(px,base,tall)
    edge=[]
    for k in range(61):
        t=k/60; q=1555+(H-1555)*t**1.25
        p=max(0,355*(1-t)**1.7+55*(float(fbm(np.float32(t*9+side*5),np.float32(2.2),4))-0.5)*2)
        edge.append((p,q))
    d.polygon([((p if side==0 else W-p)*S,q*S) for p,q in [(0,1555)]+edge+[(0,H)]],fill=255)
    for k in range(2,60,1):
        p,q=edge[k]
        if p<4: continue
        for j in range(3):
            px=p-rng.random()*60; bb=q+rng.random()*40+8
            px=px if side==0 else W-px
            pine(px,bb,(38+150*(k/60)**0.7)*(0.55+0.9*rng.random()))
tree=np.array(tm.resize((W,H),Image.LANCZOS),np.float32)/255
img=mix(img,col(0x020A10),tree)
finish(img,'aurora',centre=0.1,th=0.55,amt=0.45)
