"""Play feature graphic, logo only: the Brink lattice mark on the launcher's orange gradient, 1024x500 opaque RGB.
Drawn by android/brand/launcher_icon.py's own helpers so mark and colours match the icon. Needs Google Chrome (headless).
Run: python3 docs/press/play-store-pixel-10-pro/cover_logo.py"""
import os, re, sys
from pathlib import Path
from PIL import Image
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[2] / 'android' / 'brand'))
import launcher_icon as L

S = 2; W, H = 1024 * S, 500 * S
segs, bw = L.bars(232 * S, W / 2, H / 2)            # mark outline 232 px wide, centred
gdefs, bg = L.svg_background(W, H, 0, H)
# No translucent glass rim here: at 1024x500 it reads as a blur halo. Solid bars, the full stroke width,
# each with the icon's white-to-peach gradient, so the edges stay crisp.
L.RIM = 0.0
bdefs, fg = L.svg_glass_bars(segs, bw, 'c')
fg = re.sub(r'<path d="[^"]*" fill="none" stroke="#FFFFFF" stroke-opacity="[^"]*"[^>]*/>', '', fg, count=1)
out = HERE / 'export' / 'feature-graphic' / 'Feature_Graphic_Logo_1024x500.png'
tmp = out.with_suffix('.tmp.png')
L.chrome_png(L.svg(W, H, bg + fg, gdefs + bdefs), W, H, tmp)
Image.open(tmp).convert('RGB').resize((1024, 500), Image.LANCZOS).save(out, optimize=True); tmp.unlink()
# a 2x copy for decks and previews (Play itself takes only the 1024x500 file)
L.chrome_png(L.svg(W, H, bg + fg, gdefs + bdefs), W, H, tmp)
Image.open(tmp).convert('RGB').save(out.with_name('Feature_Graphic_Logo_2048x1000_preview.png'), optimize=True); tmp.unlink()
print(out)
