from lib import *
x,y=grid(); horizon=1400
sky=ramp(y/horizon,[(0,0x0B0610),(0.35,0x241026),(0.62,0x5A1A22),(0.82,0xB2401C),(0.95,0xF08A30),(1,0xFFB95A)])
# high streaked cloud lit from below
cl=smooth(0.45,0.8,fbm(x/420,y/70,6))
sky=mix(sky,col(0x8A2E28),cl*smooth(150,800,y)*0.45)
CX,CZ=0.0,900.0; PEAK=330.0
def h_v(px,pz):
    dx=px-CX; dz=pz-CZ; r=np.sqrt(dx*dx+dz*dz)+1e-3; a=np.arctan2(dz,dx)
    cone=PEAK*np.exp(-(r/310.0)**1.15)*1.25
    cone=np.where(cone>PEAK*0.86,PEAK*0.86-(cone-PEAK*0.86)*0.9,cone)
    gully=ridged(a*7+fbm(px/90,pz/90,3)*3,r/260,5)
    ground=ridged(px/190+4,pz/190+8,6)*55*smooth(160,520,r)
    return cone+(gully-0.5)*46*smooth(30,140,r)+ground+(fbm(px/28,pz/28,4)-0.5)*9-12
# eruption glow and ash column (behind the cone)
cx,cy=540,1075
def radial(px,py,rx,ry): return np.exp(-(((x-px)/rx)**2+((y-py)/ry)**2))
sky+=radial(cx,cy,330,260)[...,None]*col(0xFF7A20)*0.75
dy=np.clip(cy-y,0,None)
drift=(dy/900.0)**1.5*330
wx=(fbm(x/120,y/120,5)-0.5)*230; wy=(fbm(x/120+9,y/120+5,5)-0.5)*230
width=85+dy*0.36
def dens(ox,oy):
    d=1-np.abs(x+wx-cx-drift-ox)/width
    puff=fbm((x+wx-ox)/105,(y+wy-oy)/105,6,0.58)
    return np.clip((d*0.9+(puff-0.55)*2.4)*2.2,0,1)*smooth(-10,60,cy-y)
D=dens(0,0); D2=dens(0,42)
lit=np.clip(D-D2*0.75,0,1)
under=np.exp(-dy/330.0)
ash=mix(col(0x140A10),col(0x3A2228),fbm((x+wx)/60,(y+wy)/60,4))
ash=ash+col(0xFF6A1E)*(under*(0.22+1.25*lit))[...,None]+col(0x7A3040)*(lit*0.35*(1-under))[...,None]
sky=mix(sky,ash,D*0.96)
img=sky.copy()
m,X,Z=terrain(h_v,95,horizon,1500,110,2600,1000)
xs=X[m]; zs=Z[m]; hh=h_v(xs,zs); n=normals(h_v,xs,zs)
det=fbm(xs*0.12,zs*0.12,5)
base=mix(col(0x0C0608),col(0x2A1618),det[:,None])
r=np.hypot(xs-CX,zs-CZ); a=np.arctan2(zs-CZ,xs-CX)
L=np.array([0.0,0.5,1.0],np.float32); L/=np.linalg.norm(L)
rim=np.clip(n[:,0]*np.tanh((CX-xs)/120)*0.6+n[:,1]*0.25,0,1)
c=base*1.2+col(0x8A2A20)*(rim*0.28)[:,None]+col(0x3A1830)*(n[:,1]*0.10)[:,None]
crater=np.exp(-((r-0)/230.0)**2)
c+=col(0xFF4A10)*(crater*np.clip(hh/PEAK-0.45,0,1)*0.55)[:,None]
# lava streams: meanders in polar space
glow=np.zeros_like(r); core=np.zeros_like(r)
for k,(ang,wid,reach) in enumerate(((-1.57,7.5,720),(-2.05,4.5,620),(-1.12,5.5,560),(-2.6,4.0,430),(-0.55,3.5,500),(-1.8,2.8,330))):
    wob=(fbm(r/75+k*9,r*0+k,4)-0.5)*0.9+(noise(r/23+k,r*0+3.3)-0.5)*0.14
    d=np.angle(np.exp(1j*(a-ang-wob*smooth(20,220,r))))*r
    w=wid*(0.55+1.3*smooth(120,500,r))*(0.6+0.8*noise(r/40+k*4,r*0+1.7))
    fade=1-smooth(reach*0.65,reach,r)
    core+=np.exp(-(d/w)**2)*fade; glow+=np.exp(-(d/(w*5))**2)*fade
# pooled lava on the plain
pool=ridged(xs/120+2,zs/120+6,4)
crack=smooth(0.80,0.93,pool)*smooth(420,620,r)*smooth(30,-4,hh)
core=np.clip(core+crack*0.8,0,1.2)
crust=0.55+0.9*fbm(xs*0.35,zs*0.35,4)
heat=np.clip(core*crust,0,1)
lava=ramp(heat,[(0,0x3A0400),(0.3,0xB81800),(0.6,0xFF5A00),(0.82,0xFFA21A),(1,0xFFE9A0)])
c=mix(c,lava,smooth(0.08,0.4,core)[:,None])
c+=col(0xFF3A08)*(np.clip(glow,0,1)*0.30)[:,None]
c+=col(0xFF9A30)*(smooth(PEAK*0.8,PEAK*0.86,hh)*np.exp(-(r/90)**2))[:,None]
fog=(1-np.exp(-(zs/2600.0)**2))[:,None]
c=mix(c,col(0x8A2C1C),fog)
img[m]=c
img+=radial(cx,1045,95,30)[...,None]*col(0xFFC060)*0.55
smoke=fbm(x/300,y/90,5)
img=mix(img,col(0x58201A),np.clip(np.exp(-((y-1400)/110.0)**2)*smooth(0.4,0.75,smoke)*0.6,0,1))
# foreground basalt with glowing seams
edge=1900+ (fbm(x/230,x*0+4,5)-0.5)*300-150*((x/W-0.5)*2)**2
fg=smooth(-2,2,y-edge)
persp=1/(0.1+np.clip(y-edge,0,None)/400)
rock=mix(col(0x060304),col(0x1C0E0E),fbm(x/38,y/22,5))
seam=smooth(0.80,0.97,ridged(x/190+fbm(x/80,y/80,3),y/90,4))*smooth(10,90,y-edge)
rock=rock+col(0xFF5008)*seam[...,None]*0.9
rock+=col(0xFF6A20)*(np.exp(-np.clip(y-edge,0,None)/14)*0.30)[...,None]
img=mix(img,rock,fg)
finish(img,'volcano',centre=0.14,th=0.62,amt=0.5)
