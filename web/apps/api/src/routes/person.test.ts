import { beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyInstance } from "fastify";
import { buildRouteApp } from "../lib/test-fixtures/route-app.js";
import { TmdbNotConfiguredError } from "../lib/tmdb-errors.js";

const getPerson = vi.fn();
const getTmdb = vi.fn();

vi.mock("../lib/tmdb-client.js", () => ({ getTmdb: () => getTmdb() }));
vi.mock("../lib/settings.js", () => ({ getLanguageSetting: async () => "en-US" }));

const buildApp = (): Promise<FastifyInstance> => buildRouteApp(() => import("./person.js"));

const person = {
  id: 287,
  name: "Brad Pitt",
  photo: "https://image.tmdb.org/t/p/w185/b.jpg",
  biography: "An actor.",
  birthday: "1963-12-18",
  deathday: null,
  knownForDepartment: "Acting",
  films: [{ imdbId: "tt7131622", type: "movie", name: "Once Upon a Time in Hollywood", year: 2019, poster: null, character: "Cliff Booth", job: null, acted: true }],
  shows: [{ imdbId: "tt0108778", type: "series", name: "Friends", year: 1994, poster: null, character: "Will Colbert", job: null, acted: true }],
};

describe("GET /person/:tmdbId (#1300)", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTmdb.mockResolvedValue({ getPerson });
    getPerson.mockResolvedValue(person);
  });

  it("returns the person with their films and shows", async () => {
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: "/person/287" });
    expect(res.statusCode).toBe(200);
    expect(getPerson).toHaveBeenCalledWith(287);
    expect(res.json().person).toMatchObject({
      name: "Brad Pitt",
      films: [{ imdbId: "tt7131622", type: "movie" }],
      shows: [{ imdbId: "tt0108778", type: "series" }],
    });
  });

  it("answers a repeat from the cache", async () => {
    const app = await buildApp();
    await app.inject({ method: "GET", url: "/person/1001" });
    const res = await app.inject({ method: "GET", url: "/person/1001" });
    expect(res.statusCode).toBe(200);
    expect(getPerson).toHaveBeenCalledTimes(1);
  });

  it.each(["0", "-3", "abc", "1.5", "99999999999"])("rejects the id %s with 400", async (id) => {
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: `/person/${id}` });
    expect(res.statusCode).toBe(400);
    expect(getPerson).not.toHaveBeenCalled();
  });

  it("answers 404 for a person TMDB doesn't know", async () => {
    const { TmdbHttpError } = await import("../tmdb.js");
    getPerson.mockRejectedValue(new TmdbHttpError(404));
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: "/person/2002" });
    expect(res.statusCode).toBe(404);
  });

  it("answers 502 when TMDB fails", async () => {
    const { TmdbHttpError } = await import("../tmdb.js");
    getPerson.mockRejectedValue(new TmdbHttpError(500));
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: "/person/2003" });
    expect(res.statusCode).toBe(502);
  });

  it("answers 503 tmdb_not_configured without a key", async () => {
    getTmdb.mockRejectedValue(new TmdbNotConfiguredError());
    const app = await buildApp();
    const res = await app.inject({ method: "GET", url: "/person/2004" });
    expect(res.statusCode).toBe(503);
    expect(res.json().code).toBe("tmdb_not_configured");
  });
});
