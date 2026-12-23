#!/usr/bin/env python3
"""Cut a 3x2 sheet of white-on-black avatars into one transparent PNG each.

The drawings have two values, so the brightness of a pixel is its opacity: the
white stays, and the black (the background and every gap) becomes see-through.
Names go left to right, top row first; use "-" to skip one.

    python3 scripts/avatars/cut_sheet.py sheet.png <cut-out dir> fox cat dog panda koala tiger

See docs/avatars.md for how the sheets are made.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

COLUMNS, ROWS = 3, 2
# Brightness below LOW is background noise, and above HIGH is solid white.
LOW, HIGH = 48, 208


def gaps(ink: np.ndarray, parts: int) -> list[int]:
    """Where to split a run of `ink` into `parts`: the middle of the empty stretch nearest each even split."""
    cuts = [0]
    for i in range(1, parts):
        even = i * len(ink) // parts
        empty = np.flatnonzero(ink == 0)
        start = end = int(empty[np.abs(empty - even).argmin()])
        if abs(start - even) > len(ink) // parts // 4:
            sys.exit("no clear gap between the drawings; redo the sheet with wider gaps")
        while start > 0 and ink[start - 1] == 0:
            start -= 1
        while end < len(ink) - 1 and ink[end + 1] == 0:
            end += 1
        cuts.append((start + end) // 2)
    return [*cuts, len(ink)]


def main() -> None:
    """Write the named cells of the sheet into the output folder."""
    names = sys.argv[3:]
    if len(names) != COLUMNS * ROWS:
        sys.exit(__doc__)
    sheet = Image.open(sys.argv[1]).convert("RGBA")
    sheet = Image.alpha_composite(Image.new("RGBA", sheet.size, "black"), sheet).convert("L")
    out = Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    alpha = ((np.asarray(sheet, dtype=float) - LOW) / (HIGH - LOW)).clip(0, 1) * 255
    rows = gaps(alpha.max(axis=1), ROWS)
    for row in range(ROWS):
        band = alpha[rows[row] : rows[row + 1]]
        columns = gaps(band.max(axis=0), COLUMNS)
        for column in range(COLUMNS):
            name = names[row * COLUMNS + column]
            if name == "-":
                continue
            cell = band[:, columns[column] : columns[column + 1]].astype("uint8")
            picture = Image.new("RGBA", (cell.shape[1], cell.shape[0]), "white")
            picture.putalpha(Image.fromarray(cell))
            picture.save(out / f"{name}.png")


if __name__ == "__main__":
    main()
