import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { setCacheScope } from "./dataCache";
import { clearRecentTitles, loadRecentTitles, rememberTitle, type RecentTitle } from "./recentTitles";

const title = (imdbId: string, type: RecentTitle["type"] = "movie"): RecentTitle => ({
  imdbId,
  type,
  name: `Name ${imdbId}`,
  year: 2001,
  poster: null,
});

const ids = () => loadRecentTitles().map((t) => `${t.type}:${t.imdbId}`);

beforeEach(() => {
  window.localStorage.clear();
  setCacheScope("profile-a");
});

afterEach(() => {
  setCacheScope("");
});

describe("recent titles", () => {
  it("lists the newest first", () => {
    rememberTitle(title("tt1"));
    rememberTitle(title("tt2"));
    rememberTitle(title("tt3"));
    expect(ids()).toEqual(["movie:tt3", "movie:tt2", "movie:tt1"]);
  });

  it("moves a title opened again to the front rather than listing it twice", () => {
    rememberTitle(title("tt1"));
    rememberTitle(title("tt2"));
    rememberTitle(title("tt1"));
    expect(ids()).toEqual(["movie:tt1", "movie:tt2"]);
  });

  it("tells a film from a show with the same id", () => {
    rememberTitle(title("tt1", "movie"));
    rememberTitle(title("tt1", "series"));
    expect(ids()).toEqual(["series:tt1", "movie:tt1"]);
  });

  it("keeps five", () => {
    for (let i = 1; i <= 7; i++) rememberTitle(title(`tt${i}`));
    expect(ids()).toEqual(["movie:tt7", "movie:tt6", "movie:tt5", "movie:tt4", "movie:tt3"]);
  });

  it("stores the snapshot, not the whole title", () => {
    rememberTitle({ ...title("tt1"), description: "long", genres: ["Drama"] } as RecentTitle);
    expect(loadRecentTitles()).toEqual([title("tt1")]);
  });

  it("keeps each profile's own", () => {
    rememberTitle(title("tt1"));
    setCacheScope("profile-b");
    expect(loadRecentTitles()).toEqual([]);
    rememberTitle(title("tt2"));
    setCacheScope("profile-a");
    expect(ids()).toEqual(["movie:tt1"]);
  });

  it("clears", () => {
    rememberTitle(title("tt1"));
    clearRecentTitles();
    expect(loadRecentTitles()).toEqual([]);
  });

  it("reads bad JSON, or entries of the wrong shape, as nothing", () => {
    window.localStorage.setItem("fetch:recent-titles:profile-a", "{not json");
    expect(loadRecentTitles()).toEqual([]);
    window.localStorage.setItem("fetch:recent-titles:profile-a", JSON.stringify([{ imdbId: 1 }, title("tt1")]));
    expect(loadRecentTitles()).toEqual([title("tt1")]);
  });
});
