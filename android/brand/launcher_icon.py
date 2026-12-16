#!/usr/bin/env python3
"""Brink's Android launcher icon and its companions, generated from the iOS lattice mark.

    python3 android/brand/launcher_icon.py              # writes the resources below
    python3 android/brand/launcher_icon.py --preview D  # also writes SVG twins and an HTML contact sheet to D

The mark is the one in ProjectBrink/AppIcon.icon (lattice, 26 Nov 2026): six bars D apart, lengths 1,3,5,2,3,1 x D,
on one midline, turned 45 degrees about the outline's centre. Every file here is drawn from the numbers below, so
the phone, Wear, TV, notification and Play Store copies cannot drift apart.

Android rules it follows (developer.android.com, adaptive icons / Play icon spec / splash screen / TV icons):
- Layers are 108 x 108 dp; launchers show about the middle 72 dp and may move or scale layers within the outer 18 dp.
- The logo stays inside the 66 dp safe zone that no OEM mask clips: the farthest bar end is MARK_RADIUS dp from the
  centre, so the mark survives a circle, squircle, rounded square or any Pixel shape. Google suggests a logo of at
  least 48 dp; the owner chose a smaller 42 dp mark (26 Nov 2026), close to the iOS icon's proportion.
- No mask around the outline and no drop shadow: like the iOS glass, each bar has a thin translucent white rim that
  lets the orange through, so its edge reads as glass rather than a cut-out.
- A monochrome layer (Android 13+ themed icons) with the same bars in one flat colour; the system tints it.
- Play Store: a 512 px full-square sRGB PNG with no alpha and no outer shadow; Play applies its own mask.
- Splash screen (Android 12+) reuses the adaptive icon: the 66 dp safe zone maps to a 147 dp circle inside 160 dp.
- TV: a 16:9 banner that carries the app name, and no themed layer (Android TV OS has no themed icons).

Colour: the iOS icon is Display P3, which launchers don't render. The fills below are its gradient mapped into sRGB
with the CSS Color 4 method (OKLCH chroma reduction to within 0.02 dEOK, then clip).
"""
import argparse
import math
import shutil
import subprocess
import tempfile
from pathlib import Path

ANDROID = Path(__file__).resolve().parents[1]

# --- The mark (ProjectBrink/AppIcon.icon/Assets/Glass-Bar-N.svg), in its own units.
X0, X5 = 68.7116, 590.9507
D = (X5 - X0) / 5
MID = 316.087
UNITS = [1, 3, 5, 2, 3, 1]
CENTRE_X = 329.8311          # outline centre; with MID it is the point the icon turns the mark about
BAR_W = 72.0                 # bar width
_C = math.sqrt(0.5)


def _outline():
    """Width of the turned mark's outline (caps included) and the farthest ink from its centre, in mark units."""
    xs, r = [], 0.0
    for i, n in enumerate(UNITS):
        u = X0 + i * D - CENTRE_X
        for v in (-n * D / 2, n * D / 2):
            x, y = _C * (u - v), _C * (u + v)
            xs.append(x)
            r = max(r, math.hypot(x, y))
    return max(xs) - min(xs) + BAR_W, r + BAR_W / 2


OUTLINE, REACH = _outline()

# --- Sizes, in dp on the 108 dp adaptive canvas.
MARK_BOX = 42.0                                  # outline width (owner, 26 Nov 2026: "can be smaller" than 50)
MARK_RADIUS = REACH * MARK_BOX / OUTLINE         # 24.6 dp: well inside the 33 dp safe-zone radius
STATUS_BOX = 20.0                                # status-bar icon: 20 dp live area on a 24 dp grid
STATUS_WEIGHT = 0.8                              # thinner bars there (55% of the spacing, not 69%) so the gaps stay open at 24 dp

# --- Colour (sRGB).
BG_TOP, BG_BOTTOM = "FF8349", "FF3500"           # display-p3(1, .525, .3) -> display-p3(.933, .289, .149)
BAR_TOP, BAR_BOTTOM = "FFFFFF", "FFD7CB"         # white -> display-p3(1, .851, .804), each bar top to bottom
RIM, RIM_ALPHA = 0.075, 0.42                     # glass edge: 7.5% of the bar width each side, white at 42%
INK, WHITE, BLACK, GRAPHITE = "000000", "FFFFFF", "000000", "2A2A2A"

# "Brink" in Google Sans Flex, weight 700 (the app's own font, app/src/main/res/font/google_sans_flex.ttf, OFL), as
# outlines at 1000 units per em, baseline at y = 0, y down. Remake it with:
#   swiftc -O wordmark_path.swift -o /tmp/wordmark_path && /tmp/wordmark_path ../app/src/main/res/font/google_sans_flex.ttf Brink 700 > wordmark.json
WORDMARK_FILE = Path(__file__).with_name("wordmark.json")


# ----------------------------------------------------------------------------------------------------------------
def bars(box, cx, cy, weight=1.0):
    """[(top end, bottom end)] of each bar on screen, and the stroke width, for an outline `box` wide at (cx, cy).
    `weight` thins the bars; the scale is chosen so the inked outline is still `box` wide."""
    k = box / (OUTLINE - BAR_W + weight * BAR_W)
    out = []
    for i, n in enumerate(UNITS):
        u = X0 + i * D - CENTRE_X
        ends = []
        for v in (-n * D / 2, n * D / 2):
            ends.append((cx + k * _C * (u - v), cy + k * _C * (u + v)))
        out.append(tuple(ends))
    return out, weight * BAR_W * k


def f(v):
    s = f"{v:.3f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def segments_d(segs, dx=0.0, dy=0.0):
    return "".join(f"M{f(a[0] + dx)},{f(a[1] + dy)}L{f(b[0] + dx)},{f(b[1] + dy)}" for a, b in segs)


# ----------------------------------------------------------------------------------------------------------------
# Android VectorDrawable writers
AAPT = 'xmlns:aapt="http://schemas.android.com/aapt"'


def vd(w, h, body, comment, aapt=False, banner=False):
    ns = f' {AAPT}' if aapt else ""
    if banner:  # Leanback launcher banner uses the full 320 x 180 canvas.
        ns += ' xmlns:tools="http://schemas.android.com/tools" tools:ignore="VectorRaster"'
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {comment}\n     Generated by android/brand/launcher_icon.py; edit that, not this. -->\n'
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{ns}\n'
            f'    android:width="{f(w)}dp" android:height="{f(h)}dp" android:viewportWidth="{f(w)}" android:viewportHeight="{f(h)}">\n'
            f'{body}</vector>\n')


def vd_gradient(attr, x1, y1, x2, y2, c1, c2, indent="        "):
    return (f'{indent}<aapt:attr name="android:{attr}">\n'
            f'{indent}    <gradient android:type="linear" android:startX="{f(x1)}" android:startY="{f(y1)}" android:endX="{f(x2)}" android:endY="{f(y2)}">\n'
            f'{indent}        <item android:offset="0" android:color="#FF{c1}" />\n'
            f'{indent}        <item android:offset="1" android:color="#FF{c2}" />\n'
            f'{indent}    </gradient>\n{indent}</aapt:attr>\n')


def vd_background(w, h, grad_y0, grad_y1):
    return (f'    <path android:pathData="M0,0H{f(w)}V{f(h)}H0Z">\n'
            f'{vd_gradient("fillColor", w / 2, grad_y0, w / 2, grad_y1, BG_TOP, BG_BOTTOM)}    </path>\n')


def vd_glass_bars(segs, width):
    """The glass rim (one translucent white stroke over all six bars), then each bar, narrower, white to peach."""
    out = (f'    <path android:pathData="{segments_d(segs)}" android:strokeColor="#FF{WHITE}" android:strokeAlpha="{RIM_ALPHA}"'
           f' android:strokeWidth="{f(width)}" android:strokeLineCap="round" />\n')
    inner = width * (1 - 2 * RIM)
    for a, b in segs:
        top, bottom = min(a[1], b[1]) - width / 2, max(a[1], b[1]) + width / 2
        out += (f'    <path android:pathData="M{f(a[0])},{f(a[1])}L{f(b[0])},{f(b[1])}" android:strokeWidth="{f(inner)}" android:strokeLineCap="round">\n'
                f'{vd_gradient("strokeColor", (a[0] + b[0]) / 2, top, (a[0] + b[0]) / 2, bottom, BAR_TOP, BAR_BOTTOM)}    </path>\n')
    return out


def vd_flat_bars(segs, width, colour):
    return (f'    <path android:pathData="{segments_d(segs)}" android:strokeColor="#FF{colour}"'
            f' android:strokeWidth="{f(width)}" android:strokeLineCap="round" />\n')


def adaptive(background, foreground, monochrome="@drawable/ic_launcher_monochrome", note=""):
    note = f"<!-- {note} -->\n" if note else ""
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + note +
            '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
            f'    <background android:drawable="{background}" />\n'
            f'    <foreground android:drawable="{foreground}" />\n'
            f'    <monochrome android:drawable="{monochrome}" />\n'
            '</adaptive-icon>\n')


def solid(colour):
    return ('<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">\n'
            f'    <solid android:color="#FF{colour}" />\n</shape>\n')


# ----------------------------------------------------------------------------------------------------------------
# SVG twins (same geometry, same rim) for previews and the Play Store render
def svg(w, h, body, defs=""):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{f(w)}" height="{f(h)}" viewBox="0 0 {f(w)} {f(h)}">'
            f'<defs>{defs}</defs>{body}</svg>')


def svg_grad(gid, x1, y1, x2, y2, c1, c2):
    return (f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{f(x1)}" y1="{f(y1)}" x2="{f(x2)}" y2="{f(y2)}">'
            f'<stop offset="0" stop-color="#{c1}"/><stop offset="1" stop-color="#{c2}"/></linearGradient>')


def svg_background(w, h, grad_y0, grad_y1, gid="bg"):
    return svg_grad(gid, w / 2, grad_y0, w / 2, grad_y1, BG_TOP, BG_BOTTOM), f'<rect width="{f(w)}" height="{f(h)}" fill="url(#{gid})"/>'


def svg_glass_bars(segs, width, prefix="b"):
    defs = ""
    body = f'<path d="{segments_d(segs)}" fill="none" stroke="#{WHITE}" stroke-opacity="{RIM_ALPHA}" stroke-width="{f(width)}" stroke-linecap="round"/>'
    inner = width * (1 - 2 * RIM)
    for i, (a, b) in enumerate(segs):
        top, bottom = min(a[1], b[1]) - width / 2, max(a[1], b[1]) + width / 2
        x = (a[0] + b[0]) / 2
        defs += svg_grad(f"{prefix}{i}", x, top, x, bottom, BAR_TOP, BAR_BOTTOM)
        body += f'<path d="M{f(a[0])},{f(a[1])}L{f(b[0])},{f(b[1])}" fill="none" stroke="url(#{prefix}{i})" stroke-width="{f(inner)}" stroke-linecap="round"/>'
    return defs, body


def svg_flat_bars(segs, width, colour):
    return f'<path d="{segments_d(segs)}" fill="none" stroke="#{colour}" stroke-width="{f(width)}" stroke-linecap="round"/>'


# ----------------------------------------------------------------------------------------------------------------
def wordmark():
    import json
    return json.loads(WORDMARK_FILE.read_text())


def banner_layout():
    """TV banner, 320 x 180 dp: the mark, then "Brink" in white, centred as one lockup."""
    w, h, box = 320.0, 180.0, 76.0
    wm = wordmark()
    cap = 40.0
    s = cap / wm["cap"]
    gap = 20.0
    width = box + gap + (wm["x1"] - wm["x0"]) * s
    left = (w - width) / 2
    segs, bw = bars(box, left + box / 2, h / 2)
    tx = left + box + gap - wm["x0"] * s
    ty = h / 2 + cap / 2
    return w, h, segs, bw, wm, s, tx, ty


def write(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    return path


def generate(root):
    root = Path(root)
    segs, bw = bars(MARK_BOX, 54, 54)
    welcome_segs, welcome_bw = bars(MARK_BOX, 36, 36)
    app_res, wear_res = root / "app/src/main/res", root / "wear/src/main/res"
    note = (f"Brink mark (iOS lattice) on the 108 dp adaptive canvas: {f(MARK_BOX)} dp outline, farthest ink {f(MARK_RADIUS)} dp from"
            " the centre, inside the 66 dp safe zone.")
    files = {
        "drawable/ic_launcher_background.xml": vd(108, 108, vd_background(108, 108, 18, 90),
            "Orange gradient across the visible 72 dp: the iOS AppIcon.icon fill, mapped to sRGB.", aapt=True),
        "drawable/ic_launcher_foreground.xml": vd(108, 108, vd_glass_bars(segs, bw),
            note + "\n     A translucent white rim (the iOS glass edge), then each bar white to peach, top to bottom.", aapt=True),
        "drawable/brink_welcome_mark.xml": vd(72, 72, vd_background(72, 72, 0, 72) + vd_flat_bars(welcome_segs, welcome_bw, WHITE),
            "Welcome mark on the visible 72 dp canvas with opaque white bars.", aapt=True),
        "drawable/ic_launcher_monochrome.xml": vd(108, 108, vd_flat_bars(segs, bw, WHITE),
            note + "\n     Themed icons (Android 13+) tint this; the Black and Graphite icons draw it as white bars."),
        "drawable/ic_launcher_foreground_ink.xml": vd(108, 108, vd_flat_bars(segs, bw, INK), note + "\n     Ink bars for the White icon."),
        "drawable/ic_launcher_background_black.xml": solid(BLACK),
        "drawable/ic_launcher_background_white.xml": solid(WHITE),
        "drawable/ic_launcher_background_graphite.xml": solid(GRAPHITE),
        "mipmap-anydpi/ic_launcher.xml": adaptive("@drawable/ic_launcher_background", "@drawable/ic_launcher_foreground"),
        "mipmap-anydpi/ic_launcher_round.xml": adaptive("@drawable/ic_launcher_background", "@drawable/ic_launcher_foreground"),
        "mipmap-anydpi/ic_launcher_black.xml": adaptive("@drawable/ic_launcher_background_black", "@drawable/ic_launcher_monochrome"),
        "mipmap-anydpi/ic_launcher_white.xml": adaptive("@drawable/ic_launcher_background_white", "@drawable/ic_launcher_foreground_ink"),
        "mipmap-anydpi/ic_launcher_graphite.xml": adaptive("@drawable/ic_launcher_background_graphite", "@drawable/ic_launcher_monochrome"),
    }
    ssegs, sbw = bars(STATUS_BOX, 12, 12, STATUS_WEIGHT)
    files["drawable/ic_stat_brink.xml"] = vd(24, 24, vd_flat_bars(ssegs, sbw, WHITE),
        "Status-bar mark for every Brink notification, including Media3 playback (values/brink_notification_icon.xml).\n"
        f"     White on transparent; the system tints it. {f(STATUS_BOX)} dp outline on the 24 dp grid.")
    files["values/brink_notification_icon.xml"] = (
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Media3\'s playback notification draws this resource as its small icon; point it at the Brink mark.\n'
        '     Generated by android/brand/launcher_icon.py. -->\n<resources>\n'
        '    <drawable xmlns:tools="http://schemas.android.com/tools" tools:ignore="UnusedResources" name="media3_notification_small_icon">@drawable/ic_stat_brink</drawable>\n</resources>\n')
    written = [write(app_res / name, text) for name, text in files.items()]
    # Wear OS: its own module, same layers.
    for name in ("drawable/ic_launcher_background.xml", "drawable/ic_launcher_foreground.xml", "drawable/ic_launcher_monochrome.xml"):
        written.append(write(wear_res / name, files[name]))
    written.append(write(wear_res / "mipmap-anydpi/ic_launcher.xml",
                         adaptive("@drawable/ic_launcher_background", "@drawable/ic_launcher_foreground")))
    # TV banner (the module also builds from app/src/main/res, so the launcher icon is shared).
    w, h, bsegs, bbw, wm, s, tx, ty = banner_layout()
    body = (vd_background(w, h, 0, h) + vd_glass_bars(bsegs, bbw) +
            f'    <group android:translateX="{f(tx)}" android:translateY="{f(ty)}" android:scaleX="{s:.6f}" android:scaleY="{s:.6f}">\n'
            f'        <path android:pathData="{wm["d"]}" android:fillColor="#FF{WHITE}" />\n    </group>\n')
    written.append(write(root / "tv/src/main/res/drawable/brink_tv_banner.xml",
                         vd(w, h, body, "Android TV banner, 320 x 180 dp: the Brink mark and name (Google Sans Flex Bold).", aapt=True, banner=True)))
    old_banner = root / "tv/src/main/res/drawable-xhdpi/brink_tv_banner.png"
    if old_banner.exists():
        old_banner.unlink()
        if not any(old_banner.parent.iterdir()):
            old_banner.parent.rmdir()
    return written


def svg_icon(kind="default", size=108, crop=None):
    """SVG twin of an adaptive icon's layers, composited, on the 108 dp canvas (crop = visible window)."""
    segs, bw = bars(MARK_BOX, 54, 54)
    if kind == "default":
        gdefs, bg = svg_background(108, 108, 18, 90)
        bdefs, fg = svg_glass_bars(segs, bw)
        defs, body = gdefs + bdefs, bg + fg
    elif kind == "foreground":
        defs, body = svg_glass_bars(segs, bw)
    elif kind == "background":
        defs, bg = svg_background(108, 108, 18, 90)
        body = bg
    elif kind == "monochrome":
        defs, body = "", svg_flat_bars(segs, bw, WHITE)
    else:
        colours = {"black": (BLACK, WHITE), "white": (WHITE, INK), "graphite": (GRAPHITE, WHITE)}[kind]
        defs, body = "", f'<rect width="108" height="108" fill="#{colours[0]}"/>' + svg_flat_bars(segs, bw, colours[1])
    x0, y0, cw = (0, 0, 108) if crop is None else crop
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="{f(x0)} {f(y0)} {f(cw)} {f(cw)}">'
            f'<defs>{defs}</defs>{body}</svg>')


def svg_status():
    segs, bw = bars(STATUS_BOX, 12, 12, STATUS_WEIGHT)
    return svg(24, 24, svg_flat_bars(segs, bw, WHITE))


def svg_banner():
    w, h, segs, bw, wm, s, tx, ty = banner_layout()
    gdefs, bg = svg_background(w, h, 0, h)
    bdefs, fg = svg_glass_bars(segs, bw, "tb")
    text = f'<path transform="translate({f(tx)} {f(ty)}) scale({s:.6f})" d="{wm["d"]}" fill="#{WHITE}"/>'
    return svg(w, h, bg + fg + text, gdefs + bdefs)


CHROME = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"


def chrome_png(html_or_svg, w, h, out, suffix=".svg"):
    with tempfile.TemporaryDirectory() as work:
        src = Path(work) / f"in{suffix}"
        src.write_text(html_or_svg)
        subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--force-device-scale-factor=1",
                        f"--user-data-dir={work}/profile", f"--window-size={w},{h}", f"--screenshot={out}", src.as_uri()],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def play_store_icon(out):
    """512 px full square of what the launcher shows (the middle 72 dp), opaque sRGB. Play applies its own mask."""
    from PIL import Image
    tmp = Path(out).with_suffix(".tmp.png")
    chrome_png(svg_icon("default", 512, crop=(18, 18, 72)), 512, 512, tmp)
    Image.open(tmp).convert("RGB").save(out, optimize=True)
    tmp.unlink()


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--root", default=str(ANDROID), help="android/ folder to write into")
    p.add_argument("--preview", help="folder for SVG twins (and nothing is written to --root's res unless --write)")
    p.add_argument("--no-write", action="store_true", help="only write the preview")
    a = p.parse_args()
    if not a.no_write:
        for path in generate(a.root):
            print("wrote", path.relative_to(a.root))
        play_store_icon(Path(a.root) / "app/src/main/ic_launcher-playstore.png")
        print("wrote app/src/main/ic_launcher-playstore.png")
    if a.preview:
        d = Path(a.preview)
        d.mkdir(parents=True, exist_ok=True)
        for kind in ("default", "foreground", "background", "monochrome", "black", "white", "graphite"):
            (d / f"{kind}.svg").write_text(svg_icon(kind))
        (d / "status.svg").write_text(svg_status())
        (d / "tv_banner.svg").write_text(svg_banner())
        print(f"mark {f(MARK_BOX)} dp, farthest ink {f(MARK_RADIUS)} dp, bar {f(bars(MARK_BOX, 54, 54)[1])} dp; previews in {d}")


if __name__ == "__main__":
    main()
