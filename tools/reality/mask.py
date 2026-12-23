import numpy as np, glob
from PIL import Image
fs=sorted(glob.glob('real/frames/*.jpg'))[260:480:3]
st=[np.asarray(Image.open(f).convert('L').resize((640,360)),dtype=np.float32) for f in fs]
s=np.stack(st).std(axis=0)
Image.fromarray(np.clip(s*4,0,255).astype(np.uint8)).save('real/std.png')
np.save('real/std.npy',s)
