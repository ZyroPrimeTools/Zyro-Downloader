#!/usr/bin/env python3
"""Regenerate Zyro launcher/adaptive/splash icons with proper safe-zone fit.

Source logo A is an opaque midnight square with a gradient Z. We extract the
Z with transparency (border-connected dark background removal), then place it
by its minimum enclosing circle so the whole Z + arrowhead stays inside
Android adaptive-icon masks (circle/squircle/rounded-square) with margin.
"""
import math
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
from scipy import ndimage

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
SRC = os.path.join(ROOT, "branding/zyro-logo-modern.png")
BG = (11, 8, 21, 255)  # midnight matching logo background #0B0815


def extract_z():
    im = Image.open(SRC).convert("RGB")
    a = np.array(im).astype(int)
    v = a.max(axis=2)
    dark = v < 38
    labels, _ = ndimage.label(dark)
    border = set(np.unique(np.concatenate(
        [labels[0], labels[-1], labels[:, 0], labels[:, -1]]))) - {0}
    bg_mask = np.isin(labels, list(border))
    alpha = np.where(bg_mask, 0, 255).astype(np.uint8)
    alpha = np.array(Image.fromarray(alpha).filter(ImageFilter.GaussianBlur(1.1)))
    rgba = np.dstack([np.array(im), alpha])
    z = Image.fromarray(rgba, "RGBA")
    bbox = z.getbbox()
    return z.crop(bbox)


def min_enclosing_circle(img):
    """Approx minimum enclosing circle of opaque pixels; returns (cx, cy, r)
    in image coords, computed on a downscaled mask for speed."""
    small = img.resize((img.width // 4, img.height // 4))
    pts = np.argwhere(np.array(small)[:, :, 3] > 128)[:, ::-1].astype(float) * 4
    # core-set iteration
    c = pts.mean(axis=0)
    r = 0.0
    for i in range(1, 4001):
        p = pts[np.argmax(((pts - c) ** 2).sum(axis=1))]
        d = np.linalg.norm(p - c)
        if d <= r:
            break
        step = 1.0 / i
        c = c + (p - c) * step
        r = r + (d - r) * step
    # exact radius for final centre
    r = float(np.sqrt(((pts - c) ** 2).sum(axis=1)).max())
    return float(c[0]), float(c[1]), r


Z = extract_z()
CX, CY, CR = min_enclosing_circle(Z)
print(f"Z crop {Z.size}, enclosing centre=({CX:.0f},{CY:.0f}) r={CR:.0f} "
      f"(r/height={CR / Z.height:.3f})")


def place(canvas_size, radius_frac, background=None):
    """Return square RGBA canvas with Z centred so its enclosing circle
    radius = radius_frac * canvas_size."""
    scale = (radius_frac * canvas_size) / CR
    w, h = max(1, round(Z.width * scale)), max(1, round(Z.height * scale))
    z = Z.resize((w, h), Image.LANCZOS)
    canvas = Image.new("RGBA", (canvas_size, canvas_size),
                       background if background else (0, 0, 0, 0))
    x = round(canvas_size / 2 - CX * scale)
    y = round(canvas_size / 2 - CY * scale)
    canvas.alpha_composite(z, (x, y))
    return canvas


def save(img, *parts):
    path = os.path.join(RES, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path)
    print("wrote", os.path.relpath(path, ROOT), img.size)


# --- Adaptive foreground: 108dp canvas, mask viewport is centre 72dp,
# circle mask radius 36dp. Enclosing radius 31.5dp => 4.5dp margin.
ADAPT_R = 31.5 / 108.0
fg = place(432, ADAPT_R)  # xxxhdpi
save(fg, "drawable-xxxhdpi", "ic_launcher_foreground.png")
print(f"adaptive Z height = {Z.height * (ADAPT_R * 432) / CR / 432:.1%} of canvas")

# --- Legacy launcher icons (48dp base): Z with comfortable padding.
# Square: enclosing radius 46% (height ~73%). Round: circle-cropped,
# enclosing radius 43% so nothing touches the circle edge.
for name, size in [("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
                   ("xxhdpi", 144), ("xxxhdpi", 192)]:
    save(place(size, 0.46, BG), f"mipmap-{name}", "ic_launcher.png")
    round_icon = place(size, 0.43, BG)
    mask = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, size * 4 - 1, size * 4 - 1], fill=255)
    round_icon.putalpha(mask.resize((size, size), Image.LANCZOS))
    save(round_icon, f"mipmap-{name}", "ic_launcher_round.png")

# --- Splash / in-app logo: transparent, padded, fitCenter-friendly.
save(place(512, 0.42), "drawable-nodpi", "zyro_logo.png")

# --- Preview sheet: adaptive composite cropped to 72dp viewport, masked.
def adaptive_composite(size=432):
    comp = Image.new("RGBA", (size, size), BG)
    comp.alpha_composite(place(size, ADAPT_R))
    crop = int(size * 72 / 108)
    off = (size - crop) // 2
    return comp.crop((off, off, off + crop, off + crop))


def mask_circle(s):
    m = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(m).ellipse([0, 0, s * 4 - 1, s * 4 - 1], fill=255)
    return m.resize((s, s), Image.LANCZOS)


def mask_squircle(s, n=4.0):
    y, x = np.mgrid[0:s, 0:s]
    x = (x - s / 2 + 0.5) / (s / 2)
    y = (y - s / 2 + 0.5) / (s / 2)
    inside = (np.abs(x) ** n + np.abs(y) ** n) <= 1.0
    return Image.fromarray((inside * 255).astype(np.uint8)).filter(
        ImageFilter.GaussianBlur(1))


def mask_rounded(s, frac=0.22):
    m = Image.new("L", (s * 4, s * 4), 0)
    ImageDraw.Draw(m).rounded_rectangle(
        [0, 0, s * 4 - 1, s * 4 - 1], radius=int(s * 4 * frac), fill=255)
    return m.resize((s, s), Image.LANCZOS)


def apply_mask(img, mask):
    out = img.copy()
    out.putalpha(mask)
    return out


comp = adaptive_composite()
S = comp.width
panels = [
    ("Circle mask", apply_mask(comp, mask_circle(S))),
    ("Squircle mask", apply_mask(comp, mask_squircle(S))),
    ("Rounded square", apply_mask(comp, mask_rounded(S))),
    ("Legacy icon", place(S, 0.46, BG)),
]
small = apply_mask(comp, mask_circle(S)).resize((48, 48), Image.LANCZOS)

PW, PH, PAD, LABEL = 320, 320, 36, 44
sheet_w = PAD + len(panels) * (PW + PAD)
sheet_h = PAD + PH + LABEL + 110
sheet = Image.new("RGB", (sheet_w, sheet_h), (24, 24, 30))
draw = ImageDraw.Draw(sheet)
try:
    font = ImageFont.truetype(
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 26)
    font_small = ImageFont.truetype(
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 22)
except OSError:
    font = font_small = ImageFont.load_default()

for i, (label, panel) in enumerate(panels):
    x = PAD + i * (PW + PAD)
    sheet.paste(panel.resize((PW, PH), Image.LANCZOS), (x, PAD), panel.resize((PW, PH), Image.LANCZOS))
    draw.text((x + PW / 2, PAD + PH + 8), label, font=font,
              fill=(235, 235, 240), anchor="ma")

y0 = PAD + PH + LABEL + 14
draw.text((PAD, y0), "Small size (48px circle):", font=font_small,
          fill=(200, 200, 210), anchor="la")
for j, px in enumerate([48, 72, 96]):
    icon = apply_mask(comp, mask_circle(S)).resize((px, px), Image.LANCZOS)
    sheet.paste(icon, (PAD + 330 + j * 130, y0 - 6), icon)

out = os.path.expanduser(
    "~/workspace/goals/zyro-premium-downloader-app/files/zyro-icon-fit-preview.png")
os.makedirs(os.path.dirname(out), exist_ok=True)
sheet.save(out)
print("wrote preview", out, sheet.size)
