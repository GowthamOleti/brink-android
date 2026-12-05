import os
import sys
from PIL import Image, ImageDraw, ImageFilter
P='/Users/gowthamoleti/Documents/brink-android/docs/press/'
out=sys.argv[1]; bg=tuple(int(sys.argv[2][i:i+2],16) for i in (0,2,4))
W,Hc=3840,2160
SW=584; SH=round(SW*2400/1080); B=18; PW=SW+2*B; PH=SH+2*B; GAP=118

FONT='/Users/gowthamoleti/Documents/brink-android/android/app/src/main/res/font/google_sans_flex.ttf'
from PIL import ImageFont
import statistics
SBH=40; SBY=24; INSET=62
def statusbar(im):
    k=4; w=SW
    rows=[]
    for y in range(SBH):
        px=[im.getpixel((x,y)) for x in range(int(w*.32),int(w*.68),3)]
        rows.append(tuple(int(statistics.median([p[i] for p in px])) for i in range(3)))
    strip=Image.new('RGB',(w,SBH))
    for y,c in enumerate(rows): strip.paste(c,(0,y,w,y+1))
    r,g,b=rows[SBY]; lum=(0.299*r+0.587*g+0.114*b)/255
    ink=(255,255,255) if lum<0.6 else (28,27,31)
    big=strip.resize((w*k,SBH*k)).convert('RGBA'); d=ImageDraw.Draw(big)
    f=ImageFont.truetype(FONT,21*k)
    try: f.set_variation_by_axes([500 if a.get('name',b'')!=b'Width' else 100 for a in f.get_variation_axes()][:len(f.get_variation_axes())])
    except Exception: pass
    try:
        axes=f.get_variation_axes(); vals=[]
        for a in axes:
            n=a.get('name',b''); n=n.decode() if isinstance(n,bytes) else n
            vals.append(520 if n.lower().startswith('weight') else max(a['minimum'],min(a['maximum'],a['default'])))
        f.set_variation_by_axes(vals)
    except Exception: pass
    cy=SBY*k
    bb=d.textbbox((0,0),'9:30',font=f,anchor='lm')
    d.text((INSET*k,cy),'9:30',font=f,fill=ink,anchor='lm')
    # battery: horizontal pill (Android 16+), right aligned
    bw,bh=27*k,13*k; bx1=(w-INSET)*k; bx0=bx1-bw; by0=cy-bh//2
    d.rounded_rectangle((bx0,by0,bx1-3*k,by0+bh),radius=bh//2,fill=ink)
    d.rounded_rectangle((bx1-2*k,cy-3*k,bx1,cy+3*k),radius=1*k,fill=ink)
    # wifi: filled quarter-fan
    wx=bx0-9*k-12*k; wr=15*k
    d.pieslice((wx-wr,cy-wr+7*k,wx+wr,cy+wr+7*k),225,315,fill=ink)
    im.paste(big.resize((w,SBH),Image.LANCZOS).convert('RGB'),(0,0))
    return im
def load(name,end=1.0):
    if name=='episode':
        im=Image.open(P+'episode-page/episode-page-3840x2160.png').crop((2258,147,3097,2011))
    else: im=Image.open(name if name.startswith('/') else P+name)
    im=im.convert('RGB'); w,h=im.size; s=SW/w; im=im.resize((SW,round(h*s)),Image.LANCZOS)
    im=im.crop((0,0,SW,SH)) if im.size[1]>=SH else im.resize((SW,SH))
    im=statusbar(im)
    if end<1.0:
        b=round(end*SH); top=im.getpixel((SW//2,b-1)); c=Image.new('RGB',(SW,SH),top); c.paste(im.crop((0,0,SW,b)),(0,SH-b)); im=c
    return im
def phone(name,end=1.0):
    ss=2; ph=Image.new('RGBA',(PW*ss,PH*ss),(0,0,0,0)); d=ImageDraw.Draw(ph)
    d.rounded_rectangle((0,0,PW*ss-1,PH*ss-1),radius=96*ss,fill=(22,22,26,255))
    ph=ph.resize((PW,PH),Image.LANCZOS)
    scr=load(name,end).convert('RGBA'); m=Image.new('L',(SW*ss,SH*ss),0)
    ImageDraw.Draw(m).rounded_rectangle((0,0,SW*ss-1,SH*ss-1),radius=80*ss,fill=255)
    ph.paste(scr,(B,B),m.resize((SW,SH),Image.LANCZOS))
    return ph
S='pixel-10-pro/screens/'; G='glass-folders/'
C=os.path.join(os.path.dirname(os.path.abspath(__file__)),'screens')+'/'
cols=[ (393, [(C+'library.png',.40),C+'player_lk.png',C+'show_songexploder.png']),
       (1145,[C+'player_astrum.png',C+'folders_new.png']),
       ((2160-PH)//2, [(C+'liked2.png',.36),C+'show_scamtown.png',C+'liked.png']),
       (-300,[C+'inbox_list.png',C+'ep_seinfeld.png']),
       (700, [(C+'show_displaced.png',.55),C+'ep_viscera.png',C+'show_astrum.png'])]
canvas=Image.new('RGBA',(W,Hc),bg+(255,)); m=(W-5*PW-4*GAP)//2; pitch=PH+GAP
places=[]
for i,(off,names) in enumerate(cols):
    x=m+i*(PW+GAP); y=off
    while y>0: y-=pitch
    for n in names:
        n,e=(n if isinstance(n,tuple) else (n,1.0))
        places.append((phone(n,e),x,y)); y+=pitch
# Soft two-layer shadow (tight contact + wide ambient), drawn under every phone.
sh=Image.new('L',(W,Hc),0); sd=ImageDraw.Draw(sh)
def shadow(dy,blur,alpha,grow=0):
    l=Image.new('L',(W,Hc),0); d=ImageDraw.Draw(l)
    for _,x,y in places: d.rounded_rectangle((x-grow,y+dy-grow,x+PW+grow,y+PH+dy+grow),radius=96+grow,fill=alpha)
    return l.filter(ImageFilter.GaussianBlur(blur))
for l in (shadow(14,18,34),shadow(70,90,46,-20)):
    sh=Image.fromarray(__import__('numpy').maximum(__import__('numpy').array(sh),__import__('numpy').array(l)))
ink=Image.new('RGBA',(W,Hc),(20,18,40,255)); ink.putalpha(sh); canvas.alpha_composite(ink)
for p,x,y in places: canvas.alpha_composite(p,(x,y))
canvas.convert('RGB').save(out)
print(out, m, PH)
