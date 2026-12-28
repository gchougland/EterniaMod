# Draws the example world map (made up land in the colours of the game map). Usage: python map.py <seed>
import sys,os
from PIL import Image
import numpy as np
O=os.path.join(os.path.dirname(os.path.abspath(__file__)),'art')
W,H=2592,1480; rng=np.random.default_rng(int(sys.argv[1]) if len(sys.argv)>1 else 11)
def noise(cell):
    gw,gh=W//cell+4,H//cell+4
    g=rng.random((gh,gw)).astype('float32')
    return np.asarray(Image.fromarray(g).resize((gw*cell,gh*cell),Image.BICUBIC))[cell:cell+H,cell:cell+W]
def fbm(c,n=5):
    s=0;t=0
    for i in range(n): a=.5**i; s=s+a*noise(max(2,c>>i)); t+=a
    s=s/t; return (s-s.mean())/s.std()
h=fbm(420,8); heat=fbm(620,6); wet=fbm(380,6); riv=np.abs(fbm(520,6)); wood=fbm(130,5)
def c(x): return np.array([int(x[i:i+2],16) for i in(1,3,5)],dtype='float32')
img=np.zeros((H,W,3),'float32'); img[:]=c('#6d9a45')
def put(m,x): img[m]=c(x)
put(wet>.5,'#5b8b41'); put(wet<-1.1,'#86a84f')
hot=heat>1.0; cold=heat<-1.15; fall=(heat>.35)&(heat<.75)&(wet<.1)
put(fall,'#a9853c'); put(hot,'#d3b277'); put(hot&(wet>.6),'#b3a254'); put(cold,'#dbe5ea'); put(cold&(wet>.4),'#a9c0b8')
rock=h>1.25; put(rock,'#8b8b86'); put(h>1.85,'#e6ecee')
sea=-.95; water=(h<sea)|((riv<.035)&(h<1.0)); beach=(h<sea+.09)&~water; put(beach,'#e0cf98')
# trees: small soft clumps, thick in the woods
t=noise(9)+.35*rng.random((H,W)); dens=np.clip(.09+.24*(wood>.35)+.14*(wood>.9),0,1)
tree=(t<np.quantile(t[::7,::7],.04)+dens*.62)&~water&~beach&~rock&(h<1.85)
tree&=~hot|(t<np.quantile(t[::7,::7],.05))
img[tree]*=np.where(cold,.84,.80)[tree][...,None]
put(water,'#4a90b8'); put(h<sea-.3,'#3a79a4'); put(h<sea-.8,'#2f6690')
q=np.floor(h*16)/16; gy,gx=np.gradient(q); sh=np.clip(1+(gx+gy)*2.2,.74,1.2); sh[water]=1; img*=sh[...,None]
img*=(.95+.1*rng.random((H//2,W//2)).repeat(2,0).repeat(2,1))[...,None]
Image.fromarray(np.clip(img,0,255).astype('uint8')).save(O+'/map.png')
