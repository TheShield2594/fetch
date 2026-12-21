#!/usr/bin/env python3
"""Writes the alternate Apple TV app icons (Settings › App icon) from the primary one.

Each style is the primary icon with its back layer recoloured to the Android TV launcher icon of
the same name (app/src/main/res/mipmap-*/ic_launcher_<style>.png): the white mark in front stays.
The back layer is a diagonal gradient, so each pixel keeps its place between the gradient's
lightest and darkest red and takes the same place between the style's two colours.

Run from the repository root after changing the primary icon:  python3 tvos/scripts/make_app_icons.py
"""
import json
import shutil
from pathlib import Path

from PIL import Image

ASSETS = Path("tvos/Fetch/Assets.xcassets")
PRIMARY = ASSETS / "App Icon & Top Shelf Image.brandassets"
STACKS = {"App Icon.imagestack": "400x240", "App Icon - App Store.imagestack": "1280x768"}

# Light (top left) and dark (bottom right) ends, read off the Android launcher icons.
STYLES = {
    "arctic_blue": ((125, 203, 252), (72, 143, 242)),
    "emerald": ((68, 205, 151), (25, 152, 117)),
    "copper": ((213, 129, 79), (182, 90, 57)),
    "graphite": ((154, 160, 170), (97, 103, 114)),
}


def asset_name(style: str) -> str:
    """The icon's name in the asset catalog: what setAlternateIconName is given."""
    return "AppIcon-" + style.replace("_", "-")


def recolour(source: Path, target: Path, light, dark) -> None:
    image = Image.open(source).convert("RGBA")
    pixels = image.load()
    width, height = image.size
    reds = [pixels[x, y][0] for y in range(height) for x in range(width)]
    low, high = min(reds), max(reds)
    span = max(high - low, 1)
    for y in range(height):
        for x in range(width):
            red, _, _, alpha = pixels[x, y]
            t = (red - low) / span
            pixels[x, y] = tuple(round(d + (l - d) * t) for l, d in zip(light, dark)) + (alpha,)
    image.save(target, optimize=True)


def write_preview(name: str, stack: Path) -> None:
    """A flat copy of the icon, for the picker to show: a brand asset can't be drawn by name."""
    folder = ASSETS / f"{name}.imageset"
    if folder.exists():
        shutil.rmtree(folder)
    folder.mkdir()
    layer = lambda part: Image.open(stack / f"{part}.imagestacklayer" / "Content.imageset" / "Content@2x.png").convert("RGBA")
    Image.alpha_composite(layer("Back"), layer("Front")).save(folder / "Preview@2x.png", optimize=True)
    write_json(folder / "Contents.json", {
        "images": [{"filename": "Preview@2x.png", "idiom": "tv", "scale": "2x"}],
        "info": {"author": "xcode", "version": 1},
    })


def write_json(path: Path, value) -> None:
    path.write_text(json.dumps(value, indent=2) + "\n")


def main() -> None:
    write_preview("IconPreview-original", PRIMARY / "App Icon.imagestack")
    for style, (light, dark) in STYLES.items():
        brand = ASSETS / f"{asset_name(style)}.brandassets"
        if brand.exists():
            shutil.rmtree(brand)
        brand.mkdir()
        assets = []
        for stack, size in STACKS.items():
            shutil.copytree(PRIMARY / stack, brand / stack)
            back = brand / stack / "Back.imagestacklayer" / "Content.imageset"
            for png in back.glob("*.png"):
                recolour(PRIMARY / stack / "Back.imagestacklayer" / "Content.imageset" / png.name, png, light, dark)
            assets.append({"filename": stack, "idiom": "tv", "role": "primary-app-icon", "size": size})
        write_json(brand / "Contents.json", {"assets": assets, "info": {"author": "xcode", "version": 1}})
        write_preview(f"IconPreview-{style.replace('_', '-')}", brand / "App Icon.imagestack")


if __name__ == "__main__":
    main()
