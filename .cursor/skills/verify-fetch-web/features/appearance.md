# Appearance

Settings › Appearance changes how the website looks. The theme is saved to the
profile, so it follows the person to another browser; text size, higher
contrast, reduce motion, the week's first day and the language are kept in this
browser only. Every choice applies at once, without a Save.

## Sub-features

- `theme` radiogroup `Theme`: `Fetch` (default), `Light`, `Glass`, `Midnight Cinema`, `Matinee`, `Match system`, drawn as cards (the radios are visually hidden; the card is the `<label>`). Sets `<html data-theme="<id>">` (`midnight` for Midnight Cinema), `localStorage fetch:theme`, and the profile's `webTheme` (`PATCH /profiles/<id>`).
- `theme-follows` a second browser signed in to the same profile gets the theme from `webTheme`.
- `text-size` group `Text size`, `aria-pressed` buttons `Default` / `Large` / `Larger`: `<html data-text-size="large|larger">` (absent for Default), root font 16px → 20px at Larger; `fetch:text-size`.
- `contrast` combobox `Higher contrast` (`Off` / `On` / `Match system`): `<html data-contrast="more">` when on; `fetch:contrast`.
- `motion` combobox `Reduce motion` (`Match system` / `On` / `Off`): `<html data-motion="reduce|full">`, absent for Match system; `fetch:motion`.
- `week-start` combobox `Week starts on` (`Locale default` / `Sunday` / `Monday` / `Saturday`): `fetch_week_start`, read by the Calendar.
- `language` combobox `Language` (`Match browser`, `English`: the only catalogue shipped): `fetch:ui-language`, `<html lang>`.
- `install` "Install the app" / `Install Fetch`: the browser's install prompt. Not driven.

## How to get to it (user POV)

- Settings › `Appearance` (`/settings?section=appearance`), first under "This profile". The theme is also in the profile menu as a row of dots.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (Default). `node $F/scripts/web.cjs <RUN> run $F/journeys/appearance.cjs`.

- **Theme.** In region `Appearance`, click the `Midnight Cinema` card (`label` that has radio `Midnight Cinema`) → radio checked, `data-theme="midnight"`, `GET /profiles` Default `webTheme` `"midnight"`.
- **Per-browser settings.** `Text size` › `Larger` (pressed, `data-text-size="larger"`, root font larger); `Higher contrast` `On` → `data-contrast="more"`; `Reduce motion` `On` → `data-motion="reduce"`; `Week starts on` `Monday` → `fetch_week_start = "monday"`; `Language` `English` → `fetch:ui-language = "en"`, `lang="en"`.
- **Reload.** Everything still applied; `Week starts on` shows `monday`.
- **Another browser.** A new, empty context signs in on `/signin` and picks `Default`: `data-theme="midnight"` from the profile, none of the per-browser attributes, root font 16px.
- **Back.** The same controls to `Fetch`, `Default`, `Off`, `Match system`, `Locale default`, `Match browser`: `data-theme="fetch"`, the other attributes gone, `webTheme` `"fetch"`.
- **Proof.** `01-theme-midnight`, `02-all-set`, `03-second-browser`, `04-defaults`, plus the attribute, storage and API reads in the journal.

## Gotchas

- `check()` on a theme radio times out: it is `sr-only` under its card. Click the card's `<label>`, as a person does.
- A browser context with only the session cookies is signed out: the website also keeps `fetch_session_id` / `fetch_profile_id` in localStorage. The second browser signs in properly (one more `/auth/login`, under the 10-a-minute limit) and picks `Default` in "Who's watching?".
- A fresh profile's `webTheme` is `null` (never picked); after the journey's "back to Fetch" it is `"fetch"`, so the `finally` patches it back to exactly what it was.
- The journey's own browser context isn't saved (only `signin` saves state), so the per-browser choices don't leak into later journeys.
- The Calendar's week layout needs titles (TMDB) to show anything, so the week-start effect is checked as stored, not as drawn.
