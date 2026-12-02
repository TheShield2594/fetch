# Phase 6 — web verification

Accepted at **31/40** with no P0 or P1 findings open and zero detector findings. The brief's bar was
34/40; the owner accepted 31 with the remaining findings filed as issues to take one at a time.

## Method

- Impeccable critique (Nielsen's ten heuristics, 0–4 each) run by a fresh, independent reviewer each
  round against a production build with a stub API, at 1440×900 and 390×844 (touch, coarse pointer).
- Impeccable detector on Shelf, Discover, the detail panel, Settings, Stats and `/pair` at both widths.
- Surfaces: Shelf, Discover, detail panel, Settings, Stats, Pair a TV.

## Scores by round

| Round | Score | P0/P1 open after review | New ground the reviewer covered |
|---|---|---|---|
| 1 | 25 | 4 P1 | — |
| 2 | 28 | 1 P1 | — |
| 3 | 28 | 3 P1 | Touch targets, Trakt disconnect |
| 4 | 29 | 1 P1 | Profile menu by keyboard |
| 5 | 31 | none | — |
| 6 | 31 | 2 P1 | Every Settings section, Remove key |
| 7 | 31 | 1 P1 | Settings menu height on desktop |
| 8 | 29 | none | Forced server errors |

Every P0/P1 a round found was fixed before the next. The score plateaued because each reviewer
starts fresh and goes further than the last.

Detector: **0 findings** on all twelve surface/width pairs from round 4 on.

## Before and after

Left is `main` before Phase 6, right is this branch. Same stub data on both.

| Surface | 1440 | 390 |
|---|---|---|
| Shelf | [shelf-1440.png](shelf-1440.png) | [shelf-390.png](shelf-390.png) |
| Discover | [discover-1440.png](discover-1440.png) | [discover-390.png](discover-390.png) |
| Detail panel | [detail-1440.png](detail-1440.png) | [detail-390.png](detail-390.png) |
| Settings | [settings-1440.png](settings-1440.png) | [settings-390.png](settings-390.png) |
| Stats | [stats-1440.png](stats-1440.png) | [stats-390.png](stats-390.png) |
| Pair a TV | [pair-1440.png](pair-1440.png) | [pair-390.png](pair-390.png) |

## Left for later

Filed as issues #1205–#1218: half-star touch targets, Stats month bar width, Shelf naming, palette
matching of library titles, Undo on an unnamed mark, toasts over the Shelf filters, the poster badge,
tracker sync wording, an option to skip the date prompt, Sign out confirm, Settings length, profile
menu semantics, the password hint, and six new lint warnings.
