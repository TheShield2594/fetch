# Kids profile no-PIN warning

When an account has a kids profile and a grown-up profile without a PIN,
Settings › Profiles warns that the kid can switch into the grown-up profile on
the website, and offers a button per unprotected profile to set its PIN. Once
the PIN is set the warning goes, and switching from the kids profile to the
grown-up one asks for the PIN.

## Sub-features

- `nopin-warning` the paragraph `A kids profile can switch into <name> on this website, because it has no PIN.` with `Set a PIN for <name>`.
- `nopin-set` the button opens dialog `Edit <name>` at its `PIN` region; `Set a PIN` → `PIN` + `PIN, again` → `Save PIN`.
- `nopin-cleared` with the PIN stored, the warning and its button are gone.
- `nopin-picker` the next page load shows `Who's watching?` with `<name>, PIN protected`.
- `nopin-kid-blocked` from the kids profile, `Switch profile` → `<name>, PIN protected` shows `Enter PIN for <name>` and stays on the kid until `Unlock`.
- `pin-remove` `Edit <name>` → `PIN` region → `Remove PIN` → `Current PIN` → `Remove PIN` (used to restore the baseline).

## How to get to it (user POV)

- Settings › Profiles (`/settings?section=profile`) as a grown-up, once a kids profile exists.
- A kids profile reaches the switch through the `Switch profile` button on any "Ask a grown-up" gate (`/settings`, `/tv`, `/pair`) or the profile menu.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done, as `Default` with no PIN. `node $F/scripts/web.cjs <RUN> run $F/journeys/kids-no-pin-warning.cjs`.
- A kids profile `Kid <suffix>`, made with `api("POST", "/profiles", { name, parental: { isKidsProfile: true } })` (the UI path is `kids-profiles.md`).

- **Warning.** Region `Profiles` contains `A kids profile can switch into Default on this website, because it has no PIN.` and button `Set a PIN for Default`.
- **Set the PIN.** Click it: dialog `Edit Default`; in its region `PIN` click `Set a PIN`, fill `PIN` (exact) and `PIN, again` = `1357`, click `Save PIN`. The dialog closes; API `/profiles` says Default `hasPin: true`; the warning text is gone.
- **Picker.** Reload: heading `Who's watching?` with `Default, PIN protected` and `<kid>, kids profile`. Click the kid.
- **Kid meets the PIN.** Open `/settings` (the gate), `Switch profile` → `Default, PIN protected`: heading `Enter PIN for Default`; `Profile menu, <kid>` is still the profile in use. Fill `PIN` = `1357`, `Unlock`: `Profile menu, Default`.
- **Restore.** `Edit Default` → region `PIN` → `Remove PIN` → `Current PIN` = `1357` → `Remove PIN`. API: Default `hasPin: false`. The kids profile is deleted via API.
- **Proof.** `01-warning-shown`, `02-set-pin-form`, `03-warning-gone`, `04-picker-default-protected`, `05-kid-meets-pin-prompt`, `06-remove-pin`, plus the API reads.

## Gotchas

- The journey must end with Default unprotected: `web.cjs signin` and every other journey pick `Default` without a PIN. If it fails midway, Default may be left with PIN `1357`; remove it (`PATCH /profiles/<id>` with `{ pin: null, currentPin: "1357" }`) or start a new run.
- Setting a PIN on the profile in use sends the next page load to the `Who's watching?` picker rather than back into the profile.
- The new-PIN form only shows `PIN, again` after the first box has a value, and `Save PIN` stays disabled until both match.
- A first PIN can only be set from inside the profile (`403 profile_not_active` otherwise), which is why the warning says "Switch to each and set a PIN".
