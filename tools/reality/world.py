"""Memory world: ground mosaic in world coordinates from the footage track, plus drone renders."""
import sys, time; sys.path.insert(0,'real')
import numpy as np
from PIL import Image, ImageDraw, ImageFont
import rig, drone
D=np.pi/180
tr=np.loadtxt('real/track.csv',delimiter=',',skiprows=1)
RES=0.05; X0,Y0,NX,NY=-14.0,-22.0,760,640    # world grid: x -14..24, y -22..10
MC=np.zeros((NY,NX,3)); MW=np.zeros((NY,NX))
def pose(i): r=tr[i]; return r[2],r[3],r[4]*D
def to_world(px,py,i):
    x,y,h=pose(i); c,s=np.cos(h),np.sin(h)
    return x+px*c+py*s, y-px*s+py*c
def to_car(wx,wy,i):
    x,y,h=pose(i); c,s=np.cos(h),np.sin(h); dx,dy=wx-x,wy-y
    return dx*c-dy*s, dx*s+dy*c
HALF=4.5; G=(np.arange(int(2*HALF/RES))+0.5)*RES-HALF
GX,GY=np.meshgrid(G,-G)
def remember(img,i):
    P=np.stack([GX,GY,np.zeros_like(GX)],-1)
    col,ws=drone.texture(img,P,np.ones(GX.shape,bool))
    r=np.hypot(GX,GY*0.7)
    w=np.where(ws>1e-6,np.clip(1-(r-1.2)/3.3,0,1)**2,0)
    under=(np.abs(GX)<0.9)&(np.abs(GY)<2.0); w[under]=0
    wx,wy=to_world(GX,GY,i)
    ix=((wx-X0)/RES).astype(int); iy=((Y0+NY*RES-wy)/RES).astype(int)  # row 0 = north
    ok=(w>0.02)&(ix>=0)&(ix<NX)&(iy>=0)&(iy<NY)
    ix,iy,w,col=ix[ok],iy[ok],w[ok],col[ok]
    # Newest view wins where it is good: exponential blend toward the new sample.
    a=np.clip(w*0.5,0,1)[:,None]
    MC[iy,ix]=np.where(MW[iy,ix,None]>0,MC[iy,ix]*(1-a)+col*a,col)
    MW[iy,ix]=np.maximum(MW[iy,ix],w)
def memory(P,i):
    """Memory colour for car-frame points P (ground)."""
    wx,wy=to_world(P[...,0],P[...,1],i)
    ix=((wx-X0)/RES).astype(int); iy=((Y0+NY*RES-wy)/RES).astype(int)
    ok=(ix>=0)&(ix<NX)&(iy>=0)&(iy<NY)
    ixc=np.clip(ix,0,NX-1); iyc=np.clip(iy,0,NY-1)
    return MC[iyc,ixc], np.where(ok,MW[iyc,ixc],0)
def blend_render(i,W=960,H=540):
    img=rig.load(i)
    eye=np.array((0,-7.5,5.2)); d=drone.cam_ray(W,H,eye,(0,2.5,0.6),68)
    P,kind=drone.hit(eye,d)
    col,ws=drone.texture(img,P,kind<2)
    mcol,mw=memory(P,i)
    rg=np.hypot(P[...,0],P[...,1]*0.6)
    a=np.where((kind==0)&(mw>0.05),np.clip((rg-2.2)/2.0,0,1),0)
    a=np.where((kind==0)&(mw>0.05)&(ws<1e-6),1,a)
    # The ground right under and beside the car only comes from memory (cameras can't see it).
    sky=np.array([168,186,204.])-np.clip(d[...,2:3],0,1)*60
    live=np.where((ws>1e-6)[...,None],col,sky)
    out=live*(1-a[...,None])+mcol*a[...,None]
    out=np.where(((kind==0)&(ws<1e-6)&(mw<=0.05))[...,None],np.array([60,60,62.]),out)
    tc,ax=drone.car_box(eye,d); tg=np.linalg.norm(P-eye,axis=-1)
    car=tc<tg; shade=np.choose(ax,[0.75,0.9,1.0])[...,None]
    out=np.where(car[...,None],np.array([38,52,86.])*shade+12,out)
    return np.clip(out,0,255).astype(np.uint8)
def map_view(i,size=540):
    im=np.where(MW[...,None]>0,MC,np.array([24,28,36.]))
    p=Image.fromarray(np.clip(im,0,255).astype(np.uint8))
    d=ImageDraw.Draw(p)
    # path so far
    pts=[((r[2]-X0)/RES,(Y0+NY*RES-r[3])/RES) for r in tr[:i+1:5]]
    if len(pts)>1: d.line(pts,fill=(80,170,255),width=3)
    x,y,h=pose(i)
    corners=[to_world(cx,cy,i) for cx,cy in [(-0.85,-1.9),(0.85,-1.9),(0.85,1.9),(-0.85,1.9)]]
    d.polygon([((a-X0)/RES,(Y0+NY*RES-b)/RES) for a,b in corners],fill=(40,60,110),outline=(255,255,255))
    return p.resize((int(NX*size/NY),size))
if __name__=='__main__':
    step=int(sys.argv[1]) if len(sys.argv)>1 else 2
    out=sys.argv[2] if len(sys.argv)>2 else 'real/vid'
    import os; os.makedirs(out,exist_ok=True)
    try: font=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf',22); small=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf',17)
    except Exception: font=small=None
    t0=time.time(); n=0
    for i in range(0,len(tr)):
        img=rig.load(i) if i%step==0 or True else None
        remember(img,i)
        if i%step: continue
        a=Image.fromarray(blend_render(i)); m=map_view(i)
        quad=Image.fromarray(img.astype(np.uint8)).resize((480,270))
        frame=Image.new('RGB',(960+m.width+20,540+60),(14,18,26))
        frame.paste(a,(0,60)); frame.paste(m,(980,60)); frame.paste(quad,(980+m.width-480-0,60+540-270)) if False else None
        dd=ImageDraw.Draw(frame)
        dd.text((14,16),"Kite reality view · drone camera · real camera pixels",font=font,fill=(235,240,250))
        dd.text((994,20),"Memory world (ground seen so far)",font=small,fill=(200,210,230))
        dd.text((14,570),"%.1f s   %s"%(i/25,""),font=small,fill=(255,220,120))
        frame.save(f'{out}/v{n:04d}.jpg',quality=90); n+=1
        if n==1: print('first frame', round(time.time()-t0,1),'s',flush=True)
    print('frames',n,'time',round(time.time()-t0))
