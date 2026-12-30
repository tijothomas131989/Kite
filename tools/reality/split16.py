import numpy as np, sys
from PIL import Image, ImageDraw
D=np.pi/180
LENS={'front':((0,0),335.8,155.9,197.),'rear':((640,0),322.0,174.3,200.),
      'left':((0,360),310.4,179.2,198.),'right':((640,360),323.0,175.3,198.)}
def sample(img,x,y):
    H,W=img.shape[:2]; x=np.clip(x,0,W-1.001); y=np.clip(y,0,H-1.001)
    x0=x.astype(int); y0=y.astype(int); fx=(x-x0)[...,None]; fy=(y-y0)[...,None]
    return (img[y0,x0]*(1-fx)+img[y0,x0+1]*fx)*(1-fy)+(img[y0+1,x0]*(1-fx)+img[y0+1,x0+1]*fx)*fy
def view(img,cam,yaw,pitch,hfov=75,w=320,h=240):
    (ox,oy),cx,cy,f=LENS[cam]
    fp=(w/2)/np.tan(hfov/2*D)
    u,v=np.meshgrid(np.arange(w)-w/2+0.5, np.arange(h)-h/2+0.5)
    d=np.stack([u/fp, -v/fp, np.ones_like(u)],-1)   # x right, y up, z forward (camera)
    cy_,sy=np.cos(yaw*D),np.sin(yaw*D); cp,sp=np.cos(pitch*D),np.sin(pitch*D)
    # pitch about x then yaw about y
    y1=d[...,1]*cp+d[...,2]*sp; z1=-d[...,1]*sp+d[...,2]*cp; x1=d[...,0]
    x2=x1*cy_+z1*sy; z2=-x1*sy+z1*cy_
    n=np.sqrt(x2**2+y1**2+z2**2)
    th=np.arccos(np.clip(z2/n,-1,1)); ph=np.arctan2(y1,x2)
    r=f*th; X=cx+r*np.cos(ph); Y=cy-r*np.sin(ph)
    ok=(X>=0)&(X<639)&(Y>=0)&(Y<359)
    out=sample(img,X+ox,Y+oy); out[~ok]=0
    return np.clip(out,0,255).astype(np.uint8)
i=int(sys.argv[1]) if len(sys.argv)>1 else 400
img=np.asarray(Image.open('real/frames/f%04d.jpg'%(i+1)).convert('RGB'),dtype=np.float32)
YAWS=[-66,-22,22,66]
sheet=Image.new('RGB',(4*320+30,4*240+70),(20,24,34)); d=ImageDraw.Draw(sheet)
for r,cam in enumerate(['front','rear','left','right']):
    for c,yw in enumerate(YAWS):
        v=view(img,cam,yw,0)
        sheet.paste(Image.fromarray(v),(10+c*320,40+r*(240+5)))
        d.text((14+c*320,44+r*245),f"{cam} {yw:+d}",fill=(255,220,0))
d.text((10,10),f"16 flat views from one quad frame ({i/25:.1f} s)",fill=(255,255,255))
sheet.save(f'real/split16_{i}.jpg',quality=88)
