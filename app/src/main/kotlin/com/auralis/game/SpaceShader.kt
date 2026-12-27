package com.auralis

/** The picture of space, run once for every dot of it. See [SpaceRenderer]. */
internal const val SPACE_SHADER = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform vec2 uRes; uniform float uTime,uGone,uSpeed,uLift,uLand,uBeat,uThrust,uT1,uQ1,uT2,uQ2;
uniform sampler2D uTex;
const vec3 SUN=vec3(-0.62,0.48,-0.62);
float hash(vec3 p){p=fract(p*0.3183+0.1);p*=17.0;return fract(p.x*p.y*p.z*(p.x+p.y+p.z));}
float noise(vec3 x){vec3 i=floor(x),f=fract(x);f=f*f*(3.0-2.0*f);
 vec2 uv=(i.xy+vec2(37.0,17.0)*i.z)+f.xy;vec2 rg=texture2D(uTex,(uv+0.5)/256.0).yx;return mix(rg.x,rg.y,f.z);}
float fbm(vec3 p){return 0.55*noise(p)+0.3*noise(p*2.1)+0.15*noise(p*4.3);}
float sphere(vec3 ro,vec3 rd,vec3 c,float r){vec3 o=ro-c;float b=dot(o,rd),h=b*b-dot(o,o)+r*r;if(h<0.0)return -1.0;return -b-sqrt(h);}
vec3 sky(vec3 d){
 vec3 col=vec3(0.004,0.006,0.016);
 float band=exp(-pow(dot(d,normalize(vec3(0.5,0.8,-0.3)))*3.0,2.0));
 col+=band*fbm(d*7.0)*vec3(0.07,0.06,0.11);
 for(int k=0;k<2;k++){vec3 p=d*(k==0?90.0:180.0);vec3 i=floor(p);float h=hash(i);
  if(h>0.93){float s=smoothstep(0.45,0.0,length(fract(p)-0.5));col+=s*(h-0.93)*(k==0?14.0:8.0)*mix(vec3(0.7,0.8,1.0),vec3(1.0,0.85,0.65),hash(i+7.0));}}
 return col;}
vec3 depthStars(vec2 uv){
 vec3 col=vec3(0.0);float fast=max(uSpeed-1.0,0.0);
 for(int i=0;i<7;i++){float z=fract(float(i)/7.0-uGone*0.11);float depth=0.15+z*3.0;
  vec2 g=uv*depth*9.0+float(i)*13.7;vec2 id=floor(g);float h=hash(vec3(id,float(i)));
  if(h>0.82){vec2 o=fract(g)-0.5-(vec2(hash(vec3(id,1.0)),hash(vec3(id,2.0)))-0.5)*0.6;
   vec2 dir=normalize(uv+0.0001);float along=dot(o,dir),across=dot(o,vec2(-dir.y,dir.x));
   float d=length(vec2(along/(1.0+uSpeed*0.8+fast*3.0),across));
   float s=smoothstep(0.035+0.03*(1.0-z),0.0,d);
   col+=s*(1.0-z)*smoothstep(0.0,0.15,z)*1.6*vec3(0.8,0.88,1.0);}}
 return col;}
vec3 surface(float t,vec3 n){
 if(t<1.5){float c=fbm(n*5.0),k=noise(n*11.0);float cr=smoothstep(0.62,0.7,k)-smoothstep(0.7,0.8,k)*1.4;return vec3(0.42,0.41,0.4)*(0.45+c*0.9)+cr*0.18;}
 if(t<2.5){float c=fbm(n*3.5),d=fbm(n*9.0);vec3 col=mix(vec3(0.36,0.12,0.06),vec3(0.86,0.46,0.23),c)*(0.7+d*0.6);return mix(col,vec3(0.92),smoothstep(0.86,0.93,abs(n.y)+d*0.08));}
 if(t<4.5){float w=fbm(n*4.0+vec3(uTime*0.02,0.0,0.0));float b=noise(vec3(n.y*11.0+w*2.2,0.5,0.5));
  vec3 col=mix(vec3(0.55,0.36,0.22),vec3(0.93,0.85,0.7),b);col=mix(col,vec3(0.72,0.3,0.16),smoothstep(0.3,0.1,length((n-vec3(0.3,-0.35,-0.88))*vec3(1.0,2.0,1.0))));return col*(0.85+w*0.3);}
 if(t<5.5){float b=noise(vec3(n.y*17.0,2.5,1.5));return mix(vec3(0.66,0.53,0.33),vec3(0.95,0.87,0.66),b);}
 float l=fbm(n*3.0);vec3 col=mix(vec3(0.03,0.16,0.36),vec3(0.16,0.42,0.2),smoothstep(0.5,0.54,l));
 if(t>10.5)col=mix(vec3(0.1,0.3,0.36),vec3(0.45,0.22,0.5),smoothstep(0.48,0.56,l));
 return mix(col,vec3(0.95),smoothstep(0.5,0.75,fbm(n*6.0+vec3(uTime*0.01))));}
vec3 planet(vec3 col,vec3 ro,vec3 rd,vec3 c,float r,float t){
 vec3 air=t<1.5?vec3(0.0):t<2.5?vec3(0.9,0.45,0.3):t<5.5?vec3(0.85,0.7,0.5):vec3(0.3,0.6,1.0);
 vec3 o=c-ro;float along=max(dot(o,rd),0.0);float miss=length(o-rd*along);
 col+=air*exp(-max(miss-r,0.0)/(r*0.05))*0.45*step(r,miss)*step(0.01,along);
 float d=sphere(ro,rd,c,r);
 float ringT=1e5;vec4 ring=vec4(0.0);
 if(t>4.5&&t<5.5){vec3 n=normalize(vec3(0.18,0.95,-0.25));float den=dot(rd,n);float h=dot(o,n)/den;
  if(h>0.0){vec3 q=ro+rd*h-c;float a=length(q)/r;if(a>1.3&&a<2.4){float s=noise(vec3(a*38.0,0.5,0.5));
   float alpha=(0.35+0.65*s)*smoothstep(1.3,1.4,a)*smoothstep(2.4,2.25,a)*(1.0-0.9*smoothstep(0.04,0.0,abs(a-1.95)));
   float lit=sphere(c+q,SUN,c,r)>0.0?0.12:1.0;ringT=h;ring=vec4(vec3(0.86,0.76,0.58)*(0.5+0.6*s)*lit,alpha*0.92);}}}
 if(d>0.0){vec3 n=normalize(ro+rd*d-c);float a=uTime*0.025;vec3 m=vec3(cos(a)*n.x+sin(a)*n.z,n.y,cos(a)*n.z-sin(a)*n.x);
  float dif=smoothstep(-0.12,0.85,dot(n,SUN));float rim=pow(1.0-max(dot(n,-rd),0.0),3.0);
  col=surface(t,m)*(dif*1.25+0.025)+air*rim*(0.15+dif);
  if(ringT<d)col=mix(col,ring.rgb,ring.a);}
 else if(ringT<1e4)col=mix(col,ring.rgb,ring.a);
 return col;}
vec3 cloud(vec3 col,vec3 rd,float q,float kind){
 float here=smoothstep(0.0,0.25,q)*smoothstep(1.0,0.75,q);
 vec4 acc=vec4(0.0);float dist=mix(26.0,-5.0,q);
 float s=0.3+hash(vec3(gl_FragCoord.xy,1.0))*0.5;
 for(int i=0;i<30;i++){if(acc.a>0.95)break;
  vec3 p=rd*s;float den;vec3 c;
  if(kind<7.5){vec3 w=p*0.55+vec3(0.0,0.0,q*9.0);
   float n=fbm(w*1.3);float room=smoothstep(14.0,4.0,length(p-vec3(0.0,0.0,dist*0.6)));
   float lane=smoothstep(0.35,1.6,length(p.xy));
   den=max(n-0.5,0.0)*2.6*room*(0.25+0.75*lane);
   float m=noise(w*0.6+4.0);c=mix(vec3(0.05,0.55,0.62),vec3(0.85,0.18,0.5),smoothstep(0.35,0.65,m));
   c=mix(c,vec3(1.0,0.72,0.35),smoothstep(0.68,0.86,n));c*=0.6+1.6*smoothstep(0.75,0.5,n);
   if(n<0.56&&m>0.6)c*=0.35;}
  else{vec3 o=p-vec3(0.0,0.6,dist+3.0);float r=length(o);float grow=1.5+q*6.0;
   float n=fbm(o*(4.0/grow)+vec3(0.0,0.0,uTime*0.05));
   float shell=exp(-pow((r-grow*(0.75+n*0.5))/(grow*0.16),2.0));
   den=shell*smoothstep(0.42,0.75,n)*1.6;c=mix(vec3(1.0,0.45,0.15),vec3(0.35,0.5,1.0),smoothstep(0.6,1.25,r/grow))*1.5;}
  float a=clamp(den*0.3,0.0,1.0)*here;
  acc.rgb+=(1.0-acc.a)*a*c;acc.a+=(1.0-acc.a)*a;
  s+=0.28+s*0.035;}
 col=col*(1.0-acc.a)+acc.rgb;
 if(kind>7.5){vec3 cen=vec3(0.0,0.6,dist+3.0);float b=max(dot(cen,rd),0.0);float m=length(cen-rd*b);
  col+=vec3(0.85,0.92,1.0)*here*(0.05+uBeat*0.08)/(m*m*0.6+0.04)*step(0.1,b);}
 return col;}
vec3 hole(vec3 col,vec3 rd,float q){
 float here=smoothstep(0.0,0.12,q)*smoothstep(1.0,0.82,q);
 float far=mix(60.0,7.0,smoothstep(0.0,0.65,q));
 vec3 c=vec3(smoothstep(0.55,1.0,q)*14.0,1.0,far-smoothstep(0.7,1.0,q)*9.0);
 vec3 p=-c;float b=dot(p,rd);float h=b*b-dot(p,p)+196.0;if(h<0.0)return col;
 p+=rd*max(-b-sqrt(h),0.0);vec3 v=rd;vec3 L=cross(p,v);float h2=dot(L,L);
 vec3 glowc=vec3(0.0);float block=0.0;
 vec3 up=normalize(vec3(0.12,1.0,0.22));
 for(int i=0;i<90;i++){float r=length(p);if(r<1.0){block=1.0;break;}if(r>15.0&&dot(p,v)>0.0)break;
  float dt=clamp(r*0.12,0.06,1.6);
  v+=-1.5*h2*p/(r*r*r*r*r)*dt;vec3 np=p+v*dt;
  float a0=dot(p,up),a1=dot(np,up);
  if(a0*a1<0.0){vec3 x=mix(p,np,a0/(a0-a1));float rr=length(x);
   if(rr>2.2&&rr<8.0){float ang=atan(x.z,x.x)+uTime*1.6/sqrt(rr);
    float tex=fbm(vec3(rr*2.6,cos(ang)*3.0,sin(ang)*3.0));
    float heat=smoothstep(8.0,2.2,rr);float dop=1.0+0.55*cos(atan(x.z,x.x)+0.4);
    glowc+=mix(vec3(0.9,0.28,0.04),vec3(1.0,0.92,0.75),heat*heat)*(0.25+1.5*tex*tex)*(0.3+heat*1.3)*dop*smoothstep(2.2,2.7,rr)*smoothstep(8.0,6.0,rr);}}
  p=np;}
 vec3 back=block>0.5?vec3(0.0):sky(normalize(v));
 float near=smoothstep(14.0,8.0,sqrt(h2));
 return mix(col,mix(col,back,max(near,block))+glowc,here);}
vec3 wormhole(vec3 col,vec3 rd,float q){
 float open=smoothstep(0.0,0.4,q),here=smoothstep(0.0,0.1,q)*smoothstep(1.0,0.86,q);
 float radial=length(rd.xy)/max(rd.z,0.05);float mouth=mix(0.04,2.6,open*open);
 float inside=smoothstep(mouth,mouth*0.8,radial);
 float depth=1.4/max(radial,0.02);float ang=atan(rd.y,rd.x)+depth*0.22+uTime*0.35;
 float z=depth+uTime*7.0;
 float n=fbm(vec3(cos(ang)*4.0,sin(ang)*4.0,z*0.55));float m=fbm(vec3(cos(ang)*9.0,sin(ang)*9.0,z*0.2));
 vec3 wall=mix(vec3(0.02,0.04,0.2),vec3(0.2,0.55,1.0),smoothstep(0.4,0.75,n))+vec3(0.75,0.35,1.0)*pow(m,4.0)*2.2+vec3(1.0)*pow(max(n*m*1.9,0.0),6.0);
 wall+=vec3(0.85,0.95,1.0)*exp(-radial*7.0)*2.0;
 col=mix(col,wall,inside*here);
 col+=vec3(0.45,0.7,1.0)*exp(-abs(radial-mouth)/(0.02+mouth*0.06))*here*(1.0-smoothstep(0.5,0.8,q));
 return col;}
vec3 wonder(vec3 col,vec3 ro,vec3 rd,vec2 uv,float t,float q){
 if(t<0.5)return col;
 if(t>9.5&&t<10.5)return wormhole(col,rd,q);
 if(t>8.5&&t<9.5)return hole(col,rd,q);
 if(t>6.5&&t<8.5)return cloud(col,rd,q,t);
 float z=mix(75.0,-9.0,q);
 if(t<1.5)return planet(col,ro,rd,vec3(-6.5,-0.5,z),3.2,t);
 if(t<2.5)return planet(col,ro,rd,vec3(8.0,-1.5,z),4.2,t);
 if(t<3.5){for(int i=0;i<26;i++){float f=float(i);
   float x=(hash(vec3(f,1.0,3.0))-0.5)*22.0;float y=(hash(vec3(f,2.0,3.0))-0.5)*16.0;
   x+=x<0.0?-1.4:1.4;
   float rz=mix(45.0,-30.0,q)+hash(vec3(f,3.0,3.0))*36.0-12.0;float r=0.25+pow(hash(vec3(f,4.0,3.0)),3.0)*1.5;
   vec3 c=vec3(x,y,rz);if(rz<0.5)continue;float d=sphere(ro,rd,c,r*1.25);
   if(d>0.0){vec3 p=ro+rd*d;float bump=noise((p-c)*3.0/r+f);
    float e=sphere(ro,rd,c,r*(0.75+bump*0.5));
    if(e>0.0){p=ro+rd*e;vec3 n=normalize(p-c+(vec3(noise((p-c)*4.0/r),noise((p-c)*4.0/r+9.0),noise((p-c)*4.0/r+19.0))-0.5)*r*1.3);
     col=vec3(0.36,0.3,0.25)*(0.5+fbm((p-c)*5.0/r))*(max(dot(n,SUN),0.0)*1.4+0.05);}}}
  return col;}
 if(t<4.5)return planet(col,ro,rd,vec3(-13.0,1.0,z+6.0),8.0,t);
 if(t<5.5)return planet(col,ro,rd,vec3(11.0,0.0,z+8.0),5.0,t);
 vec3 head=vec3(mix(14.0,-10.0,q),mix(8.0,-3.0,q),mix(40.0,6.0,q));
 vec3 tail=head+normalize(vec3(0.75,0.45,0.5))*18.0;
 float best=1e3,at=0.0;for(int i=0;i<24;i++){float f=float(i)/23.0;vec3 p=mix(head,tail,f);float b=max(dot(p,rd),0.0);
  float m=length(p-rd*b)/(0.25+f*2.4);if(m<best){best=m;at=f;}}
 float fade=smoothstep(0.0,0.15,q)*smoothstep(1.0,0.85,q);
 col+=vec3(0.35,0.85,1.0)*exp(-best*best*1.6)*(1.0-at)*(0.55+0.9*noise(rd*60.0+uTime*3.0))*fade;
 float b=max(dot(head,rd),0.0);col+=vec3(0.85,1.0,0.95)*fade*0.09/(pow(length(head-rd*b),2.0)+0.08);
 return col;}
vec3 ground(vec3 col,vec3 rd,float alt,float home){
 float R=300.0;vec3 c=vec3(0.0,-R-alt,0.0);
 float air=exp(-alt/22.0);
 vec3 zen=home>0.5?vec3(0.08,0.24,0.6):vec3(0.1,0.06,0.3);vec3 hor=home>0.5?vec3(0.85,0.62,0.5):vec3(0.3,0.66,0.72);
 col=mix(col,mix(hor,zen,pow(clamp(rd.y,0.0,1.0),0.45)),air);
 float d=sphere(vec3(0.0),rd,c,R);
 float b=max(dot(c,rd),0.0);float miss=length(c-rd*b)-R;
 col+=vec3(0.25,0.55,1.0)*exp(-max(miss,0.0)/5.0)*(1.0-air)*0.8*step(0.0,dot(c,rd)+60.0);
 if(d>0.0){vec3 p=rd*d;vec3 n=normalize(p-c);
  vec3 far=surface(home>0.5?6.0:11.0,n.xzy*2.0+vec3(0.3,0.1,0.7));
  float g=fbm(vec3(p.xz*0.9,1.0)),g2=fbm(vec3(p.xz*0.08,3.0));
  vec3 near=(home>0.5?mix(vec3(0.1,0.12,0.08),vec3(0.3,0.26,0.17),g2):mix(vec3(0.1,0.07,0.18),vec3(0.3,0.2,0.4),g2))*(0.6+g*0.8);
  near=mix(near,vec3(0.32),step(length(p.xz-vec2(0.0,4.5)),2.2));
  vec3 land=mix(near,far,smoothstep(2.0,20.0,alt));
  land*=0.25+max(dot(n,normalize(vec3(-0.5,0.6,-0.3))),0.0);
  col=mix(land,hor,clamp(air*(1.0-exp(-d/90.0))+(1.0-air)*pow(1.0-max(dot(n,-rd),0.0),3.0)*0.8,0.0,1.0));}
 return col;}
float cone(vec3 p,float h,float r1,float r2){vec2 q=vec2(length(p.xz),p.y);float f=clamp(q.y/h,0.0,1.0);return max(q.x-mix(r1,r2,f),max(-q.y,q.y-h))*0.9;}
vec2 ship(vec3 p){
 float body=cone(p+vec3(0.0,0.7,0.0),1.35,0.28,0.28);
 float nose=cone(p-vec3(0.0,0.65,0.0),0.65,0.28,0.015);
 vec2 res=vec2(min(body,nose),p.y>0.98||abs(p.y-0.52)<0.05?2.0:1.0);
 float a=atan(p.z,p.x);float s=mod(a+0.5236,2.0944)-1.0472;float rr=length(p.xz);vec3 f=vec3(rr*cos(s),p.y,rr*sin(s));
 float fin=max(max(abs(f.z)-0.028,f.x-0.62+max(f.y+0.55,0.0)*0.55),max(-0.9-f.y,f.y+0.15+(f.x-0.28)*1.3));fin=max(fin,0.24-f.x)*0.8;
 if(fin<res.x)res=vec2(fin,2.0);
 float noz=cone(p+vec3(0.0,0.9,0.0),0.22,0.22,0.14);if(noz<res.x)res=vec2(noz,3.0);
 float win=length(p-vec3(0.0,0.28,-0.27))-0.09;if(win<res.x)res=vec2(win,4.0);
 return res;}
void main(){
 vec2 uv=vec2(gl_FragCoord.x-0.5*uRes.x,0.5*uRes.y-gl_FragCoord.y)/uRes.x;
 float flying=uLift*(1.0-uLand);
 vec2 sway=vec2(sin(uTime*0.37),sin(uTime*0.29+1.0))*0.035*flying;
 vec3 rd=normalize(vec3(uv+sway,1.05));
 float roll=sin(uTime*0.23)*0.05*flying;rd.xy=mat2(cos(roll),sin(roll),-sin(roll),cos(roll))*rd.xy;
 vec3 col;
 bool nearGround=uLift<0.999||uLand>0.001;
 col=sky(rd)+depthStars(uv)*flying;
 col=wonder(col,vec3(0.0),rd,uv,uT1,uQ1);
 col=wonder(col,vec3(0.0),rd,uv,uT2,uQ2);
 if(nearGround){
  float home=uLand>0.0?0.0:1.0;float k=home>0.5?uLift:1.0-uLand;
  float alt=0.9+k*k*k*130.0;
  float pitch=0.12+0.62*sin(clamp(k*1.6,0.0,1.0)*3.14159)-0.3*smoothstep(0.45,0.75,k)+0.95*smoothstep(0.82,1.0,k);
  vec3 g=vec3(rd.x,rd.y*cos(pitch)+rd.z*sin(pitch),rd.z*cos(pitch)-rd.y*sin(pitch));
  vec3 gcol=ground(col,g,alt,home);
  col=mix(gcol,col,smoothstep(0.93,1.0,k));}
 float tilt=1.2*smoothstep(0.15,0.85,flying);
 vec3 C=vec3(sin(uTime*0.7)*0.18*flying,mix(-0.95,-1.25,flying),4.3);
 if(uLift<1.0&&uLand<=0.0)C.y+=0.7*sin(uLift*3.14159);
 vec3 ay=vec3(0.0,cos(tilt),sin(tilt)),az=vec3(0.0,-sin(tilt),cos(tilt)),ax=vec3(1.0,0.0,0.0);
 vec3 sr=normalize(vec3(uv,1.05));
 vec3 lo=vec3(dot(-C,ax),dot(-C,ay),dot(-C,az));vec3 ld=vec3(dot(sr,ax),dot(sr,ay),dot(sr,az));
 float hit=1e3;
 float b=dot(C,sr);float bound=b*b-dot(C,C)+2.6;
 if(bound>0.0){float s=b-sqrt(bound);
  for(int i=0;i<48;i++){vec3 p=lo+ld*s;vec2 r=ship(p);
   if(r.x<0.004){vec2 e=vec2(0.004,0.0);vec3 n=normalize(vec3(ship(p+e.xyy).x-ship(p-e.xyy).x,ship(p+e.yxy).x-ship(p-e.yxy).x,ship(p+e.yyx).x-ship(p-e.yyx).x));
    vec3 wn=ax*n.x+ay*n.y+az*n.z;
    vec3 base=r.y<1.5?vec3(0.86,0.88,0.92):r.y<2.5?vec3(0.8,0.13,0.1):r.y<3.5?vec3(0.2,0.2,0.23):vec3(0.2,0.6,0.9);
    float dif=max(dot(wn,SUN),0.0);float spec=pow(max(dot(reflect(sr,wn),SUN),0.0),24.0);
    col=base*(0.16+dif*0.95+0.18*max(wn.y,0.0))+spec*0.6+vec3(0.3,0.45,0.8)*pow(1.0-max(dot(wn,-sr),0.0),3.0)*0.6;
    col+=vec3(1.0,0.45,0.15)*uThrust*smoothstep(-0.4,-0.95,p.y)*0.5;hit=s;break;}
   s+=r.x;if(s>b+1.7)break;}}
 if(uThrust>0.01){
  vec3 noz=C-ay*0.92;float len=(1.1+0.4*uBeat+0.15*sin(uTime*41.0))*uThrust;
  for(int i=0;i<16;i++){float f=float(i)/15.0;vec3 p=noz-ay*f*len;float t=dot(p,sr);if(t>hit)continue;
   float m=length(p-sr*t);float w=0.08+f*0.17;
   float flick=0.7+0.6*noise(vec3(p.xy*9.0,f*6.0-uTime*18.0));
   col+=mix(vec3(0.75,0.85,1.0),vec3(1.0,0.42,0.08),smoothstep(0.0,0.45,f))*exp(-m*m/(w*w))*(1.0-f)*0.27*flick*uThrust;}
  if(uLift<0.3&&uLand<=0.0){float smoke=smoothstep(-0.05,-0.55,uv.y)*fbm(vec3(uv.x*5.0,uv.y*7.0+uTime*1.2,uTime*0.4));
   col=mix(col,vec3(0.78,0.7,0.66),clamp((smoke-0.3)*2.2,0.0,1.0)*(1.0-uLift/0.3)*uThrust);}}
 col*=1.0-0.28*dot(uv*vec2(1.0,0.45),uv*vec2(1.0,0.45));
 col=col/(1.0+col*0.18)*1.08;
 gl_FragColor=vec4(col,1.0);}
"""
