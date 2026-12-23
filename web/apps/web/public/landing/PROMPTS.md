# Landing page images

Everything here is served at `/landing/` by the signed-out front page
(`src/pages/LandingPage.tsx`). The page reserves each file's box at the exact
size below, so a replacement at that size can't shift the layout.

The evening room, kids' corner, remote loop and midnight room were made with
Higgsfield from the prompts below: GPT Image 2.6 at max quality for the stills
(the evening room first, then the evening room as the reference for every other
shot, so it is one room), and Cinema Studio Video 3.0 at 1080p for the loop,
with the remote still as both its first and last frame. To remake one, keep the
name and the size. The hero also ships at 3200×1800 (`room-evening-2x`) for
high-density screens.

## One brief for all of them

- The same dark living room, across one evening.
- The only light comes from the TV.
- Fetch red (#DC2B33) only where something is on the screen.
- No people's faces. Hands are fine.
- No visible logos or brand names other than Fetch, and no readable text.
- Muted, filmic, slightly grainy. Shot like a still from a quiet film, not an ad.

## room-evening (hero)

- Files: `room-evening.avif`, `room-evening.webp`, and the `-2x` pair
- Size: 1600×900. Keep the AVIF under about 120 kB: it is the first thing on
  the page.
- Where: behind the first row (the big FETCH and the sign-in tiles). Cropped
  with `object-position: 70% 40%`, and the bottom half fades to the page's
  `#0a0a0b`, so keep the TV right of centre and the lower third dark.

> A dark living room in the evening, seen wide from behind a sofa. The only
> light comes from a TV on the right-hand wall, a soft warm glow spilling
> across the sofa back, a rug and a low table. The rest of the room falls off
> to near-black. A small spot of red light on the TV screen itself; nothing
> else red. No faces, no logos, no readable text.

The prompt gives a sunset on the screen. `scripts/make-hero-tv.py` then puts
Fetch's Home (`docs/screenshots/home.png`) there and writes all four files, with
the clock and finish time painted out because the page's evening hasn't reached
them yet. Run it again whenever `home.png` changes.

## kids-corner

- Files: `kids-corner.avif`, `kids-corner.webp`
- Size: 960×720 (4:3). Under about 80 kB.
- Where: the first tile of the "6:30 PM Kids first" row, beside the profiles.

> The corner of the same living room at early evening, a little more light
> left in the window. A beanbag, a blanket and a few soft toys on the rug,
> lit from the side by the TV's glow. Nobody in frame. The TV is just out of
> shot; its light is warm, with a faint red cast on the nearest toy.

## remote-loop (the one thing that loops)

- Files: `remote-loop.webm` (VP9) and `remote-loop.mp4` (H.264), plus the
  poster frame `remote-loop-poster.avif` / `remote-loop-poster.webp`.
- Size: 1280×720 (the poster 960×540), 4 to 6 seconds, a seamless loop, no
  audio track. Both video files together under 1.5 MB.
- Where: the "8:00 PM Press Play" row, beside the four copies. It plays muted
  and inline only while on screen; with reduced motion only the poster shows.

> Close-up of a hand on the arm of the sofa, holding a TV remote, thumb
> pressing the centre button once, then resting. Shallow depth of field; the
> TV out of focus in the background, its screen a soft red glow. Only the TV
> lights the hand. The first and last frames match so it loops cleanly.

Encode from a master (`remote.mov`):

```bash
ffmpeg -i remote.mov -an -vf scale=1280:720 -c:v libvpx-vp9 -b:v 0 -crf 36 -row-mt 1 remote-loop.webm
```

```bash
ffmpeg -i remote.mov -an -vf scale=1280:720 -c:v libx264 -crf 25 -preset slow -movflags +faststart remote-loop.mp4
```

```bash
ffmpeg -i remote.mov -frames:v 1 -vf scale=960:540 remote-poster.png
```

## room-midnight (the ending)

- Files: `room-midnight.avif`, `room-midnight.webp`
- Size: 1600×900. Under about 100 kB.
- Where: behind the last row, "Your history lives on your own server". It fades
  into the page at the top and bottom, so keep the middle band readable.

> The same living room at midnight, from the same angle as the evening shot.
> The TV is off: a dark rectangle on the wall. A little cold light from the
> window is all there is; the sofa and table are shapes. Calm and empty. No
> red anywhere.

## Converting a still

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
- `pick`: 880×496, shown at 440×248. The still used for S2 E5, from
  `app/src/test/resources/sample-stills/the-long-field-5.jpg`. The Press Play
  row draws it as a dot mosaic for its four copies and resolves the winner
  into it, so it has to be a picture with detail in it.
- `/og.png` (in `public/`): 1200×630, the share card. Built from `home.png`
  and the wordmark by `scripts/make-og-image.mjs`.

The pictures in these are stills from Blender's open films, which ask for a
credit: the page's footer links to `docs/third-party/film-stills.md`.
