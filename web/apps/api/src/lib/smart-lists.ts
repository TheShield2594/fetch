import { ItemType, ListKind, Prisma } from "@prisma/client";
import type { FastifyBaseLogger } from "fastify";
import { prisma } from "./prisma.js";
import { upsertMetadata } from "./metadata.js";
import { getTmdb } from "./tmdb-client.js";
import type { TmdbCollectionFilters } from "../tmdb.js";

/**
 * Smart lists (#1274): a list whose titles come from saved TMDB Discover
 * rules, the same `{ mediaType, sortBy, filters }` a Home folder's Discover
 * source holds. The server resolves the rules into ordinary `ListItem` rows,
 * so every reader (the website, the TV, Stremio) sees a smart list as a fixed
 * item set; nothing but this module writes them.
 */

export type SmartListRules = {
  mediaType: "MOVIE" | "TV";
  sortBy?: string;
  filters?: TmdbCollectionFilters;
};

/** How many titles a smart list holds: TMDB's first results for its rules. */
export const SMART_LIST_MAX_ITEMS = 100;

/** How long resolved results are served before a read resolves them again. */
export const SMART_LIST_TTL_MS = 24 * 60 * 60 * 1000;

/** The answer every item write on a smart list gets. */
export const SMART_LIST_READ_ONLY = "Smart lists fill themselves; edit the rules instead";

const STRING_FILTERS = [
  "withGenres",
  "withoutGenres",
  "releaseDateGte",
  "releaseDateLte",
  "withOriginalLanguage",
  "withOriginCountry",
  "withKeywords",
  "withoutKeywords",
  "withCompanies",
  "withoutCompanies",
  "withNetworks",
  "watchRegion",
  "withWatchProviders",
  "withoutWatchProviders",
] as const satisfies readonly (keyof TmdbCollectionFilters)[];

const NUMBER_FILTERS = [
  "voteAverageGte",
  "voteAverageLte",
  "voteCountGte",
  "year",
  "withRuntimeGte",
  "withRuntimeLte",
] as const satisfies readonly (keyof TmdbCollectionFilters)[];

const MAX_FILTER_TEXT = 500;

// TMDB's sort keys are `popularity.desc`, `vote_average.asc` and the like.
const SORT_BY_PATTERN = /^[a-z_]+\.(asc|desc)$/;

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

/**
 * The rules a smart list is created or edited with, checked and cut down to
 * what the resolver reads: a known filter key with a value of the wrong type
 * is refused, an unknown key is dropped, and an empty value is the same as
 * none. Returns the rules or the message for a 400.
 */
export const parseSmartRules = (raw: unknown): SmartListRules | string => {
  if (!isRecord(raw)) return "rules must be an object";
  const mediaType = typeof raw.mediaType === "string" ? raw.mediaType.toUpperCase() : raw.mediaType;
  if (mediaType !== "MOVIE" && mediaType !== "TV") return "rules.mediaType must be MOVIE or TV";

  const rules: SmartListRules = { mediaType };
  if (raw.sortBy !== undefined && raw.sortBy !== null && raw.sortBy !== "") {
    if (typeof raw.sortBy !== "string" || !SORT_BY_PATTERN.test(raw.sortBy)) {
      return "rules.sortBy must be a TMDB sort such as popularity.desc";
    }
    rules.sortBy = raw.sortBy;
  }

  if (raw.filters !== undefined && raw.filters !== null) {
    if (!isRecord(raw.filters)) return "rules.filters must be an object";
    const filters: TmdbCollectionFilters = {};
    for (const key of STRING_FILTERS) {
      const value = raw.filters[key];
      if (value === undefined || value === null || value === "") continue;
      if (typeof value !== "string" || value.length > MAX_FILTER_TEXT) {
        return `rules.filters.${key} must be text`;
      }
      filters[key] = value.trim();
    }
    for (const key of NUMBER_FILTERS) {
      const value = raw.filters[key];
      if (value === undefined || value === null || value === "") continue;
      if (typeof value !== "number" || !Number.isFinite(value)) return `rules.filters.${key} must be a number`;
      filters[key] = value;
    }
    if (Object.keys(filters).length > 0) rules.filters = filters;
  }
  return rules;
};

/** Rules as they were saved; null when the row holds something no longer valid. */
export const readSmartRules = (value: Prisma.JsonValue | null): SmartListRules | null => {
  const parsed = parseSmartRules(value);
  return typeof parsed === "string" ? null : parsed;
};

/** How long a failed refresh holds off the next automatic one. */
export const SMART_LIST_RETRY_BACKOFF_MS = 15 * 60 * 1000;

/**
 * For a list that has never filled (its first resolve failed, so it has no
 * titles to serve): the waits before reads try again after its first, second
 * and third failures in a row, as the Android TV retries a Home row that never
 * loaded (`HOME_CATALOG_RETRY_BACKOFF_MS`). After those, the usual
 * `SMART_LIST_RETRY_BACKOFF_MS`.
 */
export const SMART_LIST_FIRST_FILL_BACKOFF_MS = [15_000, 60_000, 4 * 60_000] as const;

// One resolve per list and rules at a time: a second read of a stale list
// while the first is resolving waits for that one rather than asking TMDB
// twice. A run for other rules (an edit landed meanwhile) is a run of its own.
const resolving = new Map<string, { rulesKey: string; run: Promise<void> }>();

// When a list's last resolve failed, and how many have failed in a row: reads
// hold off resolving it again for a while and serve the stored titles, rather
// than each waiting on TMDB in turn.
const failedAt = new Map<string, { at: number; failures: number }>();

/** The rules as one string: the same for the same rules however they were saved. */
const rulesKeyOf = (rules: SmartListRules): string =>
  JSON.stringify({
    mediaType: rules.mediaType,
    sortBy: rules.sortBy ?? null,
    filters: Object.fromEntries(Object.entries(rules.filters ?? {}).sort(([a], [b]) => a.localeCompare(b))),
  });

const runResolve = async (
  listId: string,
  rules: SmartListRules,
  rulesKey: string,
  logger: FastifyBaseLogger
): Promise<void> => {
  const tmdb = await getTmdb();
  const results = await tmdb.discoverUpTo(rules, SMART_LIST_MAX_ITEMS);

  // Names and posters for the list view before anything else asks for them.
  const stored = await Promise.allSettled(results.map((title) => upsertMetadata(title)));
  const failed = stored.filter((outcome) => outcome.status === "rejected").length;
  if (failed > 0) logger.warn({ listId, failed }, "Storing some smart list titles' metadata failed");

  const refs = results.map((title) => ({
    type: title.type === "movie" ? ("movie" as const) : ("series" as const),
    imdbId: title.imdbId,
  }));
  const keep = new Set(refs.map((ref) => `${ref.type}:${ref.imdbId}`));

  // One transaction, so a reader sees the old set or the new one. Titles that
  // stay keep their row (and their addedAt, for the "Date added" sort); the
  // rest go, the new ones come in, and every row takes TMDB's order.
  await prisma.$transaction(async (tx) => {
    // The list's row is held until this commits, so an edit of its rules
    // waits for it, and the rules are read again under that hold: titles for
    // rules the list no longer has are dropped, not written.
    const [current] = await tx.$queryRaw<{ kind: string; rules: Prisma.JsonValue | null }[]>(Prisma.sql`
      SELECT kind::text AS kind, rules FROM "List" WHERE id = ${listId}::uuid FOR UPDATE
    `);
    const currentRules = current?.kind === ListKind.smart ? readSmartRules(current.rules) : null;
    if (!currentRules || rulesKeyOf(currentRules) !== rulesKey) {
      logger.info({ listId }, "A smart list's rules changed while it resolved; the older titles were dropped");
      return;
    }
    const present = await tx.listItem.findMany({ where: { listId }, select: { type: true, imdbId: true } });
    const gone = present.filter((row) => !keep.has(`${row.type}:${row.imdbId}`));
    for (const type of ["movie", "series"] as const) {
      const imdbIds = gone.filter((row) => row.type === type).map((row) => row.imdbId);
      if (imdbIds.length > 0) await tx.listItem.deleteMany({ where: { listId, type, imdbId: { in: imdbIds } } });
    }
    if (refs.length > 0) {
      await tx.item.createMany({
        data: refs.map((ref) => ({ type: ref.type === "movie" ? ItemType.movie : ItemType.series, imdbId: ref.imdbId })),
        skipDuplicates: true,
      });
      await tx.listItem.createMany({
        data: refs.map((ref) => ({ listId, type: ref.type, imdbId: ref.imdbId })),
        skipDuplicates: true,
      });
      await tx.$executeRaw(Prisma.sql`
        UPDATE "ListItem" li
        SET position = v.position
        FROM unnest(
          ${refs.map((ref) => ref.type)}::text[],
          ${refs.map((ref) => ref.imdbId)}::text[],
          ${refs.map((_, position) => position)}::int[]
        ) AS v(type, "imdbId", position)
        WHERE li."listId" = ${listId}::uuid
          AND li.type::text = v.type
          AND li."imdbId" = v."imdbId"
      `);
    }
    await tx.list.update({ where: { id: listId }, data: { rulesResolvedAt: new Date() } });
  });
};

/**
 * Resolves a smart list's rules, as they are saved now, into its items.
 * Throws when TMDB or the database fails; the list's items are then exactly
 * what they were. A resolve already running for the same rules is joined; one
 * running for older rules is not, and can no longer write its titles.
 */
export const resolveSmartList = async (listId: string, logger: FastifyBaseLogger): Promise<void> => {
  const list = await prisma.list.findUnique({ where: { id: listId }, select: { kind: true, rules: true } });
  if (!list || list.kind !== ListKind.smart) return;
  const rules = readSmartRules(list.rules);
  if (!rules) throw new Error("This smart list's rules can't be read");
  const rulesKey = rulesKeyOf(rules);

  const running = resolving.get(listId);
  if (running && running.rulesKey === rulesKey) return running.run;
  const run = runResolve(listId, rules, rulesKey, logger).then(
    () => {
      failedAt.delete(listId);
    },
    (error: unknown) => {
      failedAt.set(listId, { at: Date.now(), failures: (failedAt.get(listId)?.failures ?? 0) + 1 });
      throw error;
    }
  );
  const entry = { rulesKey, run };
  resolving.set(listId, entry);
  const forget = () => {
    if (resolving.get(listId) === entry) resolving.delete(listId);
  };
  run.then(forget, forget);
  return run;
};

/** Whether a smart list's results are older than a day (or were never resolved). */
export const isSmartListStale = (resolvedAt: Date | null, now = Date.now()): boolean =>
  resolvedAt === null || now - resolvedAt.getTime() >= SMART_LIST_TTL_MS;

/**
 * Whether a list's last resolve failed recently enough that reads leave it be.
 * A list that has titles keeps serving them for `SMART_LIST_RETRY_BACKOFF_MS`;
 * one that never filled ([neverFilled]) has nothing to serve, so it is tried
 * again sooner (`SMART_LIST_FIRST_FILL_BACKOFF_MS`), as on the Android TV.
 */
export const isBackingOff = (listId: string, now = Date.now(), neverFilled = false): boolean => {
  const failed = failedAt.get(listId);
  if (failed === undefined) return false;
  const wait = (neverFilled ? SMART_LIST_FIRST_FILL_BACKOFF_MS[failed.failures - 1] : undefined) ?? SMART_LIST_RETRY_BACKOFF_MS;
  return now - failed.at < wait;
};

/** For tests: forget every failed resolve. */
export const resetSmartListBackoff = (): void => {
  failedAt.clear();
};

/**
 * Called by every read of a list's items: a smart list whose results are a
 * day old (or missing) is resolved again first. Never throws: a resolve that
 * fails keeps the old items, which are served as they are. After a failure,
 * reads serve the old items without asking TMDB until
 * `SMART_LIST_RETRY_BACKOFF_MS` has passed (a list that never filled is tried
 * again sooner, see `isBackingOff`); an edit of the rules resolves at once all
 * the same.
 */
export const ensureFresh = async (
  list: { id: string; kind: ListKind; rulesResolvedAt?: Date | null },
  logger: FastifyBaseLogger
): Promise<void> => {
  if (list.kind !== ListKind.smart || !isSmartListStale(list.rulesResolvedAt ?? null)) return;
  if (isBackingOff(list.id, Date.now(), (list.rulesResolvedAt ?? null) === null)) return;
  try {
    await resolveSmartList(list.id, logger);
  } catch (error) {
    logger.warn({ err: error, listId: list.id }, "Refreshing a smart list failed; serving its previous titles");
  }
};
