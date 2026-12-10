# Lists

A profile keeps custom lists next to its Watchlist. A user creates one from the
Lists page, can share it read-only with a link that works without an account,
and can delete it, which also kills the link.

## Sub-features

- `lists-create` creates a custom list with a name and description.
- `lists-open` opens a list (`/lists?list=<id>`) with its title count and actions.
- `lists-share` makes a read-only share link; `Replace link` and `Stop sharing` manage it.
- `lists-shared-page` shows the shared list at `/shared/list/<id>/<key>` with no session.
- `lists-delete` deletes the list after an inline confirmation; the share link then answers 404.
- `lists-sidebar` shows each list with its count under the sidebar's `Lists` heading.

## How to get to it (user POV)

- Sidebar link `All lists` → `/lists`, button `New list`.
- Sidebar link for a list (`<name> <count>`) → that list.
- A list's `More list actions` → `Duplicate` / `Delete list`; `Edit list details` for name and description.

## Driving it with web.cjs

Preconditions:

- Seeded run, `web.cjs <RUN> signin` done. `node $F/scripts/web.cjs <RUN> run $F/journeys/lists.cjs`.

- **Create.** On `/lists` click `New list`; in dialog `New list` fill `Name` = `Verify picks <suffix>`, `Description (optional)` = `made by verify-fetch-web`; click `Create`. Heading level 2 shows the name; URL is `/lists?list=<uuid>`. API `GET /lists` has it with `kind: "custom"`.
- **Share.** Click `Make a share link`. Region `Share this list` shows textbox `Share link` with `/shared/list/<uuid>/<key>`.
- **Shared page, signed out.** Open that URL in a new browser context with no session. Heading level 1 is the list name; paragraph `0 titles`; text `Shared from Fetch. This page is read-only.`
- **Delete.** Click `More list actions` → `Delete list`; an alert `Delete "<name>"?` appears; click `Delete` (exact). The list's button is gone from `/lists`. API `GET /lists` no longer has it and `GET /shared/lists/<id>/<key>` answers `404`.
- **Proof.** `01-list-created`, `02-share-link`, `03-shared-page-signed-out`, `04-list-deleted`.

## Gotchas

- Adding titles (`Add`) searches TMDB; without a key the search finds nothing, so item add/remove/reorder is not verifiable on this stack.
- `Smart list` needs TMDB (`503 tmdb_not_configured`).
- The Watchlist and the collection are defaults and cannot be deleted (`409`).
- The share link textbox holds the absolute URL built from `FETCH_PUBLIC_URL` (the run's own address); `GET /lists` reports it as `sharePath`.
