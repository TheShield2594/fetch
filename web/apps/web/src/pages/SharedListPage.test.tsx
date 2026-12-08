import { fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SharedListPage } from "./SharedListPage";

const ID = "22222222-2222-4222-8222-222222222222";
const KEY = "k".repeat(43);
const fetchMock = vi.fn();

const answer = (status: number, body: unknown = {}) =>
  fetchMock.mockResolvedValue({ status, ok: status >= 200 && status < 300, json: async () => body });

beforeEach(() => {
  fetchMock.mockReset();
  vi.stubGlobal("fetch", fetchMock);
});
afterEach(() => vi.unstubAllGlobals());

describe("SharedListPage", () => {
  it("shows the list's name and titles, asking without credentials", async () => {
    answer(200, {
      list: { name: "Films to watch together", description: "For the holidays", itemCount: 2 },
      items: [
        { type: "movie", imdbId: "tt1", name: "Dune", year: 2021, poster: null },
        { type: "series", imdbId: "tt2", name: "Severance", year: 2022, poster: null },
      ],
    });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    expect(await screen.findByRole("heading", { name: "Films to watch together" })).toBeInTheDocument();
    expect(screen.getByText("2 titles")).toBeInTheDocument();
    expect(screen.getByText("For the holidays")).toBeInTheDocument();
    expect(screen.getByText("Film · 2021")).toBeInTheDocument();
    expect(screen.getByText("Series · 2022")).toBeInTheDocument();

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain(`/shared/lists/${ID}/${KEY}`);
    expect(init.credentials).toBe("omit");
  });

  // #1258: a plain link into the signed-in app; the page itself still makes one request.
  it("links to the app to copy the list, without asking anything more", async () => {
    answer(200, { list: { name: "Dunes", description: null, itemCount: 0 }, items: [] });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    const link = await screen.findByRole("link", { name: "Copy to my Fetch" });
    expect(link).toHaveAttribute("href", `/lists?copyShared=${ID}/${KEY}`);
    expect(fetchMock).toHaveBeenCalledTimes(1);

    // Noted for this tab, so a sign-in that lands elsewhere still makes the copy.
    link.addEventListener("click", (event) => event.preventDefault());
    // A new tab notes it there instead, so nothing is left here to replay.
    fireEvent.click(link, { ctrlKey: true });
    fireEvent.click(link, { metaKey: true });
    expect(window.sessionStorage.getItem("fetch:pending-shared-copy")).toBeNull();
    fireEvent.click(link);
    expect(window.sessionStorage.getItem("fetch:pending-shared-copy")).toBe(`${ID}/${KEY}`);
  });

  it("draws the backdrop its owner chose behind the header (#1006)", async () => {
    const backdrop = "https://image.tmdb.org/t/p/original/dune-bg.jpg";
    answer(200, {
      list: { name: "Dunes", description: null, itemCount: 0, coverUrl: null, backdropUrl: backdrop },
      items: [],
    });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    await screen.findByRole("heading", { name: "Dunes" });
    const banner = screen.getByTestId("list-backdrop");
    expect(banner.closest("header")).toBeInTheDocument();
    expect(banner.querySelector("img")?.getAttribute("src")).toContain("dune-bg.jpg");
  });

  it("draws no backdrop when none was chosen", async () => {
    answer(200, { list: { name: "Plain", description: null, itemCount: 0, backdropUrl: null }, items: [] });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    await screen.findByRole("heading", { name: "Plain" });
    expect(screen.queryByTestId("list-backdrop")).not.toBeInTheDocument();
  });

  it("shows each title's TMDB rating and first two genres (#1260)", async () => {
    answer(200, {
      list: { name: "Dunes", description: null, itemCount: 2 },
      items: [
        { type: "movie", imdbId: "tt1", name: "Dune", year: 2021, poster: null, genres: ["Science Fiction", "Adventure", "Drama"], rating: 7.83 },
        { type: "series", imdbId: "tt2", name: "Severance", year: 2022, poster: null, genres: [], rating: null },
      ],
    });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    await screen.findByRole("heading", { name: "Dunes" });
    expect(screen.getByRole("img", { name: "TMDB: Rated 7.8 out of 10" })).toBeInTheDocument();
    expect(screen.getByText("TMDB 7.8")).toBeInTheDocument();
    expect(screen.getByText("Science Fiction, Adventure")).toBeInTheDocument();
    expect(screen.queryByText(/Drama/)).not.toBeInTheDocument();
    // No rating and no genres: the caption as it was.
    const plain = screen.getByText("Series · 2022");
    expect(plain.textContent).toBe("Series · 2022");
    expect(plain.closest("figcaption")?.querySelectorAll("p")).toHaveLength(1);
  });

  it("links each title out: to TMDB when its id is known, else to IMDb (#1259)", async () => {
    answer(200, {
      list: { name: "Dunes", description: null, itemCount: 3 },
      items: [
        { type: "movie", imdbId: "tt1", name: "Dune", year: 2021, poster: null, tmdbId: 438631 },
        { type: "series", imdbId: "tt2", name: "Severance", year: 2022, poster: null, tmdbId: 95396 },
        { type: "movie", imdbId: "tt3", name: "Solaris", year: 1972, poster: null, tmdbId: null },
      ],
    });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    const dune = await screen.findByRole("link", { name: "Dune on TMDB" });
    expect(dune).toHaveAttribute("href", "https://www.themoviedb.org/movie/438631");
    expect(dune).toHaveAttribute("target", "_blank");
    expect(dune).toHaveAttribute("rel", "noopener noreferrer");
    expect(screen.getByRole("link", { name: "Dune on IMDb" })).toHaveAttribute("href", "https://www.imdb.com/title/tt1/");
    expect(screen.getByRole("link", { name: "Severance on TMDB" })).toHaveAttribute("href", "https://www.themoviedb.org/tv/95396");

    const solaris = screen.getByRole("link", { name: "Solaris on IMDb" });
    expect(solaris).toHaveAttribute("href", "https://www.imdb.com/title/tt3/");
    expect(solaris).toHaveAttribute("rel", "noopener noreferrer");
    expect(screen.queryByRole("link", { name: "Solaris on TMDB" })).not.toBeInTheDocument();
    expect(screen.getAllByRole("link", { name: /on IMDb$/ })).toHaveLength(3);
  });

  describe("search and sort (#1262)", () => {
    // In the owner's order, as the server sends it.
    const nine = [
      { name: "Stalker", year: 1979, rating: 8.1 },
      { name: "Alien", year: 1979, rating: 8.2 },
      { name: "Dune", year: 2021, rating: 7.8 },
      { name: "Solaris", year: 1972, rating: 7.6 },
      { name: "Arrival", year: 2016, rating: 7.6 },
      { name: "Brazil", year: 1985, rating: 7.7 },
      { name: "Gattaca", year: 1997, rating: 7.5 },
      { name: "Moon", year: 2009, rating: 7.6 },
      { name: "Primer", year: 2004, rating: null },
    ].map((title, index) => ({ type: "movie", imdbId: `tt${index}`, poster: null, genres: [], ...title }));
    const listOrder = nine.map((item) => item.name);

    const titles = () =>
      screen.queryAllByRole("link", { name: / on IMDb$/ }).map((el) => el.getAttribute("aria-label")!.replace(" on IMDb", ""));

    it("narrows by name and reorders, with List order back to the owner's", async () => {
      const user = userEvent.setup();
      answer(200, { list: { name: "Space", description: null, itemCount: 9 }, items: nine });
      render(<SharedListPage listId={ID} shareKey={KEY} />);
      await screen.findByRole("heading", { name: "Space" });
      expect(titles()).toEqual(listOrder);

      const sort = within(screen.getByRole("group", { name: "Sort by" }));
      await user.click(sort.getByRole("button", { name: "Name" }));
      expect(titles()).toEqual([...listOrder].sort((a, b) => a.localeCompare(b)));

      await user.click(sort.getByRole("button", { name: "Year" }));
      expect(titles()).toEqual(["Dune", "Arrival", "Moon", "Primer", "Gattaca", "Brazil", "Stalker", "Alien", "Solaris"]);

      await user.click(sort.getByRole("button", { name: "Rating" }));
      expect(titles()).toEqual(["Alien", "Stalker", "Dune", "Brazil", "Solaris", "Arrival", "Moon", "Gattaca", "Primer"]);

      await user.click(sort.getByRole("button", { name: "List order" }));
      expect(titles()).toEqual(listOrder);

      await user.type(screen.getByRole("searchbox", { name: "Search within list" }), "ARR");
      expect(titles()).toEqual(["Arrival"]);
      await user.type(screen.getByRole("searchbox", { name: "Search within list" }), "xyz");
      expect(titles()).toEqual([]);
      expect(screen.getByText("No titles match")).toBeInTheDocument();

      expect(fetchMock).toHaveBeenCalledTimes(1);
    });

    it("offers neither for a short list", async () => {
      answer(200, { list: { name: "Few", description: null, itemCount: 8 }, items: nine.slice(0, 8) });
      render(<SharedListPage listId={ID} shareKey={KEY} />);
      await screen.findByRole("heading", { name: "Few" });

      expect(screen.queryByRole("searchbox")).not.toBeInTheDocument();
      expect(screen.queryByRole("group", { name: "Sort by" })).not.toBeInTheDocument();
    });

    describe("ranked lists (#1268)", () => {
      const ranks = () => screen.queryAllByTestId("rank-badge").map((badge) => badge.textContent);

      it("numbers a ranked list in its owner's order, only in List order", async () => {
        const user = userEvent.setup();
        answer(200, { list: { name: "Top", description: null, itemCount: 9, sortMode: "manual", ranked: true }, items: nine });
        render(<SharedListPage listId={ID} shareKey={KEY} />);
        await screen.findByRole("heading", { name: "Top" });

        expect(ranks()).toEqual(["1", "2", "3", "4", "5", "6", "7", "8", "9"]);
        const first = screen.getByRole("link", { name: "Stalker on IMDb" });
        expect(within(first).getByRole("img", { name: "Number 1" })).toBeInTheDocument();

        await user.click(within(screen.getByRole("group", { name: "Sort by" })).getByRole("button", { name: "Name" }));
        expect(ranks()).toEqual([]);
        await user.click(within(screen.getByRole("group", { name: "Sort by" })).getByRole("button", { name: "List order" }));
        expect(ranks()).toHaveLength(9);
        await user.type(screen.getByRole("searchbox", { name: "Search within list" }), "a");
        expect(ranks()).toEqual([]);
      });

      it.each([
        ["isn't ranked", { sortMode: "manual", ranked: false }],
        ["is sorted another way", { sortMode: "name", ranked: true }],
        ["comes from an older server", {}],
      ])("draws no numbers when the list %s", async (_label, flags) => {
        answer(200, { list: { name: "Plain", description: null, itemCount: 9, ...flags }, items: nine });
        render(<SharedListPage listId={ID} shareKey={KEY} />);
        await screen.findByRole("heading", { name: "Plain" });

        expect(ranks()).toEqual([]);
      });
    });
  });

  it("says when it shows only the first part of a long list (#998)", async () => {
    answer(200, {
      list: { name: "Everything", description: null, itemCount: 1500, truncated: true },
      items: [{ type: "movie", imdbId: "tt1", name: "Dune", year: 2021, poster: null }],
    });

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    // The matcher collapses the page's whitespace, a locale's no-break space in
    // "1 500" included, so the expected text is collapsed the same way.
    const expected = `Showing the first ${(1).toLocaleString()} of ${(1500).toLocaleString()} titles`.replace(/\s+/g, " ");
    expect(await screen.findByText(expected)).toBeInTheDocument();
  });

  it("says so when the link no longer works", async () => {
    answer(404);

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    expect(await screen.findByRole("heading", { name: "This list isn't shared" })).toBeInTheDocument();
  });

  it("tells a failed load apart from a dead link", async () => {
    fetchMock.mockRejectedValue(new Error("offline"));

    render(<SharedListPage listId={ID} shareKey={KEY} />);

    expect(await screen.findByRole("heading", { name: "The list couldn't be loaded" })).toBeInTheDocument();
  });
});
