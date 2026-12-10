# Revoke an invite

The admin can take back an invite link that hasn't been used yet. Revoking asks
for confirmation; once confirmed, the invite leaves the list, the link shows
"This invite can't be used" to whoever opens it, and the API refuses its code.

## Sub-features

- `revoke-confirm` `Revoke invite` on a row opens alertdialog `Revoke this invite?` ("The link stops working, so whoever has it can't make an account with it.").
- `revoke-cancel` `Cancel` in that dialog leaves the invite open.
- `revoke-confirmed` `Revoke invite` in the dialog removes the row and the invite (gone from `GET /auth/invites`).
- `revoke-link-dead` the revoked link shows heading `This invite can't be used` with the alert `This invite link isn't valid. It may have been revoked, or copied only in part. …`, and no form.
- `revoke-api` `POST /auth/register` with the revoked code → `400 invite_invalid`.

## How to get to it (user POV)

- Admin: Settings › `Invites & accounts` (`/settings?section=invites`), under `Invites`, each open invite's `Revoke invite`.
- Invitee: the revoked `/invite/<code>` link, opened signed out.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (admin `verify`). `node $F/scripts/web.cjs <RUN> run $F/journeys/invites-revoke.cjs`.

- **Create.** In region `Invites & accounts` wait for `verify` to be listed, count `Revoke invite` buttons, click `Create invite link`. Textbox `Invite link` holds the URL; one more `Revoke invite`. The new invite's id is the one `GET /auth/invites` didn't have before.
- **Cancel.** Click the first `Revoke invite` (newest row); alertdialog `Revoke this invite?` appears; click `Cancel`. Dialog gone, count unchanged, the invite still in the API.
- **Revoke.** Click the first `Revoke invite` again, then `Revoke invite` in the alertdialog. Count back to the starting number; the invite's id is gone from `GET /auth/invites`.
- **Link dead.** In a new signed-out context open the link: heading `This invite can't be used`, the "isn't valid … may have been revoked" alert, no `Create account` button.
- **API.** `POST /auth/register` with the code → `400 invite_invalid`.
- **Proof.** `01-invite-created` (code masked), `02-revoke-confirm`, `03-invite-revoked`, `04-revoked-link-refused`, plus the API reads.

## Gotchas

- The invite list is newest first, and rows made the same day read identically (`Created <date> · Open until <date>`), so there is no per-invite handle on the page. The journey takes the first row and checks the exact invite id through the API, so a wrong row fails the run instead of passing silently.
- A revoked link and a used link both show `This invite can't be used`, with different alerts: "isn't valid … may have been revoked" here, "has already been used" after sign-up (see `invites.md`).
- The journey's `04-revoked-link-refused` line records the link's URL; by then the code is revoked.
- Other open invites on the stack are left alone; the journey only counts relative to where it started.
