# Account: password and two-factor sign-in

Settings › Account is where a signed-in person looks after their own sign-in:
change the password (which signs out their other browsers), and turn on
two-factor sign-in with an authenticator app, with ten one-use recovery codes for
a lost phone. Account-wide: the same for every profile.

## Sub-features

- `change-password` region `Change password`: textboxes `Current password`, `New password`, `Confirm new password` (each with a `Show …` toggle), checkbox `Also sign out every TV…`, checkbox `Also delete my access tokens…` (ticked), button `Change password` (disabled until all three are filled). Client checks: `Choose a different password.`, `The new passwords don't match.`. A wrong current password: alert `That password is incorrect.` (HTTP 401). Success: status `Password changed. Your other browsers have been signed out.` (`…and every TV…` with the box ticked); every other session is deleted.
- `2fa-enrol` region `Two-factor sign-in`, off: `Turn on two-factor sign-in` → `Current password` → `Continue` → img `QR code to add Fetch to an authenticator app`, the key in a `<code>` (base32 in groups of four), `It appears in the app as Fetch (<username>).`, textbox `Code from the app` → `Turn on` (disabled until 6 digits). A wrong code: `That code isn't right. Check the time on your phone…`.
- `recovery-codes` after `Turn on`: `Save your recovery codes`, list `Recovery codes` (10 items), `Copy`, `Download`, `I've saved them`. Leaving without pressing it asks `Leave without your recovery codes?`. On: `On. Signing in asks for a code from your authenticator app.` and `N recovery codes left.`; `New recovery codes` opens alertdialog `Make new recovery codes?` (password + code → `Make new codes`). Not driven.
- `2fa-sign-in` with 2FA on, `/signin` after the password shows h1 `Enter your code`, textbox `Code`, `Sign in`; a wrong code marks it `aria-invalid` with `That code isn't right…`. `POST /auth/login` answers `{totpRequired: true, challenge}` and `POST /auth/login/totp` finishes it.
- `recovery-sign-in` `Lost your phone? Use a recovery code` → h1 `Use a recovery code`, textbox `Recovery code`; each code works once (the count in Settings drops).
- `2fa-off` `Turn off` → inline alertdialog `Turn off two-factor sign-in?`: `Current password` and `Code from the app` (or `Use a recovery code instead` → `Recovery code`) → `Turn off` → status `Two-factor sign-in is off.`; `GET /auth/accounts` `totpEnabled: false`.
- Elsewhere in the section, not driven here: `Change username`, `Where you're signed in` (per-session `Sign out`, `Sign out everywhere else`), `Recent activity` (Signed in / Failed sign-in attempt / Password changed…), `Delete account`.

## How to get to it (user POV)

- Settings › `Account` (`/settings?section=account`), under "Your account". Every account sees it (members too); it's about the signed-in account only.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (only for the admin's API token). `node $F/scripts/web.cjs <RUN> run $F/journeys/account-security.cjs`.
- The journey works on a member it makes with `POST /auth/invites` + `POST /auth/register`, in its own browser contexts, so `verify`'s password and 2FA (which every other journey relies on) never change. The `finally` deletes the member.

Steps (`journeys/account-security.cjs`):

- **Change password.** Member signs in in browsers A and B. In A, region `Change password`: wrong current → alert `That password is incorrect.`, the old password still signs in. Right current → status `Password changed. Your other browsers have been signed out.`; API login old → 401, new → 200; B reloads onto `Sign in`; A stays in.
- **Turn on.** `Turn on two-factor sign-in` → password → `Continue`; read the key from `code`, compute the TOTP in Node (RFC 6238, SHA-1, 6 digits, 30 s, the same as `apps/api/src/lib/totp.ts`), `Code from the app` → `Turn on`; read the 10 `Recovery codes`; `I've saved them` → `On. …` and `10 recovery codes left.`. API login with the password alone → `totpRequired: true`, no account.
- **Sign in with a code.** Browser C: password → `Enter your code`; `000000` → `aria-invalid` + `That code isn't right…`; a fresh code → the shell.
- **Sign in with a recovery code.** Browser D: `Lost your phone? Use a recovery code` → a code → the shell; A shows `9 recovery codes left.`.
- **Turn off.** `Turn off` → password, `Use a recovery code instead`, a second recovery code → `Turn off` → `Two-factor sign-in is off.`; API login with the password alone → 200, no `totpRequired`.

## Gotchas

- **Secrets.** The key, the QR code, the recovery codes and every password/code field would land in the `.aria.txt` and `.png`. The journey's `mask()` blanks the `code`, hides the QR, sets each listed code and each password/one-time-code field to `[masked]` right before a proof, then refills the fields it needs. Keep that order if you add a proof.
- **TOTP replay.** The server refuses a code from a 30-second step at or before the last one it accepted, so two codes in one window fail. `freshCode()` waits for the next step after the last one used (it can wait up to 30 s; this is why the journey takes a minute or so). It is also why turning off uses a recovery code: no wait.
- **Sign-in limit.** `/auth/login` allows 10 attempts a minute per client, and the journey makes about ten (4 UI sign-ins, 6 API). Back-to-back runs can hit it; the UI then shows `Too many tries. Try again in …` and `signIn()` waits the countdown out, and the API `login()` waits out one 429 using `retry-after`.
- **Signed in = cookie + localStorage.** A fresh context has to sign in through `/signin` (and through the member's onboarding: the helper presses Continue/Skip and picks the member's profile).
- **No `console.log`.** `web.cjs` records console errors for its own `page` only; this journey drives extra contexts, so the run usually has none. Failed requests (401 for the wrong password, the wrong code) are deliberate.
- A failure leaves the stranded member only if the `finally` itself fails: then `GET /auth/accounts` and `DELETE /auth/accounts/<id>`, or later API-token calls without `x-profile-id` stop resolving to Default.
