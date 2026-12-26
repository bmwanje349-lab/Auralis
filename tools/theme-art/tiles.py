import numpy as np
from PIL import Image
from scipy.ndimage import gaussian_filter
from lib import fbm,ridged,noise,col,mix,smooth
S=2; TW,TH,PAD=240*S,372*S,48*S; W,H=TW+PAD*2,TH+PAD*2
y,x=np.mgrid[0:H,0:W].astype(np.float32); x=x-W/2; y=y-H/2
u=x/(TW/2); v=y/(TH/2)
def sdf_round(r):
    qx=np.abs(x)-(TW/2-r); qy=np.abs(y)-(TH/2-r)
    return np.hypot(np.maximum(qx,0),np.maximum(qy,0))+np.minimum(np.maximum(qx,qy),0)-r
def sdf_cut(c):  # octagon (step-cut jewel)
    d=np.maximum(np.abs(x)-TW/2,np.abs(y)-TH/2)
    return np.maximum(d,(np.abs(x)+np.abs(y)-(TW/2+TH/2-c))*0.7071)
def normal(d,bev):
    z=np.sin(np.clip(-d/bev,0,1)*np.pi/2)*bev*0.55
    z=gaussian_filter(z,2.0*S)
    gy,gx=np.gradient(z); n=np.stack([-gx,-gy,np.ones_like(z)*0.9],-1)
    return n/np.linalg.norm(n,axis=-1,keepdims=True)
L=np.array([-0.45,-0.65,0.6],np.float32); L/=np.linalg.norm(L)
HV=L+np.array([0,0,1]); HV/=np.linalg.norm(HV)
def shade(n,albedo,spec=0.9,gloss=60,amb=0.55):
    dif=np.clip(n@L,0,1); s=np.clip(n@HV,0,1)**gloss
    return albedo*(amb+0.75*dif)[...,None]+s[...,None]*spec
def line(dist,w): return np.clip(1-(np.abs(dist)-w*S)/(1.2*S),0,1)
def cover(d): return np.clip(0.5-d/1.2,0,1)
def save(name,body,a,halo,hstr=0.55):
    g=gaussian_filter(a,16*S)*hstr
    ga=np.clip(g*(1-a),0,1)
    A=a+ga
    rgb=(np.clip(body,0,1)*a[...,None]+halo*ga[...,None])/np.maximum(A,1e-5)[...,None]
    out=np.dstack([np.clip(rgb,0,1),np.clip(A,0,1)])
    Image.fromarray((out*255+0.5).astype(np.uint8),'RGBA').resize((W//S,H//S),Image.LANCZOS).save(name+'.webp',quality=90,method=6,alpha_quality=92)
white=np.ones(3,np.float32)

def aurora(c):
    d=sdf_round(40*S); n=normal(d,34*S); C=col(c)
    frost=fbm(x/(38*S),y/(38*S),5)
    base=mix(mix(C,white,0.70),C*0.55,smooth(-1.0,0.9,v+(frost-0.5)*0.22))
    base=mix(base,white,smooth(0.62,0.85,ridged(x/(70*S),y/(90*S),4))*0.14)
    body=shade(n,base,0.8,80,0.62)
    body+=C*(np.exp(-((u/0.7)**2+((v-0.55)/0.45)**2))*0.55)[...,None]
    body=mix(body,white,line(d+2*S,1.3)*0.9); body=mix(body,white,line(d+20*S,0.7)*0.45)
    # a single aurora wave inlaid in silver
    for k,a_ in ((0,0.95),(1,0.6),(2,0.35)):
        wv=y-(np.sin(x/(TW*0.19))*16*S+(k-1)*24*S)
        body=mix(body,white,line(wv,2.2-k*0.5)*a_*smooth(0.62,0.4,np.abs(u)))
    return body,cover(d),C
def neon(c):
    d=sdf_round(34*S); n=normal(d,22*S); C=col(c)
    base=mix(col(0x1C1030),col(0x07040F),smooth(-1,1,v))
    body=shade(n,base,0.55,90,0.8)
    body+=C*(np.exp(-np.clip(-d,0,None)/(34*S))*0.42)[...,None]
    body+=(smooth(0.0,0.05,-(v+u*0.55+0.35))*smooth(-22*S,-26*S,d)*0.07)[...,None]
    tube=line(d+13*S,4.2); body=mix(body,C,tube); body=mix(body,mix(C,white,0.85),line(d+13*S,1.4))
    body+=C*(gaussian_filter(tube,9*S)*0.8)[...,None]
    for k in (-1,1):
        ch=y-(k*30*S-np.abs(x)*0.42+22*S)
        s_=line(ch,4.0)*smooth(0.42,0.38,np.abs(u))
        body=mix(body,mix(C,white,0.35 if k<0 else 0.0),s_); body+=C*(gaussian_filter(s_,7*S)*0.6)[...,None]
    return body,cover(d),C
def lava(c):
    # black glass with heat rising from below and one molten fissure
    from PIL import ImageDraw
    d=sdf_round(30*S); n=normal(d,30*S); C=col(c)
    body=shade(n,col(0x180C0E)*np.ones((H,W,3),np.float32),0.8,70,0.85)
    rise=smooth(-0.35,1.05,v+(fbm(x/(70*S),y/(90*S),4)-0.5)*0.55)
    body=mix(body,C*0.95,(rise**1.6*cover(d+12*S))[...,None])
    body=mix(body,col(0xFFF0B0),(smooth(0.72,1.1,v)*cover(d+12*S)*0.75)[...,None])
    crack=Image.new('L',(W,H),0); g=ImageDraw.Draw(crack)
    P=lambda a,b:(W/2+a*TW/2,H/2+b*TH/2)
    for pts,wd in (([(0.12,-1),(-0.14,-0.68),(0.10,-0.40),(-0.20,-0.08),(0.06,0.16),(-0.10,0.46),(0.14,0.70),(0.0,1)],7),
                   ([(0.10,-0.40),(0.44,-0.50),(0.66,-0.34),(1,-0.42)],3),([(-0.20,-0.08),(-0.56,0.04),(-0.70,0.22),(-1,0.18)],3),([(0.06,0.16),(0.40,0.22),(0.60,0.40)],2)):
        g.line([P(*p) for p in pts],fill=255,width=wd*S,joint='curve')
    k=gaussian_filter(np.array(crack,np.float32)/255,0.8*S)*cover(d+3*S)
    body+=C*(np.clip(gaussian_filter(k,9*S)*3.2,0,1)*0.85)[...,None]
    body=mix(body,mix(C,col(0xFFF3C0),0.55),np.clip(k*1.2,0,1)[...,None])
    body=mix(body,col(0xFFFBE0),smooth(0.75,1.0,k)[...,None])
    body+=(smooth(0.0,0.05,-(v+u*0.55+0.38))*cover(d+12*S)*0.09)[...,None]
    body=mix(body,mix(C,white,0.3),line(d+2*S,1.6))
    return body,cover(d),C
def crystal(c):
    C=col(c); d=sdf_cut(78*S)
    body=np.zeros((H,W,3),np.float32)
    ang=np.arctan2(y/TH,x/TW)
    k=((ang+np.pi+np.pi/8)/(np.pi/4)).astype(int)%8
    # left, up-left, top, up-right, right, down-right, bottom, down-left
    lit=np.array([0.20,0.62,0.45,0.08,-0.30,-0.55,-0.35,-0.10],np.float32)
    def shade_f(t): t=t[...,None]; return np.where(t>0,C+(white-C)*t,C*(1+t))
    body=shade_f(lit[k])
    mid=sdf_cut(78*S)+34*S
    body=np.where((mid<0)[...,None],shade_f(-lit[k]*0.55+0.05),body)
    table=mid+40*S
    face=mix(C*0.42,mix(C,white,0.55),smooth(-0.55,0.7,-(u*0.6+v))[...,None])
    face+=(fbm(x/(55*S),y/(80*S),4)-0.5)[...,None]*0.22
    face=mix(face,white,(smooth(0.0,0.04,-(v+u*0.8+0.12))*smooth(0.0,0.04,(v+u*0.8+0.34))*0.35)[...,None])
    body=np.where((table<0)[...,None],face,body)
    for e,a_ in ((d+2*S,0.9),(mid,0.55),(table,0.7)): body=mix(body,white,line(e,0.8)*a_)
    spoke=np.abs(((ang+np.pi+np.pi/8)%(np.pi/4)))
    spoke=np.minimum(spoke,np.pi/4-spoke)*np.hypot(x,y)
    body=mix(body,white,line(spoke,0.5)*(table>0)*0.4)
    for sx,sy,r_ in ((-0.34,-0.42,26),(0.28,0.30,14)):
        px=x-sx*TW/2; py=y-sy*TH/2
        star=np.exp(-np.abs(px)/(r_*S)-np.abs(py)/(1.6*S))+np.exp(-np.abs(py)/(r_*S)-np.abs(px)/(1.6*S))+np.exp(-(px*px+py*py)/(6*S)**2)
        body=body+np.clip(star,0,1)[...,None]
    return body,cover(d),C
PAL={'aurora':[0x3DFFB0,0x41D9FF,0x8E7CFF,0xFF6FD8],'neon':[0xFF2E97,0x00F0FF,0xFFD23F,0x9D4DFF],
     'lava':[0xFF4A1C,0xFFB020,0xFF7A18,0xFF2D55],'crystal':[0x2FC8E8,0xB455F0,0x2FD89A,0xF0508C]}
for name,f in (('aurora',aurora),('neon',neon),('lava',lava),('crystal',crystal)):
    for i,c in enumerate(PAL[name]):
        body,a,C=f(c)
        save(f'tile_{name}_{i}',body,a.astype(np.float32),C,0.7 if name=='neon' else 0.5)
