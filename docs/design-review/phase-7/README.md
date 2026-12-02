# Phase 7 — TV and desktop

## What changed

**One brand (`:shared`)**
- `BrandPalette`: neutrals, text, status, each theme's accent and ground, and other services' marks. The
  TV's primitives and themes and the desktop's palette all read it; the desktop has no `Color(0x…)`
  literals left in its main source.
- `TypeScale`: the TV's "title card" scale in Material's fifteen roles. The desktop uses it instead of
  stock M3 with an ExtraBold display.
- `FocusSpec`: controls grow to 1.05 with a 3dp ring (4.5dp with Increase contrast); cards keep 1.08.
- `Wordmark` + `DotMatrix`: the TV draws FETCH from the same dots as the desktop and the web; the rail
  wordmark is 18dp.
- `PROFILE_AVATAR_COLORS`: muted shades that carry a white initial at 5:1 or better, none of them the
  accent. Profiles saved with the old bright colours take their new shade on every client.
- One icon family in the TV rail (Material filled, as the desktop's).

**10-foot craft (TV)**
- Detail page: Play, Add to Watchlist and More. Sources, Mark watched, Trailer and Shuffle are in More.
  The desktop detail page has the same three.
- Row headers read "Popular films"; the source ("from Cinemeta") shows while a row has focus, on TV and
  on desktop.
- "Hold to manage profile" shows on the first three visits to the picker.
- Kids badge: 14sp, neutral rather than Info blue.

**Signature**
- Fetching: the FETCH dots carry a band of light while addons answer and come apart as the best stream
  arrives (`docs/screenshots/fetching-searching.png`, `fetching.png`).
- Switching profile shows the same dots over the profile's colour instead of a generic spinner.
- The dog is on every empty state, and otherwise only the logo.
- All new motion holds still with reduced motion.

**Copy**
- Kids' PIN lockout: "That's a few too many tries. Take a break and try again in 2 minutes." on TV and
  desktop.

**Desktop parity**
- The window is pulled back on screen when its saved place would run off it, and centred when there is
  none (a 1280×720 window saved at 48,48 lost its bottom 48px).
- First run asks for focus again when the window gains it.
- A failed Home row no longer prints its raw error.

## Screenshots

TV (README harness, `FETCH_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest --tests '*ReadmeScreenshots*'`):
`docs/screenshots/` — first-run, home, sidebar, detail, fetching-searching, fetching, sources.

Desktop (Xvfb 1280×720, openbox): [first run](desktop/01-first-run.png),
[profile picker](desktop/02-profiles.png), [Home with keyboard focus](desktop/03-home.png),
[detail](desktop/04-detail.png), [detail More](desktop/04b-detail-more.png),
[Search](desktop/06-search.png), [Settings](desktop/08-settings.png).

## Not done here

Filed as issues: the travelling focus ring on TV, "addon" in everyday TV strings, a desktop
keyboard-only run of Fetching and the player overlay (they need a stream source the test environment
doesn't have), and a Nielsen critique of the TV and desktop.
