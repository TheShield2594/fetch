import { ListSortMode, Prisma, type ListItemType } from "@prisma/client";
import { prisma } from "./prisma.js";

/**
 * A list's sort (#1190) is the list's, so every reader serves it the same way:
 * the website's list view, the TV row, the list's Stremio catalog and the
 * Home-folder rows it fills. It used to live in one browser's localStorage, so
 * every other reader fell back to the arranged order.
 *
 * Each mode ends in the list's arranged order and then the row's own key, so
 * the order is total: a page boundary or a cursor lands on the same row every
 * time, however many titles tie on a year or a rating.
 */
export const LIST_SORT_MODES = Object.values(ListSortMode);

export const isListSortMode = (value: unknown): value is ListSortMode =>
  typeof value === "string" && (LIST_SORT_MODES as string[]).includes(value);

/** The arranged order ("My order"), as the list page and covers use it. */
export const MANUAL_ORDER_BY = [
  { position: { sort: "asc", nulls: "last" } },
  { addedAt: "desc" },
  { type: "asc" },
  { imdbId: "asc" },
] satisfies Prisma.ListItemOrderByWithRelationInput[];

/** Newest first; ties (an import stamps a batch with one time) by the row's key. */
export const ADDED_ORDER_BY = [
  { addedAt: "desc" },
  { type: "asc" },
  { imdbId: "asc" },
] satisfies Prisma.ListItemOrderByWithRelationInput[];

/**
 * The modes the database can sort on ListItem's own columns. The rest sort by
 * the title's metadata, which lives in another table with no relation Prisma
 * can order by, so they go through `orderedListItemKeys`.
 */
export const listItemOrderBy = (mode: ListSortMode | null | undefined) =>
  mode === ListSortMode.added
    ? ADDED_ORDER_BY
    : mode === ListSortMode.name || mode === ListSortMode.year || mode === ListSortMode.rating
      ? null
      : MANUAL_ORDER_BY;

const MANUAL_SQL = Prisma.sql`li.position ASC NULLS LAST, li."addedAt" DESC, li.type ASC, li."imdbId" ASC`;

/*
 * The same rules the website's list view sorts by, so a list reads the same on
 * the TV as on the page: name A–Z (the title captured when it was added, then
 * the IMDb id, while metadata is missing), newest year and highest rating first
 * with unknowns last. Ties fall back to the arranged order.
 */
const ORDER_SQL: Record<ListSortMode, Prisma.Sql> = {
  manual: MANUAL_SQL,
  added: Prisma.sql`li."addedAt" DESC, li.type ASC, li."imdbId" ASC`,
  name: Prisma.sql`lower(COALESCE(m.name, i.title, li."imdbId")) ASC, ${MANUAL_SQL}`,
  year: Prisma.sql`m.year DESC NULLS LAST, ${MANUAL_SQL}`,
  rating: Prisma.sql`m.rating DESC NULLS LAST, ${MANUAL_SQL}`,
};

export type ListItemKey = { type: ListItemType; imdbId: string };

/**
 * The list's rows' keys in `mode`'s order, optionally of one type and one page
 * (`limit`, `skip`). Only the keys: callers hydrate the page they serve.
 */
export const orderedListItemKeys = async (
  listId: string,
  mode: ListSortMode,
  options: { type?: ListItemType | undefined; limit?: number | undefined; skip?: number | undefined } = {}
): Promise<ListItemKey[]> => {
  const typeFilter = options.type ? Prisma.sql`AND li.type::text = ${options.type}` : Prisma.empty;
  const limit = options.limit !== undefined ? Prisma.sql`LIMIT ${options.limit}` : Prisma.empty;
  const offset = options.skip ? Prisma.sql`OFFSET ${options.skip}` : Prisma.empty;
  return prisma.$queryRaw<ListItemKey[]>`
    SELECT li.type::text AS type, li."imdbId" AS "imdbId"
    FROM "ListItem" li
    LEFT JOIN "Metadata" m ON m."imdbId" = li."imdbId" AND m.type::text = li.type::text
    LEFT JOIN "Item" i ON i."imdbId" = li."imdbId" AND i.type::text = li.type::text
    WHERE li."listId" = ${listId}::uuid ${typeFilter}
    ORDER BY ${ORDER_SQL[mode]}
    ${limit} ${offset}
  `;
};
