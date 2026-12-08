import { act, renderHook } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { describe, expect, it } from "vitest";
import { useSearchFilters } from "./useSearchFilters";

/** Renders the hook at `initialUrl` and exposes the resulting query string. */
function renderFilters(initialUrl = "/search") {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <MemoryRouter initialEntries={[initialUrl]}>{children}</MemoryRouter>
  );
  return renderHook(() => ({ ...useSearchFilters(), search: useLocation().search }), { wrapper });
}

describe("useSearchFilters", () => {
  describe("parsing the URL", () => {
    it("falls back to defaults when no params are present", () => {
      const { result } = renderFilters();
      expect(result.current.filters).toEqual({
        query: "",
        filter: "all",
        genre: "",
        yearMin: "",
        yearMax: "",
        ratingMin: "",
        provider: "",
        language: "",
        length: "",
        certification: "",
        sort: "relevance",
      });
    });

    it("reads every supported param", () => {
      const { result } = renderFilters(
        "/search?q=dune&filter=movie&genre=Sci-Fi&yearMin=1990&yearMax=2020&ratingMin=7&provider=netflix&language=ja&length=under60&cert=PG-13&sort=rating"
      );
      expect(result.current.filters).toEqual({
        query: "dune",
        filter: "movie",
        genre: "Sci-Fi",
        yearMin: "1990",
        yearMax: "2020",
        ratingMin: "7",
        provider: "netflix",
        language: "ja",
        length: "under60",
        certification: "PG-13",
        sort: "rating",
      });
    });

    it("ignores a language or length outside the offered set", () => {
      const { result } = renderFilters("/search?language=xx&length=forever");
      expect(result.current.filters.language).toBe("");
      expect(result.current.filters.length).toBe("");
    });

    it.each(["PG-13", "M/6", "Públicos", "U/A 7+", "18+"])("keeps the age rating %s through the URL", (rating) => {
      const { result } = renderFilters(`/search?filter=movie&cert=${encodeURIComponent(rating)}`);
      expect(result.current.filters.certification).toBe(rating);
      act(() => result.current.setFilters({ ...result.current.filters, genre: "Drama" }));
      expect(result.current.filters.certification).toBe(rating);
    });

    it("ignores an age rating that isn't shaped like one", () => {
      const { result } = renderFilters("/search?cert=%3Cscript%3Ealert(1)%3C%2Fscript%3E");
      expect(result.current.filters.certification).toBe("");
    });

    it("ignores a streaming service it doesn't know", () => {
      const { result } = renderFilters("/search?provider=nope");
      expect(result.current.filters.provider).toBe("");
    });

    it("ignores a genre Search can't browse, rather than send it (#1101)", () => {
      const { result } = renderFilters("/search?genre=Sci-Fi%20%26%20Fantasy");
      expect(result.current.filters.genre).toBe("");
    });

    it("rejects a filter or sort value outside the allowed set", () => {
      const { result } = renderFilters("/search?filter=book&sort=popularity");
      expect(result.current.filters.filter).toBe("all");
      expect(result.current.filters.sort).toBe("relevance");
    });

    it("rejects non-numeric year and rating params", () => {
      const { result } = renderFilters("/search?yearMin=abc&yearMax=2020&ratingMin=<script>");
      expect(result.current.filters.yearMin).toBe("");
      expect(result.current.filters.yearMax).toBe("2020");
      expect(result.current.filters.ratingMin).toBe("");
    });
  });

  describe("setFilters", () => {
    it("writes non-default values into the query string", () => {
      const { result } = renderFilters();

      act(() => result.current.setFilters({ query: "dune", genre: "Sci-Fi" }));

      expect(result.current.filters.query).toBe("dune");
      expect(result.current.search).toContain("q=dune");
      expect(result.current.search).toContain("genre=Sci-Fi");
    });

    it("drops params that are reset to their default", () => {
      const { result } = renderFilters("/search?q=dune&genre=Horror&sort=rating");

      act(() => result.current.setFilters({ genre: "", sort: "relevance" }));

      expect(result.current.search).toBe("?q=dune");
    });

    it("preserves params it was not asked to change", () => {
      const { result } = renderFilters("/search?q=dune&filter=movie");

      act(() => result.current.setFilters({ ratingMin: "8" }));

      expect(result.current.filters).toMatchObject({ query: "dune", filter: "movie", ratingMin: "8" });
    });

    // The updater derives its base from `prev` so it can merge onto the freshest
    // params, but react-router hands the functional form the params captured at
    // the current render — so two calls in one tick still both start from the
    // pre-navigation URL and the last one wins. Pinned here so the day
    // react-router starts passing live params, this flips and gets noticed.
    it("loses the earlier of two updates issued in the same render cycle", () => {
      const { result } = renderFilters();

      act(() => {
        result.current.setFilters({ query: "dune" });
        result.current.setFilters({ genre: "Sci-Fi" });
      });

      expect(result.current.filters.genre).toBe("Sci-Fi");
      expect(result.current.filters.query).toBe("");
    });

    it("drops unknown params that were never part of the filter state", () => {
      const { result } = renderFilters("/search?q=dune&utm_source=newsletter");

      act(() => result.current.setFilters({ genre: "Drama" }));

      expect(result.current.search).not.toContain("utm_source");
    });
  });

  describe("clearFilters", () => {
    it("keeps the query, media type and sort but clears the filters", () => {
      const { result } = renderFilters(
        "/search?q=dune&filter=movie&genre=Sci-Fi&yearMin=1990&ratingMin=7&provider=netflix&language=ko&length=over120&cert=15&sort=rating"
      );

      act(() => result.current.clearFilters());

      expect(result.current.filters).toMatchObject({
        query: "dune",
        filter: "movie",
        genre: "",
        yearMin: "",
        ratingMin: "",
        provider: "",
        language: "",
        length: "",
        certification: "",
        // A sort orders what is there; clearing filters doesn't reset it.
        sort: "rating",
      });
    });
  });

  describe("active filter reporting", () => {
    it("reports nothing active for a bare query", () => {
      const { result } = renderFilters("/search?q=dune&filter=series");
      expect(result.current.hasActiveFilters).toBe(false);
      expect(result.current.activeFilterCount).toBe(0);
    });

    it("counts a year range as a single filter", () => {
      const { result } = renderFilters("/search?yearMin=1990&yearMax=2020");
      expect(result.current.hasActiveFilters).toBe(true);
      expect(result.current.activeFilterCount).toBe(1);
    });

    it("counts genre, year range and rating separately, and not the sort", () => {
      const { result } = renderFilters("/search?genre=Horror&yearMin=1990&ratingMin=7&sort=title");
      expect(result.current.activeFilterCount).toBe(3);
    });

    it("counts a streaming service as a filter", () => {
      const { result } = renderFilters("/search?provider=netflix&genre=Drama");
      expect(result.current.hasActiveFilters).toBe(true);
      expect(result.current.activeFilterCount).toBe(2);
    });

    it("counts the original language and the length as filters", () => {
      const { result } = renderFilters("/search?language=ko&length=under30");
      expect(result.current.hasActiveFilters).toBe(true);
      expect(result.current.activeFilterCount).toBe(2);
    });

    it("counts an age rating as a filter (#1310)", () => {
      const { result } = renderFilters("/search?filter=movie&cert=12A");
      expect(result.current.hasActiveFilters).toBe(true);
      expect(result.current.activeFilterCount).toBe(1);
    });

    it("doesn't call a sort on its own a filter", () => {
      const { result } = renderFilters("/search?q=dune&sort=title");
      expect(result.current.hasActiveFilters).toBe(false);
    });
  });
});
