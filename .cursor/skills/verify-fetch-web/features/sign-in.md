# Sign in and out

A returning user signs in with username and password, picks the profile that is
watching, stays signed in across reloads, and signs out from the profile menu.

## Sub-features

- `signin-wrong` shows an error and stays signed out on a wrong password.
- `signin-ok` signs in with the right password.
- `signin-picker` asks "Who's watching?" and enters the chosen profile.
- `signin-persist` keeps the session across a reload (HttpOnly session cookie).
- `signout` signs out after an inline confirmation; app routes then show the sign-in page.

## How to get to it (user POV)

- Open `/signin` (any app route redirects there when signed out).
- Sign out: sidebar button `Profile menu, <profile>` → dialog `Profile` → `Sign out` → `Sign out` in group `Sign out?`.

## Driving it with web.cjs

Preconditions:

- Seeded run (`fetchctl seed`). Run with `--fresh`: `node $F/scripts/web.cjs <RUN> run $F/journeys/sign-in.cjs --fresh`.

- **Wrong password.** On `/signin` fill `Username` = `verify`, `Password` (exact) = `not-the-password`, click `Sign in` (exact). An `alert` reads `Incorrect username or password`; no `Primary` navigation exists.
- **Right password.** Fill `Password` = `verify-pass-123`, click `Sign in`. Heading `Who's watching?` with buttons `Default` and `Add profile`.
- **Pick profile.** Click `Default`. Heading `Shelf`; navigation `Primary` visible.
- **Persist.** Reload; heading `Shelf` still visible.
- **Sign out.** Click `Profile menu, Default`; in dialog `Profile` click `Sign out`; in group `Sign out?` click `Sign out`. The `Sign in` button returns.
- **Proof.** `01-wrong-password`, `02-profile-picker`, `03-shelf`, `04-signed-out` (taken at `/lists` after sign-out: sign-in page, no shell).

## Gotchas

- Wrong passwords count towards a lockout (`429` after repeated failures from one address); don't loop this journey many times on one run.
- Signing out ends only this browser's session; the session `web.cjs signin` saved for other journeys is a different session and stays valid.
- With two or more profiles, the picker lists all of them; set `FETCH_VERIFY_PROFILE=<name>` for `web.cjs signin` to pick another.
