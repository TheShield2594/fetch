# Landing page images

Everything here is served at `/landing/` by the signed-out front page
(`src/pages/LandingPage.tsx`). Every image ships as AVIF plus a WebP
fallback, at the exact size below. The page reserves that box, so a
replacement that keeps the size can't shift the layout.

## room-evening (placeholder: replace it)

- Files: `room-evening.avif`, `room-evening.webp`
- Size: 1600×900. Keep the AVIF under about 120 kB.
- Where: behind the first row only (the big FETCH and the sign-in tiles).
  It is cropped with `object-position: 70% 40%`, and the bottom half fades to
  the page's `#0a0a0b`, so keep the TV right of centre and the lower third dark.

Prompt:

> A dark living room in the evening, seen wide from behind a sofa. The only
> light comes from a TV on the right-hand wall, a soft warm glow spilling
> across the sofa back, a rug and a low table. The rest of the room falls
> off to near-black. No people's faces, no visible logos or brand names, no
> readable text on the screen. Muted, filmic, slightly grainy. Nothing red
> except, at most, a small spot of red light on the TV screen itself.

Convert with ffmpeg and ImageMagick:

```bash
ffmpeg -i room.png -frames:v 1 -c:v libaom-av1 -still-picture 1 -crf 30 -pix_fmt yuv420p room-evening.avif
```

```bash
convert room.png -resize 1600x900^ -gravity center -extent 1600x900 -quality 80 room-evening.webp
```

## The others (from `docs/screenshots/`)

- `home`: 1280×720, all of `home.png`.
- `detail`: 1080×315, the episode row of `detail.png`. It is cropped to leave
  out the button that counts sources, which the public page must not show.
- `pick`: 440×248, a slice of `home.png`'s backdrop, used for the four
  copies in the Press Play row.
