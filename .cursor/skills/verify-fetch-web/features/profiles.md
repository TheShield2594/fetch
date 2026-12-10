# Profiles

An account holds several profiles, each with its own history, lists and stats.
From Settings › Profiles a user adds a profile (optionally with a PIN or as a
kids profile), switches between profiles (entering the PIN for a protected
one), and deletes a profile with everything it owns.

## Sub-features

- `profiles-add` adds a named profile with a picture and colour.
- `profiles-pin` sets a 4–8 digit PIN at creation (typed twice; a mismatch shows an alert).
- `profiles-switch` switches profile from the `Switch profile` dialog.
- `profiles-pin-prompt` asks for a protected profile's PIN; a wrong one shows `Incorrect PIN.`.
- `profiles-delete` deletes a profile after its PIN and a confirmation.
- `profiles-kids` makes a kids profile (switch `Kids profile …`; not in the journey).
- `profiles-lock` locks PIN profiles on this browser after inactivity (combobox; not in the journey).

## How to get to it (user POV)

- Settings sidebar `Your account` → `Profiles` (`/settings?section=profile`): `Add profile`, `Switch profile`, `Edit <name>`.
- Sidebar `Profile menu, <name>` → dialog `Profile` → `Switch profile`.
- After sign-in, the `Who's watching?` picker (also offers `Add profile`).
- `/profiles` redirects to `/settings?section=profile`.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done, signed in as `Default`. `node $F/scripts/web.cjs <RUN> run $F/journeys/profiles.cjs`.

- **Add.** In region `Profiles` click `Add profile`; fill `Profile name` = `Verify <suffix>`; in group `Colour` click `Emerald`; fill textboxes `PIN` (exact) and `Type the PIN again` = `2468`; click `Create` (exact). Heading level 3 `<name> is ready` with `Stay as Default` / `Switch to <name>`; button `Edit <name>` is listed. API `/profiles` has it with `hasPin: true`.
- **Switch, wrong PIN.** Click `Stay as Default`, then `Switch profile`; in dialog `Switch profile` click `<name>, PIN protected`. Heading `Enter PIN for <name>`. Fill `PIN` = `9999`, Enter: alert `Incorrect PIN.`.
- **Switch, right PIN.** Fill `PIN` = `2468`, click `Unlock`. Sidebar button `Profile menu, <name>`; Settings › Profiles reads `You're watching as <name>`.
- **Switch back.** `Switch profile` → `Default, …` (no PIN). Sidebar shows `Profile menu, Default`.
- **Delete.** Click `Edit <name>`; in dialog `Edit <name>` fill `<name>'s PIN` = `2468`; click `Delete <name>…`; in alertdialog `Delete <name>?` click `Delete permanently`. `Edit <name>` is gone; API `/profiles` no longer has it.
- **Proof.** `01-profile-created`, `02-wrong-pin`, `03-switched-to-new-profile`, `04-profile-deleted`, plus the API reads in the journal.

## Gotchas

- `PIN` must be matched with `exact: true`; the create form also has `Type the PIN again`, and the edit dialog has `<name>'s PIN`.
- `Create` stays enabled with a mismatched second PIN and shows an alert instead of creating; fill both.
- The `Switch profile` dialog fills its list after opening; wait for the named button rather than counting buttons.
- Wrong PINs count towards a per-profile lockout (`429` after repeated failures); one wrong try per run is fine.
- A PIN-protected profile's edit dialog changes nothing until its PIN is typed; `Delete <name>…` needs it too.
- Deleting the profile you are currently using is a different path (not covered): switch away first, as the journey does.
