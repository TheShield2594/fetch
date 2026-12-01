import { beforeEach, describe, expect, it } from "vitest";
import { forgetSearch, loadRecentSearches, rememberSearch } from "./recentSearches";

beforeEach(() => {
  window.localStorage.clear();
});

describe("recent searches", () => {
  it("keeps the finished search, not the prefixes typed on the way to it", () => {
    rememberSearch("the");
    rememberSearch("the ma");
    rememberSearch("the matrix");
    expect(loadRecentSearches()).toEqual(["the matrix"]);
  });

  it("doesn't add the newest search again while it is being deleted back", () => {
    rememberSearch("severance");
    rememberSearch("sever");
    expect(loadRecentSearches()).toEqual(["severance"]);
  });

  it("keeps an earlier, unrelated search", () => {
    rememberSearch("alien");
    rememberSearch("solaris");
    expect(loadRecentSearches()).toEqual(["solaris", "alien"]);
  });

  it("moves a repeated search to the front, whatever its case", () => {
    rememberSearch("Alien");
    rememberSearch("solaris");
    rememberSearch("alien");
    expect(loadRecentSearches()).toEqual(["alien", "solaris"]);
  });

  it("forgets one search at a time", () => {
    rememberSearch("alien");
    rememberSearch("solaris");
    expect(forgetSearch("Alien")).toEqual(["solaris"]);
    expect(loadRecentSearches()).toEqual(["solaris"]);
  });
});
