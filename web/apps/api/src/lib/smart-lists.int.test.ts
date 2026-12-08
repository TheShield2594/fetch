import { describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";
import { ListKind, MetadataType } from "@prisma/client";
import { prisma } from "./prisma.js";
import { createProfile } from "./test-fixtures/int-db.js";

// The resolve's writes against the real schema (#1274): the new enum value and
// columns, the unnest position update with its enum-to-text casts, and that
// a title which stays keeps its row. TMDB is the only thing mocked.

const discoverUpTo = vi.fn();
vi.mock("./tmdb-client.js", () => ({ getTmdb: async () => ({ discoverUpTo }) }));

const { resolveSmartList } = await import("./smart-lists.js");

const logger = { warn: vi.fn(), info: vi.fn(), error: vi.fn(), debug: vi.fn() } as unknown as FastifyBaseLogger;

const film = (n: number) => ({
  imdbId: `tt${String(n).padStart(7, "0")}`,
  type: MetadataType.movie,
  tmdbId: n,
  name: `Film ${n}`,
  year: 2000 + n,
  poster: null,
  background: null,
  description: null,
  genres: [],
  rating: null,
  totalSeasons: null,
  totalEpisodes: null,
  runtime: null,
  certification: null,
  status: null,
  network: null,
});

describe("resolveSmartList against Postgres", () => {
  it("fills the list in TMDB's order and keeps the rows of titles that stay", async () => {
    const profile = await createProfile();
    const list = await prisma.list.create({
      data: { profileId: profile.id, kind: ListKind.smart, name: "Smart", rules: { mediaType: "MOVIE" } },
    });

    discoverUpTo.mockResolvedValueOnce([film(1), film(2), film(3)]);
    await resolveSmartList(list.id, logger);
    const before = await prisma.listItem.findMany({ where: { listId: list.id }, orderBy: { position: "asc" } });
    expect(before.map((row) => [row.imdbId, row.position])).toEqual([
      ["tt0000001", 0],
      ["tt0000002", 1],
      ["tt0000003", 2],
    ]);

    discoverUpTo.mockResolvedValueOnce([film(3), film(4), film(1)]);
    await resolveSmartList(list.id, logger);
    const after = await prisma.listItem.findMany({ where: { listId: list.id }, orderBy: { position: "asc" } });
    expect(after.map((row) => [row.imdbId, row.position])).toEqual([
      ["tt0000003", 0],
      ["tt0000004", 1],
      ["tt0000001", 2],
    ]);
    const kept = after.find((row) => row.imdbId === "tt0000003");
    expect(kept?.addedAt).toEqual(before.find((row) => row.imdbId === "tt0000003")?.addedAt);

    const resolved = await prisma.list.findUniqueOrThrow({ where: { id: list.id } });
    expect(resolved.rulesResolvedAt).toBeInstanceOf(Date);
    expect(await prisma.metadata.count({ where: { imdbId: "tt0000004" } })).toBe(1);
  });

  // #1398 review: the row lock and the second read of the rules, for real.
  it("drops the titles of a run whose rules were edited while it resolved", async () => {
    const profile = await createProfile();
    const list = await prisma.list.create({
      data: { profileId: profile.id, kind: ListKind.smart, name: "Smart", rules: { mediaType: "MOVIE" } },
    });

    let finishOld: (value: unknown[]) => void = () => undefined;
    discoverUpTo.mockImplementationOnce(() => new Promise((resolve) => (finishOld = resolve)));
    const old = resolveSmartList(list.id, logger);
    await vi.waitFor(() => expect(discoverUpTo).toHaveBeenCalled());

    await prisma.list.update({ where: { id: list.id }, data: { rules: { mediaType: "TV" }, rulesResolvedAt: null } });
    discoverUpTo.mockResolvedValueOnce([film(5)]);
    await resolveSmartList(list.id, logger);

    finishOld([film(1), film(2)]);
    await old;

    const items = await prisma.listItem.findMany({ where: { listId: list.id } });
    expect(items.map((row) => row.imdbId)).toEqual(["tt0000005"]);
  });
});
