# Temporary password

A member who forgot their password gets a temporary one from the admin in
Settings › Invites & accounts. Setting it signs the member out of every browser
and stops their old password working. When they sign in with the temporary
password, "Choose a new password" stands in front of everything else until they
pick their own. After that the temporary password is dead and the new one works.

## Sub-features

- `temp-open` `Set a temporary password for <member>` (visible text `Temporary password`) on a member's row opens form `Temporary password for <member>`, focus in textbox `Temporary password`. Not offered on the admin's own row.
- `temp-generate` `Generate` fills the field with 16 characters from an alphabet without look-alikes (no `I`, `O`, `l`, `o`, `0`, `1`); `Copy temporary password` becomes enabled.
- `temp-set` textbox `Your password` (the admin's, asked again) then `Set temporary password`: the form closes and status `<member> has a temporary password. Pass it on to them.` shows on the row.
- `temp-signs-out` the member's open browser is signed out on its next load; the old password gets `401` from `POST /auth/login`.
- `temp-new-password` signing in with the temporary password shows heading `Choose a new password` ("You signed in as <member> with a temporary password. Choose your own to continue."), with `New password`, `Confirm new password`, `Save and continue`, `Sign out`. No shell behind it.
- `temp-not-reused` the temporary password as the new one → `Choose a different password.` on `New password`.
- `temp-done` a new password → normal onboarding → shell; a reload doesn't ask again. The temporary password then gets `401`; the new one `200` with `account.mustChangePassword: false`.

## How to get to it (user POV)

- Admin: Settings › `Invites & accounts` (`/settings?section=invites`), under the accounts list, `Temporary password` on a member's row.
- Member: `/signin` with the temporary password the admin passed on.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done (admin `verify`). `node $F/scripts/web.cjs <RUN> run $F/journeys/temporary-password.cjs`.
- The journey makes its own member through the API (`POST /auth/invites`, then `POST /auth/register`); doing that in the UI is `invites.md`. It removes the member at the end.

- **Member online.** In a separate context, `/signin`: `Username`, `Password` (exact), `Sign in`, then click through onboarding to `navigation "Primary"`.
- **Set it.** Admin in region `Invites & accounts`: `Set a temporary password for <member>` → form `Temporary password for <member>` → `Generate`, read the textbox value → `Your password` = admin password → `Set temporary password` → status `… has a temporary password. Pass it on to them.`
- **Signed out.** Reload the member's context: `Sign in` button, no `Primary` navigation. Old password: `POST /auth/login` → `401`.
- **Temporary sign-in.** New context, `/signin` with the temporary password: heading `Choose a new password`, no shell.
- **Same password refused.** Type the temporary password in `New password` and `Confirm new password`, `Save and continue` → `Choose a different password.`, still on the step.
- **New password.** A different one twice, `Save and continue`, onboarding → shell; reload → still the shell.
- **API.** `POST /auth/login`: temporary → `401`; new → `200`, `mustChangePassword: false`.
- **Proof.** `01-member-signed-in`, `02-temp-password-form` (both password fields masked), `03-temp-password-set`, `04-member-signed-out`, `05-choose-new-password`, `06-same-password-refused`, `07-member-in-with-new-password`, plus the API reads.

## Gotchas

- Page snapshots (`.aria.txt`) record textbox values, including password fields. The journey writes `[masked]` into both fields of the form before `02-temp-password-form` and fills them back before submitting; the generated password never reaches the journal. Do the same in any new proof taken while a credential is typed.
- `/auth/login` and the other credential routes allow 10 requests a minute per client. The journey makes 5 logins, so a second run straight after the first gets `429`. Its API logins wait out one `429` (`retry-after`); the UI sign-ins don't, so leave a minute between runs on one stack.
- The member's TVs are not signed out by this: the form says "Their TVs stay signed in". There is no TV in this harness to check that.
- The member is removed in a `finally`, failed run or not. A member left on the stack gives it a second account's profile, and then `API_TOKEN` calls without `x-profile-id` (as in `lists.cjs`) no longer land on Default.
- Only `page` (the admin) is watched for console errors; the member's contexts are not.
