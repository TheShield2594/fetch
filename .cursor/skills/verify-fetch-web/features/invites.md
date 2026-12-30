# Invites and accounts

Accounts are invite-only. The admin makes a one-time invite link in Settings ›
Invites & accounts; the person opening it signed out chooses a username and
password and gets their own account with one profile. The admin sees members
listed and can remove one, with everything their profiles own.

## Sub-features

- `invites-create` makes an invite link with an expiry (1–30 days), shown once with a copy button.
- `invites-list` lists open invites with `Revoke invite`.
- `invites-join` the `/invite/<code>` page (`Join Fetch`) creates a member account and signs it in.
- `invites-used` a used link shows `This invite can't be used` and the API refuses the code (`400 invite_invalid`).
- `accounts-list` lists accounts: the admin (`Admin`, `You`) and members with `Temporary password`, `Make admin`, `Remove <name>`.
- `accounts-remove` removes a member after the alertdialog `Remove <name>?`.
- `accounts-temp-password`, `accounts-make-admin` exist but are not in the journey. Revoking an invite has its own journey: `invites-revoke.md`.

## How to get to it (user POV)

- Admin: Settings sidebar `This server (admin)` → `Invites & accounts` (`/settings?section=invites`).
- Invitee: the link `/invite/<code>` the admin sends, opened signed out; `Already have an account? Sign in` leads to `/signin`.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (the seeded `verify` is the admin). `node $F/scripts/web.cjs <RUN> run $F/journeys/invites.cjs`.

- **Create.** In region `Invites & accounts` wait for the account `verify` to be listed, count `Revoke invite` buttons, select `Invite link works for` = `Works for 1 day`, click `Create invite link`. Textbox `Invite link` holds `<BASE_URL>/invite/<code>`; one more `Revoke invite` button.
- **Join.** In a new signed-out browser context open the link: heading `Join Fetch`. Fill `Username` = `member_<suffix>`, `Password` (exact), `Confirm password`; click `Create account`. The member goes through a short onboarding (`Continue`) and lands in the shell (`Primary` navigation).
- **Stored.** API `/auth/accounts` has the member with `isAdmin: false` and `profileCount: 1`.
- **Used link.** A second signed-out context opens the same link: heading `This invite can't be used`, alert `This invite link has already been used to make an account…`, no `Create account` button. API `POST /auth/register` with that code → `400 invite_invalid`.
- **Admin view.** Reload: the member is listed (exact text) with `Remove <member>`; open invites are back to the starting count.
- **Remove.** Click `Remove <member>`; in alertdialog `Remove <member>?` fill `Your password` = admin password (`Remove account` is disabled until then) and click `Remove account`. The member is gone from the page and from `/auth/accounts`.
- **Proof.** `01-invite-created` (code masked), `02-join-page`, `03-member-signed-in`, `04-invite-reuse-refused`, `05-admin-sees-member`, `06-remove-confirm`, `07-member-removed`.

## Gotchas

- The accounts and invites lists load after the section heading; counting `Revoke invite` before `verify` is listed reads 0.
- The member's username also appears in other text on the page; match it with `exact: true`.
- The journal's `02-join-page` and `04-invite-reuse-refused` lines record the invite URL. The journey proves the code is used by then, but a run that fails before `Create account` leaves a live code in the journal of a disposable stack.
- `invites-create` and account management are admin-only (`403 admin_required` for members).
- Each run of the journey makes and removes a new member, so it can be re-run on the same stack.
