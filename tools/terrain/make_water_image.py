# Procedural top-down open-water image (no imagery source): layered noise, wind streaks and a few whitecaps.
import numpy as np, sys
from PIL import Image, ImageFilter
rng=np.random.default_rng(int(sys.argv[2]) if len(sys.argv)>2 else 3)
W,H=1920,1080
def noise(scale):
    h,w=max(2,H//scale),max(2,W//scale)
    a=rng.random((h,w)).astype(np.float32)
    return np.asarray(Image.fromarray((a*255).astype(np.uint8)).resize((W,H),Image.BICUBIC),dtype=np.float32)/255
n=0.5*noise(240)+0.3*noise(90)+0.15*noise(30)+0.05*noise(8)
# wind streaks: stretched noise
s=rng.random((H//6,W//60)).astype(np.float32)
s=np.asarray(Image.fromarray((s*255).astype(np.uint8)).resize((W,H),Image.BICUBIC),dtype=np.float32)/255
ripple=np.sin(np.linspace(0,1,H)[:,None]*np.pi*140 + n*9 + np.linspace(0,1,W)[None,:]*7)*0.5+0.5
deep=np.array([23,62,78],np.float32); shallow=np.array([52,105,112],np.float32)
k=np.clip(0.35*n+0.25*s+0.12*ripple,0,1)[...,None]
img=deep*(1-k)+shallow*k
caps=(noise(4)>0.975)&(s>0.55)
img[caps]=img[caps]*0.4+np.array([200,215,215])*0.6
im=Image.fromarray(np.clip(img,0,255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(1.2))
im.save(sys.argv[1]+'High.png'); im.resize((384,216),Image.LANCZOS).save(sys.argv[1]+'Low.png')
