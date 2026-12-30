# Account: username, where you're signed in, recent activity, delete account

Settings › Account (`/settings?section=account`, region "Account",
`components/settings/AccountSettings.tsx` and `SignInsSettings.tsx`), the parts
`account-security.md` doesn't cover (password and two-factor). They apply to the
signed-in account and every profile in it.

## Sub-features

- **Change username:** button "Change username" → textbox "New username" (the
  rule is shown under it; stored in lower case) and "Current password" → "Save
  username". A wrong password gives "That password is incorrect.". The page then
  reads "Signed in as <new>", the old name no longer signs in (401), and other
  browsers stay signed in.
- **Where you're signed in** (region and list with that name): one row per
  browser or TV session, as "<browser> on <OS>" and "Active now / Last active … ·
  signed in … · from <IP>". This browser is marked "This browser". Each other row
  has "Sign out <name>" → inline confirm "Sign out <name>?" ("Whoever is using it
  will have to sign in again.") → "Sign out". "Sign out everywhere else" →
  "Sign out everywhere else?" ("Sign out every other browser (N)? This browser
  stays signed in.", with "Delete my access tokens too" ticked) → "Sign out
  everywhere else". TVs get "Sign out all TVs"
  and a box to include them.
- **Recent activity** (list "Recent activity", "Kept for 90 days."): newest
  first, for example "Username changed · old → new", "A browser was signed out",
  "Signed out everywhere else · Browsers", "Signed in", "Shared a setup link ·
  <label>", each with browser, IP and time.
- **Delete account:** for a member, "Delete my account" → "Delete your
  account?" ("This deletes your account and every profile in it…") → "Your
  password" (and a code when two-factor is on) → "Delete my account" → signed
  out. For the admin, a note instead: "You are the admin, so this account can't
  be deleted while it runs the server. Make another account the admin in Invites
  & accounts first."

## How to get to it (user POV)

Sidebar "Settings" → "Your account" › "Account". The sign-out of one browser
takes effect on that browser's next request.

## Driving it with web.cjs

```bash
node $F/scripts/web.cjs "$RUN" run $F/journeys/account-manage.cjs
```

The journey first checks the admin's own "Delete account" note. Then, through
the API, it makes a member (invite + register) and signs the member in in two
fresh browsers, A and B. On A it:
- changes the username, wrong password first. `/auth/accounts` shows the new
  name, and `/auth/login` with the old one gives 401;
- signs B out from B's row and confirms. B, on its next page, shows the
  sign-in form;
- after B signs in again, uses "Sign out everywhere else". B is out again and A
  stays in;
- checks "Recent activity" for the username change, "A browser was signed out",
  "Signed out everywhere else" and "Signed in";
- deletes the account, wrong password first. A shows the sign-in form, the
  account is gone from `/auth/accounts`, and signing in gives 401.

If the journey fails before the delete, cleanup deletes the member through the
API.

## Gotchas

- A signed-out browser shows the sign-in form ("Sign in" heading) in place. The
  URL stays where it was, so don't wait for `/signin`.
- The member's `/auth/register` call from Node opens a session of its own,
  listed as "Unknown browser". Find B's row by name (the "Chrome on Linux" row
  without "This browser"), and count relative to the start.
- Both Playwright browsers show as "Chrome on Linux", so the confirm is named
  "Sign out Chrome on Linux?".
- Confirms are inline (`ConfirmReview`): find them by role `alertdialog` or
  `group` with the question as their name.
- Passwords are masked (`input[type=password]`) before each proof.
- The journey signs in four times; `/auth/login` allows 10 a minute. Leave a
  minute before `account-security`, which signs in about ten times.
- Not driven: TV sessions ("Sign out all TVs", which needs a paired TV), and
  deleting an account that has two-factor on.
