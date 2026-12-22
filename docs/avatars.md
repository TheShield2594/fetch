# Bundled profile avatars

The 40 avatars in `app/src/main/assets/avatars/` (resized to 64 and 128px
in `web/apps/web/public/avatars/` for the web panel) are original artwork made for
Fetch with [Higgsfield](https://higgsfield.ai). Their ids, names, categories and
background colours are listed in `BundledAvatars.kt` and `builtinAvatars.ts`.

They are drawn in the style of the Fetch mark: flat white shapes with the
features cut out, and a play button somewhere in each one, as the mark's ear is.

Each file is a 512x512 transparent WebP, and white is its only colour. The apps
draw it on the avatar's background colour (or the profile's own colour) and clip
it to a circle, so the subject sits inside that circle with some room around it.
A background has to be dark enough for white to show: 3:1 or better, which
`builtinAvatars.test.ts` checks.

## Adding or replacing one

1. **Draw** a sheet of six with the GPT Image 2.6 model on Higgsfield, 3:2, 2k,
   high quality, opaque background. Give it two finished sheets as
   `image_references` so the new ones match: Higgsfield jobs
   `a4805919-9827-4cff-bc16-a3fe4049399b` and
   `d5b8eabf-a97a-4f40-8aeb-1686a91df33a`. The prompt we used:

   > Continue the avatar icon family in the reference images with 6 new icons by
   > the same designer, matching drawing style, weight, roundness, simple round
   > eyes and black gaps exactly. A 3 by 2 grid with wide even gaps, no grid
   > lines. Top row: *...*. Bottom row: *...*. Each icon has exactly one part
   > shaped as a rounded play-button triangle pointing right: *the fox's nose,
   > ...*. Solid pure white shapes on a pure #000000 background, two values only,
   > no greys, gradients or shading. Friendly and characterful, readable at 40
   > pixels. Every icon complete, not touching the others, centred in its cell,
   > equal visual weight. No text, no circles or frames behind icons.

   Fewer details read better: the first basketball, cactus and guitar were redone
   for being too busy.
2. **Cut** the sheet up, naming the drawings left to right, top row first, by the
   part of their id after `fetch:`. `-` skips one.

   ```bash
   python3 scripts/avatars/cut_sheet.py sheet.png <cut-out folder> fox cat dog panda koala tiger
   ```
3. **Size and export** to the app's assets, copy those to the desktop app, then
   write the web panel's sizes. The scripts need NumPy and Pillow
   (`python3 -m pip install numpy pillow`).

   ```bash
   python3 scripts/avatars/prepare_avatars.py <cut-out folder> app/src/main/assets/avatars
   cp app/src/main/assets/avatars/*.webp desktop/src/main/resources/avatars/
   python3 scripts/avatars/web_sizes.py app/src/main/assets/avatars web/apps/web/public/avatars
   ```

A new avatar also needs an entry in the TV's `BundledAvatars.kt`, the desktop's
`ProfileSetup.kt` and the web's `builtinAvatars.ts`, and an `avatar_name_<id>`
string.
