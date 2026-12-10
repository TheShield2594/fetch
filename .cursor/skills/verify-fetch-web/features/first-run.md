# First-run setup

On an install with no accounts, the website opens a setup wizard instead of the
sign-in form: the operator pastes `API_TOKEN` to create the admin account, names
the first profile, and can skip TMDB, history import and TV sign-in, ending on
the Shelf signed in.

## Sub-features

- `setup-admin` creates the admin account from `API_TOKEN`, username and password.
- `setup-profile` renames the install's first profile and sets its picture and colour.
- `setup-skip-tmdb` skips the TMDB key after a "Without a key" warning.
- `setup-skip-history` continues with no history source chosen.
- `setup-skip-tv` skips signing in a TV.
- `setup-finish` lands on the Shelf as the new profile.
- `setup-finish-later` ("Finish later") closes the wizard early; the Shelf offers a card to resume (not in the journey).

## How to get to it (user POV)

- Open the website's `/` (or `/signin`) on an install where no account exists.
- Resume a half-finished wizard: reload mid-wizard in the same browser, or the Shelf's resume card after "Finish later".

## Driving it with web.cjs

Preconditions:

- A run from `fetchctl up` **without** `seed`; doctor prints `setupRequired":true`.
- Run with `--fresh`: `node $F/scripts/web.cjs <RUN> run $F/journeys/first-run.cjs --fresh`.

- **Admin step.** Open `/signin`. Heading `Create the admin account` is shown. Fill textboxes `API token` (the run's `API_TOKEN`), `Username`, `Password` (exact), `Confirm password`; click `Create account`.
- **Profile step.** Heading `Who's watching?`. Fill `Your name` = `Verifier`; in group `Picture` click `Fox`; in group `Colour` click `Ocean`; click `Continue`.
- **TMDB step.** Heading `Artwork and search`. Click `Skip for now`; an alert lists what is lost; click `Go on without artwork`.
- **History step.** Heading `Bring your history`. Click `Continue`.
- **TV step.** Heading `Have a Fetch TV? Sign it in`. Click `Skip, I'll do it later` (curly apostrophe: match `/^Skip, I.ll do it later$/`).
- **Finish.** Heading `You're all set`; click `Open my shelf`. Heading `Shelf` and button `Profile menu, Verifier` are visible.
- **Proof.** `01-admin-step`, `02-profile-step`, `03-all-set`, `04-shelf`, plus API checks in the journal: `/auth/status` → `setupRequired: false`; `/auth/accounts` has `verify` with `isAdmin: true`; `/profiles` has `Verifier` with `avatarId: "fetch:fox"`.

## Gotchas

- Only works once per run: after the admin exists the wizard never shows the admin step again. Start a new `fetchctl up` to repeat it.
- `Password` must be matched with `exact: true`, or it also matches `Confirm password` and the `Show password` button.
- The URL stays `/signin` for the whole wizard; assert on the level-1 heading, not the URL.
- The profile step renames the existing `Default` profile rather than creating one; the stored profile id is unchanged.
- The TV step's code field needs a code from a real TV (or the desktop app); the journey only covers skipping it.
