#!/usr/bin/env python3
"""Draws the tvOS app icon and Top Shelf images from assets/brand/ into the asset catalog.

The icon is two parallax layers: the red gradient of app_logo_mark.png behind, its white
glyph in front. The Top Shelf images are the Android TV banner's layout (mark and wordmark
on near-black). Run it again after the brand assets change; it needs Pillow.

    python3 tvos/scripts/make_icons.py
"""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
BRAND = ROOT / "assets" / "brand"
CATALOG = ROOT / "tvos" / "Fetch" / "Assets.xcassets"
BRAND_ASSETS = CATALOG / "App Icon & Top Shelf Image.brandassets"
INFO = {"author": "xcode", "version": 1}

mark = Image.open(BRAND / "app_logo_mark.png").convert("RGBA")
wordmark = Image.open(BRAND / "app_logo_wordmark.png").convert("RGBA")
wordmark = wordmark.crop(wordmark.getbbox())  # the file has wide transparent margins

# The mark's gradient runs from its top-left corner to its bottom-right one.
RED_LIGHT = mark.getpixel((300, 40))[:3]
RED_DARK = mark.getpixel((1040, 780))[:3]
NEAR_BLACK_TOP = (0x22, 0x22, 0x22)
NEAR_BLACK_BOTTOM = (0x0D, 0x0D, 0x0D)


def diagonal(size, start, end):
    w, h = size
    small = Image.new("RGB", (64, 64))
    px = small.load()
    for y in range(64):
        for x in range(64):
            t = (x + y) / 126
            px[x, y] = tuple(round(a + (b - a) * t) for a, b in zip(start, end))
    return small.resize((w, h), Image.BILINEAR).convert("RGBA")


def vertical(size, top, bottom):
    small = Image.new("RGB", (1, 64))
    for y in range(64):
        t = y / 63
        small.putpixel((0, y), tuple(round(a + (b - a) * t) for a, b in zip(top, bottom)))
    return small.resize(size, Image.BILINEAR).convert("RGBA")


def glyph():
    """The mark's white dog-and-play glyph alone, on transparency, cropped to it."""
    out = Image.new("RGBA", mark.size, (0, 0, 0, 0))
    src, dst = mark.load(), out.load()
    for y in range(mark.size[1]):
        for x in range(mark.size[0]):
            r, g, b, a = src[x, y]
            # White on red: green rises from under 60 (any red of the gradient) to 255 (white),
            # so it is the glyph's coverage at anti-aliased edges.
            coverage = max(0, min(255, round((g - 60) * 255 / (255 - 60)))) if a else 0
            if coverage:
                dst[x, y] = (255, 255, 255, round(coverage * a / 255))
    return out.crop(out.getbbox())


GLYPH = glyph()


def fit(img, box_w, box_h):
    scale = min(box_w / img.width, box_h / img.height)
    return img.resize((max(1, round(img.width * scale)), max(1, round(img.height * scale))), Image.LANCZOS)


def centered(size, img, height_share):
    canvas = Image.new("RGBA", size, (0, 0, 0, 0))
    g = fit(img, size[0] * 0.8, size[1] * height_share)
    canvas.alpha_composite(g, ((size[0] - g.width) // 2, (size[1] - g.height) // 2))
    return canvas


def shelf(size):
    """The Android TV banner's layout: the mark, then the wordmark, centred on near-black."""
    w, h = size
    canvas = vertical(size, NEAR_BLACK_TOP, NEAR_BLACK_BOTTOM)
    icon = mark.resize((round(h * 0.34),) * 2, Image.LANCZOS)
    word = fit(wordmark, w * 0.4, icon.height * 0.3)
    gap = round(icon.height * 0.25)
    x = (w - (icon.width + gap + word.width)) // 2
    canvas.alpha_composite(icon, (x, (h - icon.height) // 2))
    canvas.alpha_composite(word, (x + icon.width + gap, (h - word.height) // 2))
    return canvas


def write_json(path, data):
    path.mkdir(parents=True, exist_ok=True)
    (path / "Contents.json").write_text(json.dumps(data, indent=2) + "\n")


def imageset(path, base_size, draw, scales):
    images = []
    for scale in scales:
        name = f"{path.stem.replace(' ', '')}@{scale}x.png"
        size = (base_size[0] * scale, base_size[1] * scale)
        path.mkdir(parents=True, exist_ok=True)
        draw(size).save(path / name, optimize=True)
        images.append({"filename": name, "idiom": "tv", "scale": f"{scale}x"})
    write_json(path, {"images": images, "info": INFO})


def imagestack(path, base_size, scales):
    layers = {
        "Front": lambda size: centered(size, GLYPH, 0.62),
        "Back": lambda size: diagonal(size, RED_LIGHT, RED_DARK),
    }
    write_json(path, {"info": INFO, "layers": [{"filename": f"{n}.imagestacklayer"} for n in layers]})
    for name, draw in layers.items():
        layer = path / f"{name}.imagestacklayer"
        write_json(layer, {"info": INFO})
        imageset(layer / "Content.imageset", base_size, draw, scales)


write_json(CATALOG, {"info": INFO})
write_json(BRAND_ASSETS, {
    "assets": [
        {"filename": "App Icon - App Store.imagestack", "idiom": "tv", "role": "primary-app-icon", "size": "1280x768"},
        {"filename": "App Icon.imagestack", "idiom": "tv", "role": "primary-app-icon", "size": "400x240"},
        {"filename": "Top Shelf Image Wide.imageset", "idiom": "tv", "role": "top-shelf-image-wide", "size": "2320x720"},
        {"filename": "Top Shelf Image.imageset", "idiom": "tv", "role": "top-shelf-image", "size": "1920x720"},
    ],
    "info": INFO,
})
imagestack(BRAND_ASSETS / "App Icon.imagestack", (400, 240), (1, 2))
imagestack(BRAND_ASSETS / "App Icon - App Store.imagestack", (1280, 768), (1,))
imageset(BRAND_ASSETS / "Top Shelf Image.imageset", (1920, 720), shelf, (1, 2))
imageset(BRAND_ASSETS / "Top Shelf Image Wide.imageset", (2320, 720), shelf, (1, 2))
# The mark for the app's own screens (the shell's header).
imageset(CATALOG / "Mark.imageset", (160, 160), lambda size: mark.resize(size, Image.LANCZOS), (1, 2))
print("Wrote", CATALOG.relative_to(ROOT))
