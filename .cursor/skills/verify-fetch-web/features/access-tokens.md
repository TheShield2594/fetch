# Access tokens

Settings › Access tokens makes personal access tokens (`fpat_…`) so a script can
call the API as the account without its password. A token is shown once, can be
read-only, records when it was last used, and stops working when revoked.

## Sub-features

- `tokens-make` makes a named token with an expiry and the read-only flag.
- `tokens-show-once` shows the token value once, with a copy button.
- `tokens-readonly` lets a read-only token `GET` and refuses writes with `403 read_only_token`.
- `tokens-last-used` updates the row from "Never used" to "Last used …".
- `tokens-revoke` removes the row; the token then gets `401`.

## How to get to it (user POV)

- Settings sidebar `Feeds & tokens` → `Access tokens` (`/settings?section=access-tokens`).

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done. `node $F/scripts/web.cjs <RUN> run $F/journeys/access-tokens.cjs`.

- **Make.** In region `Access tokens` fill `Name` = `verify token <suffix>`, select `Expires after` = `30 days`, leave checkbox `Read-only: it can look but not change anything` checked, fill `Your password` (the button is disabled without it; a wrong one reads `That password is incorrect.`), click `Make a token`. Textbox `New access token` holds `fpat_…`; button `Revoke <name>` appears.
- **Use, read.** `GET /auth/me` with `Authorization: Bearer <token>` → `200`.
- **Use, write.** `POST /lists` with the token → `403 {"code":"read_only_token"}`.
- **Last used.** Reload; the row reads `Read-only · Last used just now · Expires <date>`.
- **Revoke.** Click `Revoke <name>`; the row disappears. `GET /auth/me` with the token → `401`.
- **Proof.** `01-token-made` (token masked as `fpat_[masked]` before the screenshot), `02-token-revoked`, plus the three HTTP statuses in the journal.

## Gotchas

- The token value is a live credential: never write it to the journal or a screenshot unmasked. The ARIA snapshot is taken after masking too.
- Personal access tokens are refused on account-management routes (`403 owner_token_required`); don't use `/auth/tokens` to test them.
- Revoke has no confirmation today; the journey handles one if it is added.
