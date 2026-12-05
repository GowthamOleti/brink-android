import os
import sys
from PIL import Image, ImageDraw, ImageFilter
P='/Users/gowthamoleti/Documents/brink-android/docs/press/'
W,Hc=3840,2160
C=os.path.join(os.path.dirname(os.path.abspath(__file__)),'screens')+'/'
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
import numpy as np
W,Hc=3840,2160
C=os.path.join(os.path.dirname(os.path.abspath(__file__)),'screens')+'/'
def s(n,e=1.0): return (C+n+'.png',e)

def shadowed(layer):
    """Two soft shadows from the phones' own alpha: a tight contact shadow and a wide ambient one."""
    a=layer.getchannel('A'); w,h=a.size
    def one(dy,blur,alpha):
        l=Image.new('L',(w,h),0); l.paste(a,(0,dy)); l=l.filter(ImageFilter.GaussianBlur(blur))
        return np.array(l,dtype=np.float32)*alpha/255
    sh=np.maximum(one(14,18,34),one(72,90,44)).clip(0,255).astype(np.uint8)
    ink=Image.new('RGBA',(w,h),(20,18,40,255)); ink.putalpha(Image.fromarray(sh))
    out=Image.new('RGBA',(w,h),(0,0,0,0)); out.alpha_composite(ink); out.alpha_composite(layer); return out

def columns(cols,w,h,gap=GAP):
    layer=Image.new('RGBA',(w,h),(0,0,0,0)); n=len(cols)
    m=(w-n*PW-(n-1)*gap)//2; pitch=PH+gap
    for i,(off,names) in enumerate(cols):
        x=m+i*(PW+gap); y=off
        while y>0: y-=pitch
        for n_,e in names:
            if y<h and y+PH>0: layer.alpha_composite(phone(n_,e),(x,y))
            y+=pitch
    return layer

def render(cols,out,bg=(255,255,255),angle=0,pad=0):
    if angle:
        big=columns(cols,W+2*pad,Hc+2*pad)
        big=big.rotate(angle,resample=Image.BICUBIC)
        layer=big.crop((pad,pad,pad+W,pad+Hc))
    else: layer=columns(cols,W,Hc)
    canvas=Image.new('RGBA',(W,Hc),bg+(255,)); canvas.alpha_composite(shadowed(layer))
    canvas.convert('RGB').save(out); print(out)

MID=(2160-PH)//2
LAYOUTS={
 '1-overview':[(393,[s('library',.40),s('player_lk'),s('show_songexploder')]),
               (1145,[s('player_astrum'),s('folders_new')]),
               (MID,[s('liked2',.36),s('show_scamtown'),s('liked')]),
               (-300,[s('inbox_list'),s('ep_seinfeld')]),
               (700,[s('show_displaced',.55),s('ep_viscera'),s('show_astrum')])],
 '2-players':[(393,[s('show_lenny',.40),s('player_lk'),s('player_viscera')]),
              (1145,[s('player_seinfeld'),s('player_needledrop')]),
              (MID,[s('show_endless',.36),s('player_astrum'),s('show_tth')]),
              (-300,[s('player_waitwait'),s('player_cs')]),
              (700,[s('show_radiolab',.55),s('player_buildmode'),s('show_invisibilia')])],
 '3-show-pages':[(393,[s('show_atp',.40),s('show_hardfork'),s('show_lifekit')]),
                 (1145,[s('show_endless'),s('show_lenny')]),
                 (MID,[s('show_productexp',.36),s('show_tth'),s('show_radiolab')]),
                 (-300,[s('show_codeswitch'),s('show_invisibilia')]),
                 (700,[s('show_20min',.55),s('show_displaced'),s('show_machinegods')])],
 '4-episode-pages':[(393,[s('show_astrum',.40),s('ep_buildmode'),s('ep_cs')]),
                    (1145,[s('ep_pm'),s('ep_lk')]),
                    (MID,[s('show_atp',.36),s('ep_viscera'),s('ep_astrum')]),
                    (-300,[s('ep_needledrop'),s('ep_seinfeld')]),
                    (700,[s('show_endless',.55),s('ep_displaced'),s('ep_waitwait')])],
 '5-library':[(393,[s('show_songexploder',.40),s('library_folders'),s('lk_list')]),
              (1145,[s('inbox_list'),s('folders_new')]),
              (MID,[s('liked2',.36),s('scam_list'),s('liked')]),
              (-300,[s('cs_list'),s('buildmode_list')]),
              (700,[s('displaced_list',.55),s('tth_list'),s('rl_list')])],
 '6-mosaic':[(200,[s('show_hardfork'),s('player_lk'),s('ep_pm'),s('show_lenny')]),
             (900,[s('ep_seinfeld'),s('folders_new'),s('player_needledrop'),s('show_atp')]),
             (450,[s('player_astrum'),s('show_endless'),s('ep_viscera'),s('show_20min')]),
             (1200,[s('show_scamtown'),s('player_waitwait'),s('inbox_list'),s('show_codeswitch')]),
             (300,[s('ep_displaced'),s('show_tth'),s('player_buildmode'),s('liked')]),
             (1000,[s('show_invisibilia'),s('player_cs'),s('show_radiolab'),s('ep_buildmode')]),
             (600,[s('player_viscera'),s('show_machinegods'),s('ep_lk'),s('show_displaced')]),
             (1300,[s('show_productexp'),s('ep_astrum'),s('player_seinfeld'),s('show_lifekit')])],
}

def lineup(names,out,scale=1.0,gap=40,bg=(255,255,255)):
    """Phones standing side by side in one row, fully visible and centred."""
    n=len(names); w=n*PW+(n-1)*gap; row=Image.new('RGBA',(w,PH),(0,0,0,0))
    for i,(nm,e) in enumerate(names): row.alpha_composite(phone(nm,e),(i*(PW+gap),0))
    row=row.resize((round(w*scale),round(PH*scale)),Image.LANCZOS)
    layer=Image.new('RGBA',(W,Hc),(0,0,0,0)); layer.alpha_composite(row,((W-row.width)//2,(Hc-row.height)//2-20))
    canvas=Image.new('RGBA',(W,Hc),bg+(255,)); canvas.alpha_composite(shadowed(layer))
    canvas.convert('RGB').save(out); print(out)
LINEUPS={
 '7-lineup':([s('player_lk'),s('show_endless'),s('ep_viscera'),s('ep_seinfeld'),s('player_cs'),s('show_displaced')],0.84,50),
 '8-lineup-wide':([s('folders_new'),s('player_lk'),s('show_hardfork'),s('ep_viscera'),s('show_scamtown'),s('ep_seinfeld'),s('player_cs'),s('show_endless'),s('inbox_list')],0.62,40),
}

def stack(items,out,bg=(255,255,255)):
    """Phones placed by centre and scale; each drops its own shadow on whatever sits behind it.
    items: (screen, cx, cy, scale), drawn back to front by scale then distance from centre."""
    canvas=Image.new('RGBA',(W,Hc),bg+(255,))
    for nm,cx,cy,sc in sorted(items,key=lambda it:(it[3],-abs(it[1]-W/2))):
        ph=phone(*nm); ph=ph.resize((round(PW*sc),round(PH*sc)),Image.LANCZOS)
        layer=Image.new('RGBA',(W,Hc),(0,0,0,0)); layer.alpha_composite(ph,(round(cx-ph.width/2),round(cy-ph.height/2)))
        canvas.alpha_composite(shadowed(layer))
    canvas.convert('RGB').save(out); print(out)
def fan(names,base=1.0,step=0.1,dx=470):
    """Overlapping row: the middle phone is largest and in front, neighbours step back."""
    k=len(names)//2; out=[]
    for i,nm in enumerate(names):
        d=abs(i-k); x=sum(dx*(base-j*step) for j in range(1,d+1))  # spacing shrinks with the phones
        out.append((nm,W/2+(x if i>k else -x),Hc/2-10,base-d*step))
    return out
def vee(names,sc=0.8,dx=430,dy=150):
    """V-shaped row: the middle phone sits lowest and in front, the rest climb outwards and overlap."""
    k=len(names)//2; return [(nm,W/2+(i-k)*dx,Hc/2+230-abs(i-k)*dy,sc-abs(i-k)*0.0001) for i,nm in enumerate(names)]
STACKS={
 '9-overlap':lambda: fan([s('show_tth'),s('player_cs'),s('show_endless'),s('ep_seinfeld'),s('show_scamtown'),s('player_lk'),s('ep_viscera')],base=1.1,step=0.13,dx=600),
 '10-v-shape':lambda: vee([s('show_hardfork'),s('player_astrum'),s('show_endless'),s('player_lk'),s('show_scamtown'),s('ep_seinfeld'),s('player_cs'),s('show_displaced'),s('ep_viscera')],sc=0.78,dx=410,dy=135),
}
if __name__=='__main__':
    want=sys.argv[1:] or list(LAYOUTS)+list(LINEUPS)+list(STACKS)
    os.makedirs(os.path.join(os.path.dirname(os.path.abspath(__file__)),'set'),exist_ok=True)
    for k in want:
        o=os.path.join(os.path.dirname(os.path.abspath(__file__)),'set',f'brink-press-{k}.png')
        if k in STACKS: stack(STACKS[k](),o)
        elif k in LINEUPS: names,sc,g=LINEUPS[k]; lineup(names,o,sc,g)
        elif k=='6-mosaic': render(LAYOUTS[k],o,angle=-14,pad=1100)
        else: render(LAYOUTS[k],o)
