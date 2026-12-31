import { ListKind, type List, type ListLink } from "@prisma/client";
import { summarizeListLink } from "./list-links.js";
import { listSharePath } from "./share-keys.js";
import { readSmartRules } from "./smart-lists.js";

/** A list row with its link, as `toListView` reads it. */
export type ListViewRow = List & { link: ListLink | null };

/**
 * One of the profile's own lists, as every route that answers with one gives
 * it (#1435): `GET /lists`, `POST /lists`, `PATCH /lists/:id` and
 * `POST /lists/:id/duplicate`. The website files a new or edited list straight
 * into the index it drew from `GET /lists`, so the four can't differ, and none
 * of them sends the row's own columns (its profile, its share generation).
 *
 * `links` says whether this caller may be given the list's public link
 * (`mayHoldLinks`).
 *
 * `covers` is only worked out by the index, which ranks every list's titles in
 * one query; the others send `[]`, as the duplicate always has, and the next
 * read of the index fills it.
 */
export const toListView = (list: ListViewRow, extra: { itemCount: number; links: boolean; covers?: string[] }) => ({
  id: list.id,
  name: list.name,
  description: list.description ?? null,
  kind: list.kind,
  // How every reader sorts it: the list view, the TV row, Stremio (#1190).
  sortMode: list.sortMode,
  // Numbered in My order on the list view and the shared page (#1268).
  ranked: list.ranked,
  // A smart list's rules and when they last filled it (#1274).
  ...(list.kind === ListKind.smart
    ? { rules: readSmartRules(list.rules), rulesResolvedAt: list.rulesResolvedAt ?? null }
    : {}),
  // Its place among the profile's lists (#1005); null until arranged.
  position: list.position ?? null,
  createdAt: list.createdAt,
  itemCount: extra.itemCount,
  covers: extra.covers ?? [],
  // The chosen cover and backdrop (#1006); null is automatic.
  coverUrl: list.coverUrl ?? null,
  backdropUrl: list.backdropUrl ?? null,
  link: summarizeListLink(list.link),
  // The read-only link to this list while it is shared; null otherwise.
  sharePath: extra.links ? listSharePath(list.id, list.shareGeneration) : null,
});

export type ListView = ReturnType<typeof toListView>;
