from lib import *
x,y=grid()
F=900.0; CY=1240.0; EYE=3.2; WX=8.5
PAL=[0xFF2E97,0x22E6FF,0xFFC93C,0x9D5CFF,0x3CFFB0]
h1=lambda a,b,c=0:np.modf(np.abs(np.sin(a*127.1+b*311.7+c*74.7))*43758.5453)[0].astype(np.float32)
def scene(dx,dy):
    """colour seen along rays (dx,dy,1); returns rgb and distance"""
    sh=dx.shape
    c=ramp(np.clip(dy*0.8,0,1),[(0,0x5A2470),(0.25,0x2A1250),(0.6,0x100826),(1,0x04030C)])
    c+=col(0x301848)*(fbm(dx*3+5,dy*5,5)**2)[...,None]*0.8
    dist=np.full(sh,1e4,np.float32)
    # far towers closing the avenue
    for layer,(z,sc) in enumerate(((420,30),(260,18),(175,11))):
        px=dx*z; py=EYE+dy*z
        k=np.floor(px/sc); ht=22+h1(k,layer)**1.5*(130 if layer<2 else 85)
        if layer==2: ht=np.where(np.abs(px)<14,0,ht)
        m=(py<ht)&(np.abs(px-(k+0.5)*sc)<sc*0.44)
        fx=np.floor(px/1.7); fy=np.floor(py/2.6)
        lit=(h1(fx,fy,layer)>0.72)&(np.mod(px/1.7,1)<0.6)&(np.mod(py/2.6,1)<0.55)
        body=np.zeros(sh+(3,),np.float32)+col((0x2A1850,0x1C103C,0x120A2A)[layer])
        wc=ramp(h1(k,fx*0+layer,3),[(0,0x7FB8FF),(0.5,0xFFD9A0),(1,0xD080FF)])
        body+=wc*(lit*h1(fx,fy,9)*0.7)[...,None]
        trim=(py>ht-0.9)&(h1(k,5,layer)>0.5)
        body[trim]=col(PAL[layer])
        c[m]=body[m]; dist[m]=z
    # the two street walls
    for side in (-1,1):
        t=np.where(dx*side>1e-4,WX/np.maximum(dx*side,1e-4),1e9).astype(np.float32)
        py=EYE+dy*t; z=t
        k=np.floor(z/13.0); ht=13+h1(k,side)*34
        m=(py<ht)&(z<170)&(py>=-0.05)
        style=h1(k,side,2)
        base=ramp(style,[(0,0x171028),(0.5,0x201430),(1,0x0E1426)])
        u=np.mod(z,13.0)
        base*= (0.8+0.35*fbm(z*1.3,py*1.3,4))[...,None]
        fz=np.floor(z/2.1); fy=np.floor((py-4.6)/3.1)
        win=(np.mod(z/2.1,1)>0.18)&(np.mod(z/2.1,1)<0.82)&(np.mod((py-4.6)/3.1,1)>0.2)&(np.mod((py-4.6)/3.1,1)<0.72)&(py>4.6)&(py<ht-1.2)
        r=h1(fz,fy,side)
        warm=ramp(h1(fz,fy,4),[(0,0xFFB45A),(0.4,0xFFE3B0),(0.7,0x6FD8FF),(1,0xB878FF)])
        inner=(0.35+0.65*np.clip(np.mod((py-4.6)/3.1,1)*1.6-0.2,0,1))*(0.7+0.3*(np.mod(z/2.1,0.33)>0.04))
        lit=win&(r>0.64)
        base[win]=col(0x07060F)+col(0x2A1C48)*0.6
        base[lit]=(warm*(inner*(0.25+0.6*h1(fz,fy,8)))[...,None])[lit]
        ledge=(np.mod(py-4.6,3.1)<0.16)&(py>4.4)
        base[ledge]*=1.7
        pil=u<0.45; base[pil]*=0.45
        # shopfronts
        shop=(py<3.7)&(py>0.25)&(u>1.0)&(u<12.2)
        sc_=ramp(h1(k,side,7),[(0,0xFF5AA8),(0.35,0x58E8FF),(0.65,0xFFC070),(1,0xA878FF)])
        inside=(0.22+0.75*np.clip(py/3.7,0,1)**2)*(0.55+0.75*noise(z*2.2,py*0.9))
        mull=(np.mod(u,1.9)<0.09)|((py>2.65)&(py<2.75))
        base[shop]=(sc_*(inside*np.where(mull,0.12,0.62))[...,None])[shop]
        fascia=(py>3.9)&(py<4.35)&(u>0.8)&(u<12.4)
        base[fascia]=(sc_*1.1)[fascia]
        c[m]=base[m]; dist[m]=t[m]
    # blade signs hanging out over the pavement, facing the viewer
    signs=[]
    r2=np.random.default_rng(3)
    for i in range(34):
        side=-1 if i%2 else 1
        z=12+i*3.3+r2.random()*3
        wd=0.8+r2.random()*1.1; y0=4.6+r2.random()*8; tall=2.0+r2.random()*4.5
        signs.append((z,side,wd,y0,tall,PAL[int(r2.integers(0,5))],i))
    for z,side,wd,y0,tall,color,i in sorted(signs,reverse=True):
        px=dx*z; py=EYE+dy*z
        inx=(px*side<WX)&(px*side>WX-wd)
        ex=np.minimum(WX-px*side,px*side-(WX-wd)); ey=np.minimum(py-y0,y0+tall-py)
        d=np.minimum(ex,ey)
        m=inx&(d>0)&(dist>z-0.1)
        if not m.any(): continue
        cc=col(color)
        s=np.zeros(sh+(3,),np.float32)+cc*0.13
        tube=((d>0.09)&(d<0.19))
        s[tube]=cc*1.35+0.18
        # abstract glyph strokes, no lettering
        cell=0.78; gy=np.floor((py-y0-0.3)/cell); gx=(px*side-(WX-wd))/wd
        fy_=np.mod((py-y0-0.3)/cell,1)
        sx=np.floor(gx*4); sy_=np.floor(fy_*5)
        on=(h1(sx+gy*5+i*13,sy_,6)>0.5)&(gx>0.24)&(gx<0.76)&(fy_>0.15)&(fy_<0.85)&(d>0.25)&(py<y0+tall-0.3)
        s[on]=cc*0.9+0.35
        c[m]=s[m]; dist[m]=z
    haze=(1-np.exp(-dist/190.0))[...,None]
    haze=np.where(dist[...,None]>5e3,0,haze)
    c=mix(c,col(0x4A1E66),haze*0.85)
    return c.astype(np.float32),dist
dx=((x-W/2)/F).astype(np.float32); dy=((CY-y)/F).astype(np.float32)
img,dist=scene(dx,dy)
# wet road: mirror the rays, then smear the reflection downwards
ground=(y>CY+1)&((EYE/np.maximum(-dy,1e-4))<dist)
gz=np.where(ground,EYE/np.maximum(-dy,1e-4),0); gx=dx*gz
puddle=smooth(0.42,0.62,fbm(gx*0.22+3,gz*0.09,5))
bump=(noise(gx*5,gz*3)-0.5)*0.014*(1-puddle*0.8)
ref,_=scene(dx+bump*0.5,-dy+bump*1.6)
sharp=gaussian_filter(ref,(5,0.8,0)); soft=gaussian_filter(ref,(38,2.5,0))
r_=mix(soft*0.62,sharp*0.85,puddle[...,None])
road=col(0x0A0814)*(0.7+0.9*fbm(gx*3,gz*3,4))[...,None]+r_*(0.55+0.3*puddle)[...,None]
lane=(np.abs(gx)<0.09)&(np.mod(gz,7)<3.2)
road[lane]+=col(0x584868)*0.5
kerb=(np.abs(np.abs(gx)-6.0)<0.07)
road[kerb]=road[kerb]*0.4+col(0x8A60C0)*0.35
fog=(1-np.exp(-gz/160.0))[...,None]
road=mix(road,col(0x4A1E66),fog*0.8)
img=np.where(ground[...,None],road,img).astype(np.float32)
img+=col(0x7A2A8A)*(np.exp(-(((x-W/2)/260)**2+((y-CY+30)/110)**2))*0.45)[...,None]
# rain, two depths
from PIL import ImageDraw
rain=Image.new('L',(W,H),0); d=ImageDraw.Draw(rain)
for n,ln,a,wd in ((2600,28,60,1),(500,70,105,2),(70,150,75,3)):
    for _ in range(n):
        px=rng.random()*(W+200); py=rng.random()*H
        d.line([(px,py),(px-ln*0.13,py+ln)],fill=a,width=wd)
rn=gaussian_filter(np.array(rain,np.float32)/255,0.7)
img+=rn[...,None]*(col(0x9FC8FF)*0.35+img*0.9)*0.28
finish(img,'neon',centre=0.22,th=0.42,amt=0.95)
