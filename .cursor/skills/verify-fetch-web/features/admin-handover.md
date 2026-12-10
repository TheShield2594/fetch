# Hand over admin

There is one admin at a time. The admin can make a member the admin from
Settings › Invites & accounts, after typing their own password again. The old
admin loses the admin-only sections at once and keeps their own profiles; the
new admin gains them and can hand the role on the same way.

## Sub-features

- `handover-confirm` `Make <member> the admin` (visible text `Make admin`) on a member's row opens alertdialog `Make <member> the admin?` ("There is one admin at a time, so you stop being it …"), focus in textbox `Your password`; its `Make admin` button is disabled until the password is typed.
- `handover-cancel` `Cancel` closes it with nothing changed.
- `handover-done` `Make admin` with the right password: region `Invites & accounts` disappears from the old admin's page without a reload; `GET /auth/accounts` shows the member as the only `isAdmin`.
- `handover-refused` the old admin opening `/settings?section=invites` gets heading `Invites & accounts` with "This section is for the household's admin — ask them to open it, or pick another section from the list." and no controls.
- `handover-new-admin` the new admin sees the full section (`Create invite link`, `Make <old admin> the admin` on the old admin's row, `Admin` `You` on their own row) and the `This server (admin)` group in the settings list.
- `handover-back` the new admin hands it back the same way, with their own password.

## How to get to it (user POV)

- Admin: Settings › `Invites & accounts` (`/settings?section=invites`), `Make admin` on a member's row in `Accounts`.
- New admin: the same section after signing in.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (admin `verify`). `node $F/scripts/web.cjs <RUN> run $F/journeys/admin-handover.cjs`.
- `verify` must be the only admin when it starts (the journey checks). It makes its own member through the API (`POST /auth/invites`, `POST /auth/register`); doing that in the UI is `invites.md`.

- **Confirm and cancel.** In region `Invites & accounts`: `Make <member> the admin` → alertdialog `Make <member> the admin?`; `Make admin` disabled; `Cancel`; API admins unchanged.
- **Hand over.** Open it again, `Your password` = admin password, `Make admin`. The region goes; API admins = `[<member>]`.
- **Refused.** `page.goto("/settings?section=invites")`: the "This section is for the household's admin" paragraph, no `Create invite link`.
- **New admin.** Separate context, `/signin` as the member, onboarding to `navigation "Primary"`, `/settings?section=invites`: `Create invite link` and `Make verify the admin` visible.
- **Hand back.** `Make verify the admin`, the member's password, `Make admin`: the member's region goes. `verify` reloads: `Make <member> the admin` is back; API admins = `["verify"]`.
- **Proof.** `01-make-admin-confirm` (password masked), `02-old-admin-section-gone`, `03-old-admin-refused`, `04-new-admin-has-section`, `05-member-section-gone`, `06-admin-restored`, plus the API reads.

## Gotchas

- The journey restores the baseline in a `finally`, failed run or not: if `verify` isn't the admin it calls `POST /auth/accounts/<id>/make-admin` with `API_TOKEN` (which needs no password), then removes the member. A member can't be removed while it is the admin (`400`). Left as it was, `signin` would land on a non-admin and `API_TOKEN` calls without `x-profile-id` would act on the member's profile.
- The old admin's session stays signed in; only the admin-only parts go. It is the account's role that changes, not the session.
- `Make admin` counts against the 10-a-minute credential limit, like sign-in (see `temporary-password.md`). One run makes three such requests.
- Only `page` (the old admin) is watched for console errors; the member's context is not.
