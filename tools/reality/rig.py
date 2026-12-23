"""Kite 360 rig model (D87 prototype): four equidistant fisheyes in a 2x2 frame."""
import numpy as np
from PIL import Image
D=np.pi/180
# Tilts, turns, roll and heights fitted by calib.py (D89).
# name: quarter offset, centre in quarter, f, position (x right, y forward, z up, m), yaw (deg, 0=forward, +=right), pitch down (deg), roll
CAMS={
 'front':dict(off=(0,0),   c=(335.8,155.9), f=197., pos=( 0.00, 1.85,0.60), yaw=0,     pitch=1.1,  roll=0.4),
 'rear': dict(off=(640,0), c=(322.0,174.3), f=200., pos=( 0.00,-1.85,1.24), yaw=176.4, pitch=29.1, roll=1.7),
 'left': dict(off=(0,360), c=(310.4,179.2), f=198., pos=(-0.95, 0.85,1.20), yaw=-84.6, pitch=43.6, roll=1.7),
 'right':dict(off=(640,360),c=(323.0,175.3),f=198., pos=( 0.95, 0.85,1.32), yaw=86.2,  pitch=49.1, roll=3.9),
}
def basis(c):
    y=c['yaw']*D; p=c['pitch']*D; r=c['roll']*D
    d=np.array([np.sin(y)*np.cos(p), np.cos(y)*np.cos(p), -np.sin(p)])
    right=np.cross(d,[0,0,1.]); right/=np.linalg.norm(right)
    up=np.cross(right,d)
    # roll about d
    rr=right*np.cos(r)+up*np.sin(r); uu=up*np.cos(r)-right*np.sin(r)
    return d,rr,uu
def project(c, P):
    """World points P (...,3) in car frame -> pixel (u,v) in the full frame, theta (rad)."""
    d,r,u=basis(c)
    v=P-np.array(c['pos'])
    a=v@r; b=v@u; z=v@d
    th=np.arctan2(np.hypot(a,b), z)
    ph=np.arctan2(b,a)
    rad=c['f']*th
    x=c['c'][0]+rad*np.cos(ph); y=c['c'][1]-rad*np.sin(ph)
    ok=(th<92*D)&(x>=1)&(x<638)&(y>=1)&(y<358)&(np.hypot(x-c['c'][0],y-c['c'][1])<300)
    return x+c['off'][0], y+c['off'][1], th, ok
def sample(img, x, y):
    """Bilinear sample of img (H,W,3) at float coords."""
    H,W=img.shape[:2]
    x=np.clip(x,0,W-1.001); y=np.clip(y,0,H-1.001)
    x0=x.astype(int); y0=y.astype(int); fx=(x-x0)[...,None]; fy=(y-y0)[...,None]
    a=img[y0,x0]; b=img[y0,x0+1]; c=img[y0+1,x0]; d=img[y0+1,x0+1]
    return (a*(1-fx)+b*fx)*(1-fy)+(c*(1-fx)+d*fx)*fy
BODY=dict(x=0.82,y=1.83,z0=0.15,z1=1.55)
def blocked(cpos, P):
    """True where the segment camera->P passes through the car body box (slab test)."""
    o=np.array(cpos); dv=P-o
    tmin=np.zeros(P.shape[:-1]); tmax=np.ones(P.shape[:-1])
    for i,(lo,hi) in enumerate([(-BODY['x'],BODY['x']),(-BODY['y'],BODY['y']),(BODY['z0'],BODY['z1'])]):
        with np.errstate(divide='ignore',invalid='ignore'):
            t1=(lo-o[i])/dv[...,i]; t2=(hi-o[i])/dv[...,i]
        a=np.minimum(t1,t2); b=np.maximum(t1,t2)
        par=np.abs(dv[...,i])<1e-9
        inside=(o[i]>=lo)&(o[i]<=hi)
        a=np.where(par, np.where(inside,-np.inf,np.inf), a); b=np.where(par, np.where(inside,np.inf,-np.inf), b)
        tmin=np.maximum(tmin,a); tmax=np.minimum(tmax,b)
    return tmin<tmax-1e-6
def birdseye(img, half=8.0, res=0.04, z=0.0):
    """Ground (z) around the car, seen from straight above: (H,W,3) float and weight."""
    n=int(2*half/res)
    xs=(np.arange(n)+0.5)*res-half
    X,Y=np.meshgrid(xs, -xs)  # row 0 = ahead
    P=np.stack([X,Y,np.full_like(X,z)],-1)
    out=np.zeros((n,n,3)); wsum=np.zeros((n,n))
    for name,c in CAMS.items():
        x,y,th,ok=project(c,P)
        ok&=~blocked(c['pos'],P)
        w=np.where(ok, np.cos(th)**3, 0)
        # Distance falloff: far ground is smeared in a fisheye.
        dist=np.hypot(X-c['pos'][0], Y-c['pos'][1])
        w*=1/(1+(dist/3.0)**4)
        col=sample(img,x,y)
        out+=col*w[...,None]; wsum+=w
    under=(np.abs(X)<BODY['x'])&(np.abs(Y)<BODY['y'])
    wsum[under]=0
    return out/np.maximum(wsum,1e-9)[...,None], wsum
def load(i):
    return np.asarray(Image.open('real/frames/f%04d.jpg'%(i+1)).convert('RGB'),dtype=np.float32)
