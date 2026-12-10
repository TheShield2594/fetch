# Kids profiles

A grown-up makes a kids profile from Settings › Profiles and sets what the TV
allows it: the highest rating, unrated titles, and kids rules (autoplay in a
row, daily screen time, bedtime, approved titles only, YouTube Kids). On the
website a kids profile can browse, but Settings, the TV page and signing in a
TV are refused with "Ask a grown-up".

## Sub-features

- `kids-create` the `Kids profile` switch on `Add a profile`; the new profile's editor opens at once for the limits.
- `kids-defaults` a new kids profile gets `maxRating: PARENTAL_GUIDANCE` and `allowUnrated: false`.
- `kids-rating` `Highest rating allowed on the TV` (No limit … Adults only) and `Show titles with no rating`.
- `kids-rules` `Autoplay in a row`, `Daily screen time`, `Bedtime` (`From` / `Until`), `Approved titles only`, `YouTube Kids`.
- `kids-gate` as a kids profile, `/settings`, `/tv` and `/pair` show `Ask a grown-up` with a `Switch profile` button; the sidebar has no Settings or TV link.
- `kids-no-pin-warning` with a kids profile and an unprotected grown-up profile, Settings › Profiles warns that the kid can switch into it and offers `Set a PIN for <name>` (not in the journey).
- Kids rules are enforced on the TV (screen time, bedtime, rating filter); the website stores them but doesn't filter titles by rating, so that part is not verifiable here.

## How to get to it (user POV)

- Settings › Profiles (`/settings?section=profile`) → `Add profile` → switch `Kids profile …` → `Create`.
- An existing profile: `Edit <name>` → `Parental controls` and `Kids rules`.
- The gate: any of `/settings`, `/tv`, `/pair`, `/help` while a kids profile is in use.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done, as `Default`. `node $F/scripts/web.cjs <RUN> run $F/journeys/kids-profiles.cjs`.

- **Create.** In region `Profiles` click `Add profile`; `Profile name` = `Kid <suffix>`; click switch `Kids profile …` (now checked); click `Create` (exact). Dialog `Edit <name>` opens by itself with heading `Parental controls`. API `/profiles`: `parental.isKidsProfile: true`, `maxRating: "PARENTAL_GUIDANCE"`, `allowUnrated: false`.
- **Limits.** In the dialog select `Highest rating allowed on the TV` = `All ages (G, TV-Y, TV-G)`, `Autoplay in a row` = `1 episode`, `Daily screen time` = `1 h`; click switch `Bedtime`; `From` = `19:30`, `Until` = `07:00`; click `Save changes`. The dialog closes. API: `maxRating: "ALL_AGES"`, `kidsRules.autoplayEpisodeCap: 1`, `dailyMinutes: 60`, `bedtimeStartMinute: 1170`, `bedtimeEndMinute: 420`.
- **Switch in.** `Switch profile` → `<name>` (no PIN). Sidebar shows `Profile menu, <name>`; navigation `Primary` has `Shelf` but no `Settings` or `TV` link.
- **Gate.** Open `/settings`, `/tv`, `/pair`: each shows its level-1 heading (`Settings`, `TV`, `Sign in a TV`), `Ask a grown-up`, and `… is for a grown-up's profile. <name> is a kids profile, so switch to a grown-up's to carry on.`
- **Switch back and delete.** From the gate, `Switch profile` → `Default`. `Edit <name>` → `Delete <name>…` → alertdialog `Delete <name>?` → `Delete permanently`. API `/profiles` no longer has it.
- **Proof.** `01-kids-form`, `02-kids-editor`, `03-limits-set`, `gate-settings`, `gate-tv`, `gate-pair`, `back-as-grown-up`, plus the API reads in the journal.

## Gotchas

- The editor opening by itself after `Create` is the kids path only; a grown-up profile shows `<name> is ready` instead.
- Times in kids rules are stored as minutes after midnight (`19:30` → `1170`).
- Leaving the kids profile needs no PIN here because `Default` has none; that is exactly what the no-PIN warning is about. With a PIN on `Default`, switching back asks for it (see `profiles.md`).
- A kids profile can't create an unrestricted profile or loosen limits (`403 parental_authority_required` from the API); the journey doesn't drive that.
- Lists can't be shared with or by a kids profile.
