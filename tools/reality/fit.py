import numpy as np
from PIL import Image
a=np.asarray(Image.open('real/max.png'),dtype=np.float32)
for name,(x0,y0) in {'front':(0,0),'rear':(640,0),'left':(0,360),'right':(640,360)}.items():
    q=a[y0:y0+360,x0:x0+640]
    pts=[]
    for y in range(0,360,6):
        row=q[y]; m=row>35
        # boundary: first index from each side where 5 consecutive bright
        def first(r):
            for i in range(len(r)-6):
                if r[i:i+6].all(): return i
            return None
        l=first(m); r=first(m[::-1])
        if l is not None and 2<l<300: pts.append((l,y))
        if r is not None and 2<r<300: pts.append((639-r,y))
    P=np.array(pts,float)
    # algebraic circle fit, then drop outliers and refit
    for it in range(3):
        A=np.c_[2*P[:,0],2*P[:,1],np.ones(len(P))]; b=(P**2).sum(1)
        cx,cy,c=np.linalg.lstsq(A,b,rcond=None)[0]; R=np.sqrt(c+cx*cx+cy*cy)
        res=np.abs(np.hypot(P[:,0]-cx,P[:,1]-cy)-R)
        P=P[res<max(3,np.percentile(res,80))]
    print(f"{name}: cx={cx:.1f} cy={cy:.1f} R={R:.1f} n={len(P)} f180={R/(np.pi/2):.1f} f190={R/(95*np.pi/180):.1f}")
