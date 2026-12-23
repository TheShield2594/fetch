"""Puts Fetch's Home (docs/screenshots/home.png) on the TV in the welcome
page's evening room, and writes the 1600 and 3200 pixel files.

    python3 scripts/make-hero-tv.py

Needs NumPy, Pillow, and ffmpeg with libaom. It covers the whole screen each
time, so run it again whenever home.png changes.
"""

import subprocess
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

WEB = Path(__file__).resolve().parent.parent
LANDING = WEB / "public/landing"
HOME = WEB / "../../../docs/screenshots/home.png"

# The screen's corners in room-evening-2x: top left, top right, bottom right, bottom left.
SCREEN = [(1949, 376), (2939, 348), (2939, 884), (1949, 868)]
# The room's TV is a little wider than 16:9, so the bottom of Home is cut to match.
HOME_HEIGHT = 1000
# The clock and "done by" say 9:47 PM, and this picture is above the page's 6:30 PM row.
TIMES = [(1695, 44, 1840, 92), (445, 296, 706, 336)]
# A screen across a dark room, a touch warm, and dim enough for the big FETCH to read on top of it.
LIGHT = np.array([0.52, 0.47, 0.42])


def without_times(home):
    """Fills each box by blending from the row above it to the row below."""
    pixels = np.asarray(home, dtype=float).copy()
    for left, top, right, bottom in TIMES:
        above, below = pixels[top - 1, left:right], pixels[bottom, left:right]
        for y in range(top, bottom):
            t = (y - top) / (bottom - top)
            pixels[y, left:right] = above * (1 - t) + below * t
    return Image.fromarray(pixels.astype("uint8"))


def perspective(corners, width, height):
    """PIL's coefficients for drawing a width x height picture into `corners`."""
    rows, values = [], []
    for (x, y), (u, v) in zip(corners, [(0, 0), (width, 0), (width, height), (0, height)]):
        rows += [[x, y, 1, 0, 0, 0, -u * x, -u * y], [0, 0, 0, x, y, 1, -v * x, -v * y]]
        values += [u, v]
    return np.linalg.solve(np.array(rows, dtype=float), np.array(values, dtype=float))


room = Image.open(LANDING / "room-evening-2x.webp").convert("RGB")
home = without_times(Image.open(HOME).convert("RGB")).crop((0, 0, 1920, HOME_HEIGHT))
home = Image.fromarray((np.asarray(home) * LIGHT).astype("uint8")).filter(ImageFilter.GaussianBlur(0.8))
screen = home.transform(room.size, Image.Transform.PERSPECTIVE, perspective(SCREEN, *home.size), Image.Resampling.BICUBIC)

mask = Image.new("L", (room.width * 2, room.height * 2))
ImageDraw.Draw(mask).polygon([(x * 2, y * 2) for x, y in SCREEN], fill=255)
room.paste(screen, mask=mask.resize(room.size, Image.Resampling.LANCZOS))

with tempfile.TemporaryDirectory() as tmp:
    for name, width in (("room-evening", 1600), ("room-evening-2x", 3200)):
        picture = room.resize((width, width * 9 // 16), Image.Resampling.LANCZOS)
        picture.save(LANDING / f"{name}.webp", quality=80, method=6)
        png = f"{tmp}/{name}.png"
        picture.save(png)
        subprocess.run(
            ["ffmpeg", "-loglevel", "error", "-y", "-i", png, "-frames:v", "1", "-c:v", "libaom-av1",
             "-still-picture", "1", "-crf", "30", "-pix_fmt", "yuv420p", str(LANDING / f"{name}.avif")],
            check=True,
        )
