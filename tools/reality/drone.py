"""Drone view of the live 360 world (D87 prototype). Ray-cast per output pixel:
flat ground near the car, an elliptic wall further out, textured from the 4 fisheyes."""
import sys; sys.path.insert(0,'real')
import numpy as np
from PIL import Image, ImageDraw
import rig
D=np.pi/180
STD=np.load('real/std.npy')  # 360x640 motion variance on the half-size quad
# Own-car mask on the full frame: pixels that barely change while driving are the car body.
st=np.array(Image.fromarray(STD.astype(np.float32)).resize((1280,720),Image.BILINEAR))
from PIL import ImageFilter
m=Image.fromarray(((st<9)*255).astype(np.uint8)).filter(ImageFilter.MaxFilter(9)).filter(ImageFilter.MinFilter(5))
CARMASK=np.asarray(m)>0
# but keep the top half (sky, trees are also calm sometimes): car body is in the lower part of each view
yy=np.arange(720)%360
CARMASK&=(yy[:,None]>150)
A,B=5.5,11.0   # wall ellipse half axes (m): sides, front/back
def cam_ray(W,H,eye,target,fov):
    f=(W/2)/np.tan(fov/2*D)
    fw=np.array(target,float)-eye; fw/=np.linalg.norm(fw)
    rt=np.cross(fw,[0,0,1.]); rt/=np.linalg.norm(rt); up=np.cross(rt,fw)
    u,v=np.meshgrid(np.arange(W)-W/2+0.5,np.arange(H)-H/2+0.5)
    d=fw*f+u[...,None]*rt-v[...,None]*up
    return d/np.linalg.norm(d,axis=-1,keepdims=True)
def hit(eye,d):
    """Point on ground (inside the ellipse) or on the wall; kind 0 ground,1 wall,2 sky."""
    t=np.full(d.shape[:2],np.inf)
    with np.errstate(divide='ignore',invalid='ignore'):
        tg=-eye[2]/d[...,2]
    P=eye+tg[...,None]*d
    inside=((P[...,0]/A)**2+(P[...,1]/B)**2<=1)&(tg>0)
    # wall: (x/A)^2+(y/B)^2=1 -> quadratic in t
    a=(d[...,0]/A)**2+(d[...,1]/B)**2; b=2*(eye[0]*d[...,0]/A**2+eye[1]*d[...,1]/B**2); c=(eye[0]/A)**2+(eye[1]/B)**2-1
    disc=b*b-4*a*c
    sq=np.sqrt(np.maximum(disc,0))
    t1=(-b-sq)/(2*a); t2=(-b+sq)/(2*a)
    eye_in=c<0
    tw=np.where(eye_in,t2,np.where(t1>0,t1,t2))
    Pw=eye+tw[...,None]*d
    wall_ok=(disc>0)&(tw>0)&(Pw[...,2]>=0)&(Pw[...,2]<9)
    kind=np.where(inside,0,np.where(wall_ok,1,2))
    P=np.where(inside[...,None],P,Pw)
    return P,kind
def texture(img,P,valid):
    out=np.zeros(P.shape[:2]+(3,)); ws=np.zeros(P.shape[:2])
    for name,c in rig.CAMS.items():
        x,y,th,ok=rig.project(c,P)
        ok&=valid&~rig.blocked(c['pos'],P)
        xi=np.clip(x.astype(int),0,1279); yi=np.clip(y.astype(int),0,719)
        ok&=~CARMASK[yi,xi]
        # Prefer the camera that looks most straight at the point and is closest to it.
        dist=np.linalg.norm(P-np.array(c['pos']),axis=-1)
        w=np.where(ok,np.cos(np.minimum(th,89*D))**2/(0.5+dist)**2,0)
        out+=rig.sample(img,x,y)*w[...,None]; ws+=w
    return out/np.maximum(ws,1e-9)[...,None], ws
def car_box(eye,d):
    """Ray vs the car body box: distance and normal (for a plain shaded car)."""
    bx,by,bz0,bz1=0.86,1.95,0.18,1.5
    lo=np.array([-bx,-by,bz0]); hi=np.array([bx,by,bz1])
    with np.errstate(divide='ignore',invalid='ignore'):
        t1=(lo-eye)/d; t2=(hi-eye)/d
    tn=np.minimum(t1,t2).max(-1); tf=np.maximum(t1,t2).min(-1)
    hitm=(tn<tf)&(tn>0)
    ax=np.argmax(np.minimum(t1,t2),axis=-1)
    return np.where(hitm,tn,np.inf),ax
def render(i,W=960,H=540,eye=(0,-7.5,5.2),target=(0,2.5,0.6),fov=68,mem=None):
    img=rig.load(i); eye=np.array(eye,float)
    d=cam_ray(W,H,eye,target,fov)
    P,kind=hit(eye,d)
    col,ws=texture(img,P,kind<2)
    sky=np.array([150,170,190.])*(1-0.4*np.clip(d[...,2:3],0,1))
    out=np.where((ws>1e-6)[...,None],col,np.where((kind==0)[...,None],np.array([70,70,72.]),sky))
    if mem is not None:
        mcol,mw=mem(P)
        use=(kind==0)&(mw>0)
        out=np.where(use[...,None]&(ws[...,None]<1e-6),mcol,out)
    tc,ax=car_box(eye,d)
    tg=np.linalg.norm(P-eye,axis=-1)
    car=tc<tg
    shade=np.choose(ax,[0.75,0.9,1.0])[...,None]
    out=np.where(car[...,None],np.array([38,52,86.])*shade+12,out)
    return np.clip(out,0,255).astype(np.uint8)
if __name__=='__main__':
    fr=[int(x) for x in sys.argv[1].split(',')]
    ims=[Image.fromarray(render(i)) for i in fr]
    o=Image.new('RGB',(ims[0].width,ims[0].height*len(ims)))
    for k,im in enumerate(ims):
        ImageDraw.Draw(im).text((8,8),"%.1f s"%(fr[k]/25),fill=(255,255,0)); o.paste(im,(0,k*im.height))
    o.save('real/drone.jpg',quality=90)
