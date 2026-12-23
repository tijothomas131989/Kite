"""Refine the rig (pitch, roll, yaw, height per camera) so overlapping cameras agree on the ground."""
import sys, json, time; sys.path.insert(0,'real')
import numpy as np
from PIL import Image, ImageFilter
from scipy.optimize import minimize
import rig, drone
D=np.pi/180
FR=[40,90,130,180,240,280,320,360,400,440,470]
G=[]
for i in FR:
    im=Image.open('real/frames/f%04d.jpg'%(i+1)).convert('L').filter(ImageFilter.BoxBlur(1))
    G.append(np.asarray(im,dtype=np.float32))
MASK=drone.CARMASK
def grid(x0,x1,y0,y1,st=0.06):
    xs=np.arange(x0,x1,st); ys=np.arange(y0,y1,st); X,Y=np.meshgrid(xs,ys)
    return np.stack([X.ravel(),Y.ravel(),np.zeros(X.size)],-1)
REG={('front','left'):grid(-4.0,-0.9,1.6,4.6),('front','right'):grid(0.9,4.0,1.6,4.6),
     ('rear','left'):grid(-4.0,-0.9,-4.6,-1.6),('rear','right'):grid(0.9,4.0,-4.6,-1.6),
     # each side camera with itself is not useful; front/rear vs sides only
}
NAMES=['front','rear','left','right']
BASE={n:dict(rig.CAMS[n]) for n in NAMES}
def cams(p):
    out={}
    for k,n in enumerate(NAMES):
        c=dict(BASE[n]); dp,dr,dy,dz=p[4*k:4*k+4]
        c['pitch']=BASE[n]['pitch']+dp; c['roll']=BASE[n]['roll']+dr
        c['yaw']=BASE[n]['yaw']+(0 if n=='front' else dy)
        pos=list(BASE[n]['pos']); pos[2]=BASE[n]['pos'][2]+(0 if n=='front' else dz); c['pos']=tuple(pos)
        out[n]=c
    return out
def samp(g,x,y):
    x=np.clip(x,0,1278.999); y=np.clip(y,0,718.999); x0=x.astype(int); y0=y.astype(int); fx=x-x0; fy=y-y0
    return (g[y0,x0]*(1-fx)+g[y0,x0+1]*fx)*(1-fy)+(g[y0+1,x0]*(1-fx)+g[y0+1,x0+1]*fx)*fy
def cost(p, verbose=False):
    C=cams(p); tot=0; n=0
    for (a,b),P in REG.items():
        xa,ya,_,oka=rig.project(C[a],P); xb,yb,_,okb=rig.project(C[b],P)
        ok=oka&okb&~rig.blocked(C[a]['pos'],P)&~rig.blocked(C[b]['pos'],P)
        ok&=~MASK[np.clip(ya.astype(int),0,719),np.clip(xa.astype(int),0,1279)]
        ok&=~MASK[np.clip(yb.astype(int),0,719),np.clip(xb.astype(int),0,1279)]
        if ok.sum()<200: tot+=1.0; n+=1; continue
        for g in G:
            va=samp(g,xa[ok],ya[ok]); vb=samp(g,xb[ok],yb[ok])
            va=(va-va.mean())/(va.std()+1e-3); vb=(vb-vb.mean())/(vb.std()+1e-3)
            tot+=1-np.mean(va*vb); n+=1
    # Gentle pull to the start so nothing runs away.
    reg=0.0005*np.sum(np.array(p)**2)
    return tot/n+reg
p0=np.zeros(16)
t=time.time(); c0=cost(p0); print('start cost',round(c0,4),'eval',round(time.time()-t,2),'s',flush=True)
best=p0; bc=c0
B=[]
for n in NAMES:
    B+=[(-12,12),(-6,6),(-8,8),(-0.35,0.35)]
for step in [3.0,1.5,0.7]:
    r=minimize(cost,best,method='Powell',bounds=B,options=dict(maxiter=4,xtol=0.05,ftol=1e-4,direc=np.eye(16)*step))
    best,bc=r.x,r.fun; print('step',step,'cost',round(bc,4),flush=True)
C=cams(best)
res={n:dict(pitch=round(C[n]['pitch'],2),roll=round(C[n]['roll'],2),yaw=round(C[n]['yaw'],2),z=round(C[n]['pos'][2],3)) for n in NAMES}
print(json.dumps(res)); json.dump(res,open('real/calib.json','w'))
