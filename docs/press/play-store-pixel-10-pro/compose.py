"""Play Store phone screenshots: headline over a framed Pixel 10 Pro, 1440x2560 (9:16), opaque RGB.
Run: python3 docs/press/play-store-pixel-10-pro/compose.py
Frame: pixel-10-pro-frame.png (1510x3088, screen hole 1280x2856 at 99,100, mask beside it)."""
import os
from PIL import Image, ImageDraw, ImageFont, ImageFilter
HERE = os.path.dirname(os.path.abspath(__file__))
PRESS = os.path.dirname(HERE)
FONT = os.path.join(PRESS, '..', '..', 'android/app/src/main/res/font/google_sans_flex.ttf')
W, H = 1440, 2560
PHONE_H = 1930; BOTTOM = 84
SX, SY, SW, SH = 99, 100, 1280, 2856

SHOTS = [
 ('01_Inbox', 'pixel-10-pro/screens/01-inbox.png', 'Your podcasts, all caught up.', 'New episodes land\nright in your Inbox.'),
 ('02_Up-Next', 'pixel-10-pro/screens/04-up-next.png', 'Simple and neat.', 'Find the episodes\nyou want to listen.'),
 ('03_Discover', 'pixel-10-pro/screens/06-discover.png', 'Discover.', 'See what people across\nthe world are listening to.'),
 ('04_Show-page', 'collage/screens/show_scamtown.png', 'Beautiful and dynamic.', 'Design that adapts to\nindividual podcast.'),
 ('05_Episode-page', 'collage/screens/ep_seinfeld.png', 'Show notes, front and centre.', 'Every episode,\nin full colour.'),
 ('06_Player', 'pixel-10-pro/screens/02-player.png', 'A better way to listen.', 'Built and designed\nfor power users.'),
 ('07_Folders', 'collage/screens/folders_new.png', 'Your podcast library, your way.', 'Organise your shows\ninto folders.'),
 ('08_Listening-stats', 'pixel-10-pro/screens/07-listening-stats.png', 'Every minute, counted.', 'See how much\nyou have been listening.'),
]

def font(size, weight):
    f = ImageFont.truetype(FONT, size)
    vals = []
    for a in f.get_variation_axes():
        n = a.get('name', b''); n = n.decode() if isinstance(n, bytes) else n
        vals.append(weight if n.lower().startswith('weight') else a['default'])
    f.set_variation_by_axes(vals)
    return f

def line(d, cx, y, text, f, fill, track):
    """Centred text with tracking (px per glyph)."""
    ws = [d.textlength(c, font=f) + track for c in text]
    x = cx - (sum(ws) - track) / 2
    for c, w in zip(text, ws):
        d.text((x, y), c, font=f, fill=fill, anchor='ls'); x += w

def android_status_bar(im, clear_top=False):
    """Captures taken outside the Pixel 10 Pro press set carry the raw emulator status bar. Paint its ink
    out, then stamp the clock and icons of the Library press capture so all eight frames match.
    clear_top also whitens the band behind the bar (scrolled content showing through)."""
    import statistics
    src = Image.open(os.path.join(PRESS, 'pixel-10-pro/screens/05-library.png')).convert('RGB')
    w = im.size[0]; px, sp = im.load(), src.load()
    TOP = 94
    rows = []
    for y in range(TOP):
        mid = [px[x, y] for x in range(340, 760, 4)]
        rows.append(tuple(int(statistics.median(p[i] for p in mid)) for i in range(3)))
    if clear_top:
        for y in range(TOP + 16):
            for x in range(w): px[x, y] = (255, 255, 255)
        rows = [(255, 255, 255)] * TOP
    else:
        ink = [[False] * w for _ in range(TOP)]
        for y in range(TOP):
            for x in list(range(20, 330)) + list(range(780, w - 10)):
                if sum(abs(px[x, y][i] - rows[y][i]) for i in range(3)) > 150: ink[y][x] = True
        for y in range(TOP):
            for x in range(w):
                if any(ink[yy][xx] for yy in range(max(0, y - 3), min(TOP, y + 4)) for xx in (x - 3, x, x + 3) if 0 <= xx < w):
                    px[x, y] = rows[y]
    r, g, b = rows[40]; light = (0.299 * r + 0.587 * g + 0.114 * b) / 255 > 0.5
    col = (28, 28, 28) if light else (255, 255, 255)
    # ink of the Library capture's bar as an alpha mask; these captures have a shorter status inset,
    # so everywhere but the folders frame it is drawn at 80% and centred on the emulator's own bar
    scale, cy = (1.0, None) if clear_top else (0.8, 56)
    for box, anchor in (((30, 20, 300, 130), 'l'), ((820, 20, 1060, 130), 'r')):
        m = Image.new('L', (box[2] - box[0], box[3] - box[1]), 0); mp = m.load()
        for y in range(box[1], box[3]):
            sbg = sp[540, y]
            for x in range(box[0], box[2]):
                a = min(1.0, max(0.0, (sum(sbg) - sum(sp[x, y])) / (sum(sbg) - 3 * 30 + 1)))
                mp[x - box[0], y - box[1]] = round(a * 255)
        bb = m.getbbox(); m = m.crop(bb)
        x0, y0, x1, y1 = (bb[0] + box[0], bb[1] + box[1], bb[2] + box[0], bb[3] + box[1])
        if scale != 1.0:
            m = m.resize((round(m.size[0] * scale), round(m.size[1] * scale)), Image.LANCZOS)
        ty = y0 if cy is None else round(cy - m.size[1] / 2)
        tx = x0 if anchor == 'l' else x1 - m.size[0]
        im.paste(Image.new('RGB', m.size, col), (tx, ty), m)
    return im

def phone(path):
    frame = Image.open(os.path.join(HERE, 'pixel-10-pro-frame.png')).convert('RGBA')
    mask = Image.open(os.path.join(HERE, 'pixel-10-pro-screen-mask.png')).convert('L')
    scr = Image.open(os.path.join(PRESS, path)).convert('RGB')
    if not path.startswith('pixel-10-pro/'): scr = android_status_bar(scr, clear_top='folders' in path)
    scr = scr.resize((SW, SH), Image.LANCZOS)
    full = Image.new('RGBA', frame.size, (0, 0, 0, 0)); full.paste(scr, (SX, SY))
    full.putalpha(mask)
    out = Image.new('RGBA', frame.size, (0, 0, 0, 0)); out.alpha_composite(full); out.alpha_composite(frame)
    return out

def render(name, path, sub, head):
    canvas = Image.new('RGBA', (W, H), (255, 255, 255, 255))
    # faint halo behind the copy, as in the iPhone set
    halo = Image.new('L', (W, H), 0)
    ImageDraw.Draw(halo).ellipse((140, 60, W - 140, 600), fill=10)
    halo = halo.filter(ImageFilter.GaussianBlur(70))
    canvas.paste(Image.new('RGBA', (W, H), (0, 0, 0, 255)), (0, 0), halo)
    d = ImageDraw.Draw(canvas)
    line(d, W / 2, 232, sub, font(62, 600), (163, 163, 163), -2.2)
    hf = font(92, 700)
    for i, t in enumerate(head.split('\n')):
        line(d, W / 2, 352 + i * 100, t, hf, (0, 0, 0), -3.6)
    ph = phone(path); s = PHONE_H / ph.size[1]
    ph = ph.resize((round(ph.size[0] * s), PHONE_H), Image.LANCZOS)
    canvas.alpha_composite(ph, ((W - ph.size[0]) // 2, H - BOTTOM - PHONE_H))
    out = os.path.join(HERE, 'export', name + '.png')
    canvas.convert('RGB').save(out, optimize=True); print(out)

if __name__ == '__main__':
    import sys
    for s in SHOTS:
        if len(sys.argv) < 2 or sys.argv[1] in s[0]: render(*s)
