#!/usr/bin/env python3
"""Write the web panel's avatar sizes from the app's 512px avatars.

The website draws an avatar at most 100px across, so it ships two sizes:
64px (1x for the rail, Settings and the picker) and 128px (2x, and the
"Who's watching?" circles).

    python3 scripts/avatars/web_sizes.py app/src/main/assets/avatars web/apps/web/public/avatars
"""
import sys
from pathlib import Path

from PIL import Image

SIZES = (64, 128)


def main(src: str, dest: str) -> None:
    sources = sorted(Path(src).glob("*.webp"))
    if not sources:
        sys.exit(f"no .webp avatars in {src}")
    for size in SIZES:
        out = Path(dest) / str(size)
        out.mkdir(parents=True, exist_ok=True)
        for path in sources:
            image = Image.open(path).convert("RGBA").resize((size, size), Image.LANCZOS)
            image.save(out / path.name, "WEBP", quality=88, method=6)
    print(f"{len(sources)} avatars at {', '.join(f'{s}px' for s in SIZES)} in {dest}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
