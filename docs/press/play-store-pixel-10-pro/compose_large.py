"""Play Store large-screen screenshots and the feature graphic.
Run: python3 docs/press/play-store-pixel-10-pro/compose_large.py [set-or-name-substring]
Captures in screens-large/<set>/ are native Brink layouts from the emulator resized with `wm size`/`wm density`:
  tablet-7  1200x1920 @320 (600x960dp, portrait)   -> 1440x2560
  tablet-10 2560x1600 @320 (1280x800dp)            -> 2560x1440
  foldable  2208x1840 @420 (unfolded inner screen)  -> 2560x1440
  desktop   2560x1440 @240 (1707x960dp)            -> 2560x1440
All exports are 16:9 or 9:16 opaque RGB, inside every large-screen and Chromebook size limit.
Feature graphic: export/feature-graphic/Feature_Graphic_1024x500.png."""
import os, sys
from PIL import Image, ImageDraw, ImageFilter
from compose import font, line, phone, HERE

LARGE = os.path.join(HERE, 'screens-large')
COPY = [
    ('01_Inbox', 'Inbox', 'Your podcasts, all caught up.', 'New episodes land right in your Inbox.'),
    ('02_Up-Next', 'UpNext', 'Simple and neat.', 'Find the episodes you want to listen.'),
    ('03_Discover', 'Search', 'Discover.', 'See what people across the world are listening to.'),
    ('04_Show-page', 'show', 'Beautiful and dynamic.', 'Design that adapts to individual podcast.'),
    ('05_Player', 'player', 'A better way to listen.', 'Built and designed for power users.'),
    ('06_Library', 'Library', 'Your podcast library, your way.', 'Organise your shows into folders.'),
]
SETS = {  # name: (density, export folder, canvas)
    'tablet-7': (320, '7-inch-tablet_1440x2560', (1440, 2560)),
    'tablet-10': (320, '10-inch-tablet_2560x1440', (2560, 1440)),
    'foldable': (420, 'foldable_2560x1440', (2560, 1440)),
    'desktop': (240, 'desktop_2560x1440', (2560, 1440)),
}

def clean_status_bar(im, density):
    """The emulator's bar shows no-internet wifi and a 3G badge. Keep the clock, paint the right-hand
    icons out with the colour directly below the bar, column by column (handles gradients)."""
    w = im.size[0]; px = im.load()
    sb = round(38 * density / 160)
    for x in range(int(w * 0.72), w):
        c = px[x, sb + 2]
        for y in range(sb): px[x, y] = c
    return im

def rounded(size, r):
    m = Image.new('L', size, 0); ImageDraw.Draw(m).rounded_rectangle((0, 0, size[0] - 1, size[1] - 1), r, fill=255)
    return m

def device(scr, kind):
    """Generic slab device: aluminium rim, black bezel, rounded screen. Returns RGBA."""
    sw, sh = scr.size; short = min(sw, sh)
    bez = round(short * (0.035 if kind != 'foldable' else 0.028)); rim = max(4, round(short * 0.006))
    rs = round(short * 0.035)
    W, H = sw + 2 * (bez + rim), sh + 2 * (bez + rim)
    out = Image.new('RGBA', (W, H), (0, 0, 0, 0))
    out.paste(Image.new('RGBA', (W, H), (196, 198, 202, 255)), (0, 0), rounded((W, H), rs + bez + rim))
    inner = (W - 2 * rim, H - 2 * rim)
    out.paste(Image.new('RGBA', inner, (18, 18, 20, 255)), (rim, rim), rounded(inner, rs + bez))
    s = scr.convert('RGBA')
    if kind == 'foldable':  # faint crease down the hinge
        crease = Image.new('RGBA', (sw, sh), (0, 0, 0, 0)); cd = ImageDraw.Draw(crease)
        for i, a in enumerate((10, 18, 10)): cd.line((sw // 2 - 1 + i, 0, sw // 2 - 1 + i, sh), fill=(0, 0, 0, a))
        s.alpha_composite(crease)
    out.paste(s, (rim + bez, rim + bez), rounded((sw, sh), rs))
    d = ImageDraw.Draw(out); cr = max(5, bez // 6)
    if sh > sw: cx, cy = W // 2, rim + bez // 2
    else: cx, cy = W // 2, rim + bez // 2
    if kind != 'desktop': d.ellipse((cx - cr, cy - cr, cx + cr, cy + cr), fill=(40, 42, 48, 255))
    if kind == 'desktop':  # laptop base under the lid
        bw, bh = round(W * 1.12), round(H * 0.045)
        full = Image.new('RGBA', (bw, H + bh), (0, 0, 0, 0)); full.alpha_composite(out, ((bw - W) // 2, 0))
        fd = ImageDraw.Draw(full)
        fd.rounded_rectangle((0, H - 2, bw, H + bh), radius=bh // 2, fill=(206, 208, 212, 255))
        fd.rectangle((0, H - 2, bw, H + bh // 3), fill=(214, 216, 220, 255))
        nw = round(bw * 0.14); fd.rounded_rectangle(((bw - nw) // 2, H - 2, (bw + nw) // 2, H + bh // 3), radius=bh // 4, fill=(184, 186, 190, 255))
        out = full
    return out

def halo(canvas, box, alpha=10):
    W, H = canvas.size; h = Image.new('L', (W, H), 0)
    ImageDraw.Draw(h).ellipse(box, fill=alpha); h = h.filter(ImageFilter.GaussianBlur(70))
    canvas.paste(Image.new('RGBA', (W, H), (0, 0, 0, 255)), (0, 0), h)

def shadow(canvas, dev, pos, blur=40, alpha=60):
    a = dev.split()[3].point(lambda v: alpha if v else 0)
    sh = Image.new('RGBA', dev.size, (0, 0, 0, 0)); sh.putalpha(a)
    pad = blur * 3; big = Image.new('RGBA', (dev.size[0] + 2 * pad, dev.size[1] + 2 * pad), (0, 0, 0, 0))
    big.alpha_composite(sh, (pad, pad)); big = big.filter(ImageFilter.GaussianBlur(blur))
    canvas.alpha_composite(big, (pos[0] - pad, pos[1] - pad + blur // 2))

def render(set_name, name, src, head, sub):
    density, folder, (W, H) = SETS[set_name]
    scr = clean_status_bar(Image.open(os.path.join(LARGE, set_name, src + '.png')).convert('RGB'), density)
    canvas = Image.new('RGBA', (W, H), (255, 255, 255, 255)); d = ImageDraw.Draw(canvas)
    if H > W:  # portrait 7-inch: same layout as the phone set
        halo(canvas, (140, 60, W - 140, 600))
        words = sub.split(' '); k = len(words) // 2 + (1 if len(words) % 2 else 0)
        line(d, W / 2, 232, head, font(62, 600), (163, 163, 163), -2.2)
        hf = font(92, 700)
        for i, t in enumerate((' '.join(words[:k]), ' '.join(words[k:]))): line(d, W / 2, 352 + i * 100, t, hf, (0, 0, 0), -3.6)
        top, bottom = 500, H - 84
    else:
        halo(canvas, (500, 20, W - 500, 380))
        line(d, W / 2, 150, head, font(56, 600), (163, 163, 163), -2.0)
        line(d, W / 2, 252, sub, font(86, 700), (0, 0, 0), -3.4)
        top, bottom = 330, H - 64
    # fit device into the box below the copy
    probe = device(Image.new('RGB', scr.size), set_name.split('-')[0])
    s = min((bottom - top) / probe.size[1], (W - 160) / probe.size[0])
    scr = scr.resize((round(scr.size[0] * s), round(scr.size[1] * s)), Image.LANCZOS)
    dev = device(scr, set_name.split('-')[0])
    pos = ((W - dev.size[0]) // 2, bottom - dev.size[1])
    shadow(canvas, dev, pos); canvas.alpha_composite(dev, pos)
    out_dir = os.path.join(HERE, 'export', folder); os.makedirs(out_dir, exist_ok=True)
    out = os.path.join(out_dir, name + '.png'); canvas.convert('RGB').save(out, optimize=True); print(out)

def feature_graphic():
    """1024x500, in the spirit of the iOS product-page header: three framed phones on warm stripes.
    Drawn at 2x and reduced. Keeps all detail inside the centre-safe area; no text (Play overlays none,
    but it may crop edges on some surfaces)."""
    S = 2; W, H = 1024 * S, 500 * S
    c = Image.new('RGBA', (W, H), (251, 242, 237, 255))
    stripes = Image.new('RGBA', (W, H), (0, 0, 0, 0)); sd = ImageDraw.Draw(stripes)
    for x0 in (-500, -150, 1500, 1850):
        sd.line((x0, H + 200, x0 + 900, -200), fill=(246, 226, 216, 255), width=110)
    c.alpha_composite(stripes)
    shots = [('collage/screens/show_scamtown.png', 0.80), ('pixel-10-pro/screens/02-player.png', 0.92),
             ('pixel-10-pro/screens/01-inbox.png', 0.80)]
    xs = (W * 0.27, W * 0.5, W * 0.73)
    for (path, hf), cx in zip(shots, xs):
        ph = phone(path); h = round(H * hf); ph = ph.resize((round(ph.size[0] * h / ph.size[1]), h), Image.LANCZOS)
        pos = (round(cx - ph.size[0] / 2), round((H - h) / 2 + (0 if hf > 0.9 else H * 0.02)))
        shadow(c, ph, pos, blur=18 * S, alpha=50); c.alpha_composite(ph, pos)
    out_dir = os.path.join(HERE, 'export', 'feature-graphic'); os.makedirs(out_dir, exist_ok=True)
    out = os.path.join(out_dir, 'Feature_Graphic_1024x500.png')
    c.convert('RGB').resize((1024, 500), Image.LANCZOS).save(out, optimize=True); print(out)

if __name__ == '__main__':
    f = sys.argv[1] if len(sys.argv) > 1 else ''
    for set_name in SETS:
        for name, src, head, sub in COPY:
            if f in set_name or f in name: render(set_name, name, src, head, sub)
    if f in 'feature-graphic': feature_graphic()
