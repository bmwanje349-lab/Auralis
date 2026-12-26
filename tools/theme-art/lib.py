import numpy as np
from scipy.ndimage import gaussian_filter, map_coordinates
from PIL import Image
W,H=1080,2160
rng=np.random.default_rng(7)
_P=rng.random((512,512)).astype(np.float32)
def noise(x,y):
    xi=np.floor(x).astype(np.int64); yi=np.floor(y).astype(np.int64)
    xf=(x-xi).astype(np.float32); yf=(y-yi).astype(np.float32)
    u=xf*xf*(3-2*xf); v=yf*yf*(3-2*yf)
    a=_P[yi&511,xi&511]; b=_P[yi&511,(xi+1)&511]; c=_P[(yi+1)&511,xi&511]; d=_P[(yi+1)&511,(xi+1)&511]
    return a+(b-a)*u+(c-a)*v+(a-b-c+d)*u*v
def fbm(x,y,o=5,g=0.5):
    s=0; a=1; t=0
    for i in range(o):
        s=s+a*noise(x+i*17.3,y+i*31.7); t+=a; a*=g
        x,y=1.62*x+1.18*y,-1.18*x+1.62*y
    return s/t
def ridged(x,y,o=6):
    s=0; a=1; t=0; w=1
    for i in range(o):
        n=1-np.abs(noise(x+i*11.1,y+i*5.7)*2-1); n=n*n*w
        w=np.clip(n*1.6,0,1); s=s+a*n; t+=a; a*=0.52
        x,y=1.6*x+1.2*y,-1.2*x+1.6*y
    return s/t
def col(h): return np.array([(h>>16)&255,(h>>8)&255,h&255],np.float32)/255
def mix(a,b,t):
    t=np.asarray(t,np.float32)
    if t.ndim==2 and t.shape[1]!=1: t=t[...,None]
    return a+(b-a)*t
def smooth(a,b,x):
    t=np.clip((x-a)/(b-a),0,1); return t*t*(3-2*t)
def ramp(t,stops):
    xs=[s[0] for s in stops]
    return np.stack([np.interp(t,xs,[col(s[1])[i] for s in stops]) for i in range(3)],-1).astype(np.float32)
def grid():
    y,x=np.mgrid[0:H,0:W].astype(np.float32); return x,y
def bloom(img,th=0.6,amt=0.7):
    b=np.clip(img-th,0,None)
    small=b[::4,::4]
    acc=0
    for s,w in ((2,.5),(8,.35),(24,.25)):
        acc=acc+w*gaussian_filter(small,(s,s,0))
    acc=np.asarray(acc,np.float32)
    up=np.stack([np.array(Image.fromarray(acc[...,i]).resize((W,H),Image.BILINEAR)) for i in range(3)],-1)
    return img+up*amt*2
def finish(img,name,centre=0.12,th=0.6,amt=0.6):
    img=bloom(img,th,amt)
    x,y=grid()
    # filmic shoulder, vignette, a calmer middle for the tiles, dither against banding
    img=np.where(img>0.8,0.8+0.2*np.tanh((img-0.8)/0.2),img)
    d=((x/W-0.5)**2*1.2+(y/H-0.5)**2*0.8)
    img=img*(1-0.55*smooth(0.12,0.55,d))[...,None]
    img=img*(1-centre*np.exp(-(((x/W-0.5)/0.4)**2+((y/H-0.66)/0.22)**2)))[...,None]
    img=img+(rng.random((H,W,1)).astype(np.float32)-0.5)*(1.6/255)
    im=Image.fromarray((np.clip(img,0,1)*255+0.5).astype(np.uint8))
    im.save(f'{name}.webp',quality=84,method=6); im.resize((540,1080),Image.LANCZOS).save(f'{name}.png')

def terrain(height,camh,horizon,f,znear,zfar,steps=900):
    """column marcher: returns mask, world x, world z for every pixel"""
    cols=np.arange(W,dtype=np.float32)
    tanx=(cols-W/2)/f
    ybuf=np.full(W,H,np.int32)
    Z=np.full((H,W),np.inf,np.float32); X=np.zeros((H,W),np.float32)
    rows=np.arange(H)[:,None]
    zs=znear*(zfar/znear)**(np.arange(steps)/(steps-1))
    for z in zs:
        x=tanx*z
        h=height(x,np.full(W,z,np.float32))
        sy=np.clip((horizon-(h-camh)/z*f),0,H).astype(np.int32)
        idx=np.nonzero(sy<ybuf)[0]
        if len(idx)==0: continue
        lo=sy[idx].min(); hi=ybuf[idx].max()
        r=rows[lo:hi]
        m=(r>=sy[idx])&(r<ybuf[idx])
        rr,cc=np.nonzero(m); c=idx[cc]; rr=rr+lo
        Z[rr,c]=z; X[rr,c]=x[c]
        ybuf[idx]=sy[idx]
    return np.isfinite(Z),X,Z
def normals(height,x,z):
    e=np.maximum(z*0.0015,0.02).astype(np.float32)
    dx=(height(x+e,z)-height(x-e,z))/(2*e); dz=(height(x,z+e)-height(x,z-e))/(2*e)
    n=np.stack([-dx,np.ones_like(dx),-dz],-1); return n/np.linalg.norm(n,axis=-1,keepdims=True)
def lake(img,line,dark,tintc,amp=1.0):
    n=H-line
    y=np.arange(n,dtype=np.float32)[:,None]+np.zeros((n,W),np.float32)
    x=np.arange(W,dtype=np.float32)[None,:]+np.zeros((n,W),np.float32)
    persp=1/(0.02+y/n)
    off=(noise(x*0.006*1,persp*14)-0.5)*(6+y*0.12)*amp+(noise(x*0.03,persp*40)-0.5)*5*amp
    sy=np.clip(line-1-y*1.0+(noise(x*0.012,persp*22+9)-0.5)*(4+y*0.06)*amp,0,line-1)
    sx=np.clip(x+off,0,W-1)
    ref=np.stack([map_coordinates(img[...,i],[sy,sx],order=1) for i in range(3)],-1)
    ref=ref*dark+col(tintc)*(1-dark)
    glint=smooth(0.72,0.9,noise(x*0.012,persp*30))*0.05
    img[line:]=ref*(1-0.35*(y/n))[...,None]+glint[...,None]*ref
    img[line:line+3]*=1.35
    return img
