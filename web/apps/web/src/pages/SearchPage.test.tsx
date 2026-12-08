import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import type { CatalogList, SearchResult } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { SearchPage } from "./SearchPage";

const account = vi.hoisted(() => ({ isAdmin: false }));
vi.mock("../hooks/useAccount", () => ({ useAccount: () => account }));

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getLists: vi.fn(),
      browseSearch: vi.fn(),
      getCertifications: vi.fn(),
      getTrending: vi.fn(),
      addToList: vi.fn(),
      removeFromList: vi.fn(),
      createList: vi.fn(),
      getWatchedTitles: vi.fn(),
      getAllListItems: vi.fn(),
    },
  };
});

// The panel fetches metadata and history of its own the moment a card opens;
// none of that is what this file is about.
vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
  useDetailPanel: () => ({
    selectedItem: null,
    setSelectedItem: vi.fn(),
    panelHistory: [],
    setPanelHistory: vi.fn(),
    panelHistoryLoading: false,
  }),
}));

const { api } = await import("../api");
const getLists = vi.mocked(api.getLists);
const browseSearch = vi.mocked(api.browseSearch);
const getCertifications = vi.mocked(api.getCertifications);
const getTrending = vi.mocked(api.getTrending);
/**
 * Most cases only care what a query returns per media type, so they script
 * this, and `browseSearch` answers one page of it with nothing after.
 */
const search = vi.fn<(type: "movie" | "series", query: string, signal?: AbortSignal) => Promise<SearchResult[]>>();
const addToList = vi.mocked(api.addToList);
const createList = vi.mocked(api.createList);
const getWatchedTitles = vi.mocked(api.getWatchedTitles);
const getAllListItems = vi.mocked(api.getAllListItems);

const WATCHLIST: CatalogList = { id: "l-watch", name: "Watchlist", kind: "watchlist", itemCount: 3 };
const SCIFI: CatalogList = { id: "l-scifi", name: "Sci-Fi Night", kind: "custom", itemCount: 1 };

function result(name: string, over: Partial<SearchResult> = {}): SearchResult {
  return {
    imdbId: `tt-${name.toLowerCase().replace(/\s+/g, "-")}`,
    type: "movie",
    name,
    year: 2001,
    poster: null,
    description: null,
    genres: [],
    rating: null,
    inWatchlist: false,
    lists: [],
    ...over,
  };
}

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="search-params">{location.search}</p>;
}

function renderPage(initialEntry = "/search") {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <ToastProvider>
        <Routes>
          <Route
            path="/search"
            element={
              <>
                <SearchPage />
                <LocationProbe />
              </>
            }
          />
          <Route path="/settings" element={<p>settings page</p>} />
        </Routes>
      </ToastProvider>
    </MemoryRouter>
  );
}

const queryField = () => screen.getByLabelText("Search films and shows");

beforeEach(() => {
  window.localStorage.clear();
  getLists.mockResolvedValue({ lists: [WATCHLIST, SCIFI] });
  search.mockReset();
  search.mockResolvedValue([]);
  browseSearch.mockImplementation(async (type, params, signal) => ({
    results: await search(type, params.query ?? "", signal),
    page: params.page ?? 1,
    nextPage: null,
  }));
  getTrending.mockResolvedValue({ metas: [] });
  getCertifications.mockResolvedValue({
    region: "US",
    certifications: [
      { certification: "G", meaning: "All ages", order: 1 },
      { certification: "PG", meaning: "Parental guidance", order: 2 },
      { certification: "PG-13", meaning: "Parents strongly cautioned", order: 3 },
      { certification: "R", meaning: "Restricted", order: 4 },
    ],
  });
  addToList.mockResolvedValue(undefined as never);
  getWatchedTitles.mockResolvedValue({ movies: [], series: [] });
  getAllListItems.mockResolvedValue({ items: [] });
});

describe("SearchPage query handling", () => {
  it("searches once for a query typed a letter at a time", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.type(queryField(), "alien");

    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "alien", expect.any(AbortSignal)));
    // Both types, because the filter starts on All — and nothing for the four
    // prefixes typed on the way there.
    expect(search).toHaveBeenCalledWith("series", "alien", expect.any(AbortSignal));
    expect(search).toHaveBeenCalledTimes(2);
  });

  it("searches only the chosen type once the filter narrows", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=alien");
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));
    search.mockClear();

    await user.click(screen.getByRole("button", { name: "Films" }));

    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "alien", expect.any(AbortSignal)));
    expect(search).not.toHaveBeenCalledWith("series", "alien", expect.any(AbortSignal));
  });

  it("keeps the query in the URL, so a search survives a reload or a share", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.type(queryField(), "solaris");

    await waitFor(() => expect(screen.getByTestId("search-params").textContent).toBe("?q=solaris"));
  });

  it("offers somewhere to start before anything has been searched", () => {
    renderPage();

    expect(screen.getByRole("heading", { name: "Browse by genre" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Browse by decade" })).toBeInTheDocument();
    expect(screen.queryByText(/no results found/i)).not.toBeInTheDocument();
  });

  it("returns to browsing when the query is cleared", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPage("/search?q=solaris");
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    await user.clear(queryField());

    await waitFor(() => expect(screen.queryByText("Solaris")).not.toBeInTheDocument());
    expect(screen.getByRole("heading", { name: "Browse by genre" })).toBeInTheDocument();
  });

  it("says no results rather than leaving the grid empty", async () => {
    renderPage("/search?q=nothing at all");

    expect(await screen.findByText(/nothing found for/i)).toBeInTheDocument();
  });

  // #1302: a person's name finds their known-for titles, and Search says whose.
  it("says whose titles a person search found, and links their page", async () => {
    browseSearch.mockImplementation(async (type, params) => ({
      results: type === "movie" ? [result("Arrival")] : [],
      page: params.page ?? 1,
      nextPage: null,
      matchedPeople: [{ id: 137427, name: "Denis Villeneuve", photo: null }],
    }));
    renderPage("/search?q=villeneuve");

    expect(await screen.findByText("Arrival")).toBeInTheDocument();
    const line = screen.getByTestId("matched-people");
    expect(line).toHaveTextContent("Showing titles for Denis Villeneuve · Open their page");
    expect(screen.getByRole("link", { name: /open their page/i })).toHaveAttribute("href", "/person/137427");
  });

  it("names the first two people when a search matched several", async () => {
    browseSearch.mockImplementation(async (type, params) => ({
      results: type === "movie" ? [result("Inception")] : [],
      page: params.page ?? 1,
      nextPage: null,
      matchedPeople: [
        { id: 1, name: "Chris Nolan", photo: null },
        { id: 2, name: "Chris Pine", photo: null },
        { id: 3, name: "Chris Evans", photo: null },
      ],
    }));
    renderPage("/search?q=chris");

    expect(await screen.findByText("Inception")).toBeInTheDocument();
    expect(screen.getByTestId("matched-people")).toHaveTextContent("Showing titles for Chris Nolan and Chris Pine");
    expect(screen.getByRole("link", { name: "Chris Pine" })).toHaveAttribute("href", "/person/2");
    expect(screen.queryByText(/chris evans/i)).not.toBeInTheDocument();
  });

  it("says nothing about people when the query matched titles", async () => {
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPage("/search?q=solaris");

    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    expect(screen.queryByTestId("matched-people")).not.toBeInTheDocument();
  });

  // The results swap under you as you type, and nothing moves focus when they
  // do. Without a live region the outcome of a search is only discoverable by
  // going to look for it.
  it("announces the outcome of a search, not just the grid", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPage("/search?q=solaris");
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    const live = screen.getByRole("status", { name: /search status/i });
    expect(live).toHaveAttribute("aria-live", "polite");
    await waitFor(() => expect(live).toHaveTextContent(/showing 1 result/i));

    // Still the same region afterwards — one that unmounts announces nothing.
    search.mockResolvedValue([]);
    await user.type(queryField(), "zzz");
    await waitFor(() =>
      expect(screen.getByRole("status", { name: /search status/i })).toHaveTextContent(/nothing matched/i)
    );
  });

  it("names the missing TMDB key instead of blaming the search term, to the admin", async () => {
    account.isAdmin = true;
    search.mockRejectedValue(new Error("TMDB API key is not configured"));
    renderPage("/search?q=alien");

    expect(await screen.findByText("Search isn't on yet")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /add a tmdb key in settings/i })).toHaveAttribute(
      "href",
      "/settings?section=tmdb"
    );
  });

  // A friend can't set the key, and can't open the Settings section for it.
  it("tells anyone else who can turn search on, with no Settings link", async () => {
    account.isAdmin = false;
    search.mockRejectedValue(new Error("TMDB API key is not configured"));
    renderPage("/search?q=alien");

    expect(await screen.findByText("Whoever runs your Fetch can turn it on.")).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /tmdb/i })).not.toBeInTheDocument();
  });

  it("reports any other failure as a failure, not as an empty result set", async () => {
    search.mockRejectedValue(new Error("Network down"));
    renderPage("/search?q=alien");

    // The page says what happened, rather than settling into "no results" for
    // a search that never ran — and says it once: no toast on top of it.
    expect(await screen.findByText(/search failed/i)).toBeInTheDocument();
    expect(screen.getAllByText("Network down")).toHaveLength(1);
    expect(screen.queryByText(/no results found/i)).not.toBeInTheDocument();
    expect(screen.queryByText(/tmdb api key/i)).not.toBeInTheDocument();
  });

  it("goes back to offering the filters once a later search succeeds", async () => {
    const user = userEvent.setup();
    search.mockRejectedValue(new Error("Network down"));
    renderPage("/search?q=alien");
    await screen.findByText(/search failed/i);

    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    await user.type(queryField(), "s");

    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    expect(screen.queryByText(/search failed/i)).not.toBeInTheDocument();
  });

  it("ignores a slow search that lands after a newer one", async () => {
    const user = userEvent.setup();
    let releaseStale: () => void = () => {};
    const stalePending = new Promise<void>((resolve) => { releaseStale = resolve; });
    search
      .mockImplementationOnce(async () => { await stalePending; return [result("Stale Movie")]; })
      .mockImplementationOnce(async () => { await stalePending; return []; });

    renderPage("/search?q=alien");
    await waitFor(() => expect(search).toHaveBeenCalledTimes(2));

    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    await user.type(queryField(), "s");
    expect(await screen.findByText("Solaris")).toBeInTheDocument();

    releaseStale();
    await stalePending;
    await waitFor(() => expect(screen.getByText("Solaris")).toBeInTheDocument());
    expect(screen.queryByText("Stale Movie")).not.toBeInTheDocument();
  });
});

describe("SearchPage loading state", () => {
  // One deferred per media type: the "All" filter fires both, and `Promise.all`
  // only settles when the slower of the two does.
  function deferSearch() {
    const resolvers: Record<string, (hits: SearchResult[]) => void> = {};
    search.mockImplementation(
      (type) => new Promise<SearchResult[]>((resolve) => { resolvers[type] = resolve; })
    );
    return (movies: SearchResult[], series: SearchResult[]) => {
      resolvers.movie?.(movies);
      resolvers.series?.(series);
    };
  }

  it("fills the results region with a skeleton while the first search runs", async () => {
    const user = userEvent.setup();
    const release = deferSearch();
    renderPage();

    await user.type(queryField(), "solaris");

    // The frame this covers used to be blank: the intro state is gone the
    // moment a query is typed, the grid can't render until the response lands,
    // and the only thing left was a 16px spinner up in the filter row.
    expect(await screen.findByTestId("search-skeleton")).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: "Browse by genre" })).not.toBeInTheDocument();

    release([result("Solaris")], []);

    expect(await screen.findByText("Solaris")).toBeInTheDocument();
    expect(screen.queryByTestId("search-skeleton")).not.toBeInTheDocument();
  });

  it("marks the previous results stale during a re-search instead of passing them off as current", async () => {
    const user = userEvent.setup();
    search.mockResolvedValueOnce([result("Solaris")]).mockResolvedValueOnce([]);
    renderPage();

    await user.type(queryField(), "solaris");
    await screen.findByText("Solaris");

    deferSearch();
    await user.click(screen.getByRole("button", { name: "Films" }));

    const region = await screen.findByTestId("search-results");
    await waitFor(() => expect(region).toHaveAttribute("aria-busy", "true"));
    // Still on screen — blanking the page mid-search is what the skeleton is
    // for, and there is nothing to blank on the first search only.
    expect(within(region).getByText("Solaris")).toBeInTheDocument();
    expect(region.className).toContain("opacity-40");
    // No second skeleton stacked under a grid that is already the right shape.
    expect(screen.queryByTestId("search-skeleton")).not.toBeInTheDocument();
  });

  // #1070: the query panel is `z-sticky` (20), the same number as a card's
  // quick actions; isolating the results keeps every card under the panel.
  it("stacks the results in their own context, under the sticky query panel", async () => {
    const user = userEvent.setup();
    search.mockResolvedValueOnce([result("Solaris")]);
    renderPage();

    await user.type(queryField(), "solaris");
    await screen.findByText("Solaris");
    expect(screen.getByTestId("search-results")).toHaveClass("isolate");
  });
});

describe("SearchPage filters", () => {
  const HITS = [
    result("Solaris", { genres: ["Sci-Fi"], year: 1972, rating: 8.1 }),
    result("Sunshine", { genres: ["Sci-Fi", "Thriller"], year: 2007, rating: 7.2 }),
    result("Alien", { genres: ["Horror"], year: 1979, rating: 8.5 }),
  ];

  beforeEach(() => {
    search.mockImplementation(async (type) => (type === "movie" ? HITS : []));
  });

  /** The params of the most recent `browseSearch` for one media type. */
  const lastAsk = (type: "movie" | "series") =>
    browseSearch.mock.calls.filter(([t]) => t === type).at(-1)?.[1];

  // #515: the filters used to narrow the one page already fetched, so
  // "Horror, 1980–1989" filtered twenty results instead of searching.
  it("asks the server again with the genre, rather than filtering what it has", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=night");
    expect(await screen.findByText("Alien")).toBeInTheDocument();
    browseSearch.mockClear();

    await user.click(screen.getByRole("button", { name: /filters/i }));
    await user.selectOptions(screen.getByLabelText("Genre"), "Horror");

    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ query: "night", genre: "Horror", page: 1 }));
    expect(lastAsk("series")).toMatchObject({ query: "night", genre: "Horror" });
  });

  it("sends the year range and minimum rating as part of the question", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=night");
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /filters/i }));
    await user.type(screen.getByLabelText("Earliest year"), "1980");
    await user.type(screen.getByLabelText("Latest year"), "1989");
    await user.selectOptions(screen.getByLabelText("TMDB rating"), "7");

    await waitFor(() =>
      expect(lastAsk("movie")).toMatchObject({ yearMin: "1980", yearMax: "1989", ratingMin: "7" })
    );
  });

  // #1124: a half-typed year is not yet a question for TMDB — the filter
  // commits empty or once four digits make a whole year.
  it("asks nothing for '1', '19' or '199', and searches once the year is whole", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=night");
    await screen.findByText("Alien");
    browseSearch.mockClear();

    await user.click(screen.getByRole("button", { name: /filters/i }));
    await user.type(screen.getByLabelText("Earliest year"), "1999");

    // One browse for the whole year, none for the prefixes on the way.
    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ query: "night", yearMin: "1999" }));
    expect(browseSearch.mock.calls.filter(([t]) => t === "movie")).toHaveLength(1);
  });

  // #1124: a reversed range is refused out loud, not searched.
  it("refuses a From after To, with an inline error, and does not search the pair", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=night");
    await screen.findByText("Alien");
    await user.click(screen.getByRole("button", { name: /filters/i }));
    await user.type(screen.getByLabelText("Earliest year"), "2010");
    // From commits on its own while To is still empty.
    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ yearMin: "2010" }));
    browseSearch.mockClear();

    await user.type(screen.getByLabelText("Latest year"), "2000");

    const error = await screen.findByText("From must not be after To.");
    expect(error).toHaveAttribute("role", "alert");
    expect(browseSearch).not.toHaveBeenCalled();
  });

  // The drafts follow the filters, not just the keyboard: a Clear made
  // elsewhere must leave the inputs empty, not holding the old year.
  it("empties the year inputs when the filters are cleared elsewhere", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=sci");
    await screen.findByText("Alien");
    await user.click(screen.getByRole("button", { name: /filters/i }));
    await user.type(screen.getByLabelText("Earliest year"), "1999");
    expect((screen.getByLabelText("Earliest year") as HTMLInputElement).value).toBe("1999");

    await user.click(screen.getByRole("button", { name: /^clear filters$/i }));

    await waitFor(() =>
      expect((screen.getByLabelText("Earliest year") as HTMLInputElement).value).toBe("")
    );
  });

  it("browses on filters alone, with nothing typed", async () => {
    renderPage("/search?genre=Horror&yearMin=1980&yearMax=1989");

    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(lastAsk("movie")).toMatchObject({ query: "", genre: "Horror", yearMin: "1980", yearMax: "1989" });
  });

  // #1312: TMDB filters by service only on /discover, so it is a browse-only filter.
  it("browses by streaming service with nothing typed, and keeps it in the URL", async () => {
    const user = userEvent.setup();
    renderPage("/search?genre=Horror");
    await screen.findByText("Alien");

    // An active filter opens the panel on arrival.
    await user.selectOptions(screen.getByLabelText("Streaming on"), "netflix");

    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ query: "", provider: "netflix" }));
    expect(screen.getByTestId("search-params").textContent).toContain("provider=netflix");
  });

  it("disables the service filter while a query is typed, says why, and doesn't send it", async () => {
    renderPage("/search?q=night&provider=netflix");
    await screen.findByText("Alien");

    const select = screen.getByLabelText("Streaming on");
    expect(select).toBeDisabled();
    expect(select).toHaveAccessibleDescription("Clear the search to filter by service");
    expect(lastAsk("movie")?.provider).toBeUndefined();
  });

  // #1310: age ratings are a /discover/movie filter, films only.
  it("browses films up to an age rating with nothing typed, and keeps it in the URL", async () => {
    const user = userEvent.setup();
    renderPage("/search?filter=movie&genre=Horror");
    await screen.findByText("Alien");

    const select = await screen.findByLabelText("Age rating");
    expect(within(select).getByRole("option", { name: "Up to PG-13" })).toHaveAttribute("title", "Parents strongly cautioned");
    await user.selectOptions(select, "Up to PG-13");

    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ query: "", certification: "PG-13" }));
    expect(screen.getByTestId("search-params").textContent).toContain("cert=PG-13");
  });

  it("disables the age rating for All and Shows, says why, and doesn't send it", async () => {
    renderPage("/search?genre=Horror&cert=PG-13");
    await screen.findByText("Alien");

    const select = await screen.findByLabelText("Age rating");
    expect(select).toBeDisabled();
    expect(select).toHaveAccessibleDescription("Age ratings filter films only");
    expect(lastAsk("movie")?.certification).toBeUndefined();
  });

  it("disables the age rating while a query is typed", async () => {
    renderPage("/search?filter=movie&q=night&cert=PG-13");
    await screen.findByText("Alien");

    const select = await screen.findByLabelText("Age rating");
    expect(select).toBeDisabled();
    expect(select).toHaveAccessibleDescription("Clear the search to filter by age rating");
    expect(lastAsk("movie")?.certification).toBeUndefined();
  });

  it("drops an age rating the region doesn't have, and keeps the other filters", async () => {
    // A link made on a GB account (15) opened on a US one.
    renderPage("/search?filter=movie&genre=Horror&cert=15");
    await screen.findByText("Alien");

    await waitFor(() => expect(screen.getByTestId("search-params").textContent).not.toContain("cert="));
    expect(screen.getByTestId("search-params").textContent).toContain("genre=Horror");
    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ genre: "Horror" }));
    expect(lastAsk("movie")?.certification).toBeFalsy();
  });

  it("asks for the ratings again when Filters is opened after a failed lookup", async () => {
    const user = userEvent.setup();
    getCertifications.mockRejectedValueOnce(new Error("offline"));
    renderPage("/search?filter=movie&genre=Horror");
    await screen.findByText("Alien");
    await waitFor(() => expect(getCertifications).toHaveBeenCalledTimes(1));
    expect(screen.queryByLabelText("Age rating")).not.toBeInTheDocument();

    // Closed, then opened again.
    await user.click(screen.getByRole("button", { name: /^Filters/, expanded: true }));
    await user.click(screen.getByRole("button", { name: /^Filters/, expanded: false }));

    expect(await screen.findByLabelText("Age rating")).toBeInTheDocument();
    expect(getCertifications).toHaveBeenCalledTimes(2);
  });

  it("hides the age rating when the region has none", async () => {
    getCertifications.mockResolvedValue({ region: "ZZ", certifications: [] });
    renderPage("/search?filter=movie&genre=Horror");
    await screen.findByText("Alien");

    await waitFor(() => expect(getCertifications).toHaveBeenCalled());
    expect(screen.queryByLabelText("Age rating")).not.toBeInTheDocument();
  });

  // #1311
  it("browses by original language and length with nothing typed, and keeps both in the URL", async () => {
    const user = userEvent.setup();
    renderPage("/search?genre=Horror");
    await screen.findByText("Alien");

    await user.selectOptions(screen.getByLabelText("Original language"), "Korean");
    await user.selectOptions(screen.getByLabelText("Length"), "Under 1 hour");

    await waitFor(() =>
      expect(lastAsk("movie")).toMatchObject({ query: "", language: "ko", runtimeMax: 60 })
    );
    expect(lastAsk("movie")?.runtimeMin).toBeUndefined();
    const params = screen.getByTestId("search-params").textContent;
    expect(params).toContain("language=ko");
    expect(params).toContain("length=under60");
  });

  it("sends the language with a query, but disables the length and doesn't send it", async () => {
    renderPage("/search?q=night&language=ja&length=over120");
    await screen.findByText("Alien");

    expect(screen.getByLabelText("Original language")).toBeEnabled();
    const length = screen.getByLabelText("Length");
    expect(length).toBeDisabled();
    expect(length).toHaveAccessibleDescription("Clear the search to filter by length");
    expect(lastAsk("movie")).toMatchObject({ query: "night", language: "ja" });
    expect(lastAsk("movie")?.runtimeMin).toBeUndefined();
    expect(lastAsk("movie")?.runtimeMax).toBeUndefined();
  });

  it("starts a real browse from a genre on the empty page", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(screen.getByRole("button", { name: "Horror" }));

    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(lastAsk("movie")).toMatchObject({ genre: "Horror" });
    expect(screen.getByTestId("search-params").textContent).toBe("?genre=Horror");
  });

  it("starts a decade browse the same way", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(screen.getByRole("button", { name: "1980s" }));

    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ yearMin: "1980", yearMax: "1989" }));
  });

  it("has one sort control, and sorting drops nothing", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=sci");
    expect(await screen.findByText("Alien")).toBeInTheDocument();

    expect(screen.getAllByRole("combobox", { name: /sort/i })).toHaveLength(1);
    await user.selectOptions(screen.getByRole("combobox", { name: /sort/i }), "title");

    await waitFor(() => {
      const titles = screen.getAllByRole("button", { name: /^Open details for/ }).map((el) =>
        el.getAttribute("aria-label")?.replace("Open details for ", "")
      );
      expect(titles).toEqual(["Alien", "Solaris", "Sunshine"]);
    });
  });

  // #1123: a text query is sorted over what has loaded, and the page says so —
  // never a browse, which the server sorts.
  it("says the sort covers the results loaded so far, for a sorted text query only", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=sci");
    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.queryByText("Sorted within the results loaded so far.")).not.toBeInTheDocument();

    await user.selectOptions(screen.getByRole("combobox", { name: /sort/i }), "rating");

    expect(await screen.findByText("Sorted within the results loaded so far.")).toBeInTheDocument();
  });

  it("clears the filters without clearing the search", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=sci&genre=Horror&provider=netflix&language=ja&length=under30");
    await screen.findByText("Alien");

    await user.click(screen.getByRole("button", { name: /^clear filters$/i }));

    await waitFor(() => expect(screen.getByTestId("search-params").textContent).toBe("?q=sci"));
    await waitFor(() => expect(lastAsk("movie")).toMatchObject({ query: "sci", genre: "" }));
  });

  it("offers a way out when the filters, not the query, emptied the page", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async () => []);
    renderPage("/search?q=sci&genre=Western");

    expect(await screen.findByText(/nothing found for/i)).toBeInTheDocument();
    search.mockImplementation(async (type) => (type === "movie" ? HITS : []));
    await user.click(screen.getByRole("button", { name: /clear all filters/i }));

    expect(await screen.findByText("Alien")).toBeInTheDocument();
  });
});

describe("SearchPage paging", () => {
  it("loads the next page from where each media type left off, and appends it", async () => {
    const user = userEvent.setup();
    browseSearch.mockImplementation(async (type, params) => {
      const page = params.page ?? 1;
      if (type === "series") return { results: [], page, nextPage: null };
      return page === 1
        ? { results: [result("Alien")], page: 1, nextPage: 4 }
        : { results: [result("Aliens")], page, nextPage: null };
    });
    renderPage("/search?q=alien&filter=movie");
    expect(await screen.findByText("Alien")).toBeInTheDocument();
    expect(screen.getByText(/1 result so far/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Show more" }));

    expect(await screen.findByText("Aliens")).toBeInTheDocument();
    expect(screen.getByText("Alien")).toBeInTheDocument();
    expect(browseSearch).toHaveBeenLastCalledWith("movie", expect.objectContaining({ page: 4 }), expect.any(AbortSignal));
    // TMDB said there is nothing after that.
    expect(screen.queryByRole("button", { name: "Show more" })).not.toBeInTheDocument();
  });

  // #1123: TMDB cannot sort a text search, so each page loaded is sorted on
  // its own and lands below the rows already read — "Show more" must not
  // reshuffle what is on screen.
  it("appends a sorted page below the rows already shown, without reshuffling them", async () => {
    const user = userEvent.setup();
    browseSearch.mockImplementation(async (type, params) => {
      const page = params.page ?? 1;
      if (type === "series") return { results: [], page, nextPage: null };
      return page === 1
        ? { results: [result("Solaris", { rating: 8.1 }), result("Sunshine", { rating: 7.2 })], page: 1, nextPage: 4 }
        : { results: [result("Alien", { rating: 8.5 })], page, nextPage: null };
    });
    renderPage("/search?q=sci&filter=movie&sort=rating");

    expect(await screen.findByText("Sunshine")).toBeInTheDocument();
    const order = () =>
      screen.getAllByRole("button", { name: /^Open details for/ }).map((el) =>
        el.getAttribute("aria-label")?.replace("Open details for ", "")
      );
    // The first batch is sorted on its own.
    expect(order()).toEqual(["Solaris", "Sunshine"]);

    await user.click(screen.getByRole("button", { name: "Show more" }));

    // The new page lands below, itself sorted, even though Alien outrates
    // both rows already read.
    await waitFor(() => expect(order()).toEqual(["Solaris", "Sunshine", "Alien"]));
    expect(screen.getByText("Sorted within the results loaded so far.")).toBeInTheDocument();
  });
});

describe("SearchPage browse state", () => {
  it("remembers a search that found something, and offers it again", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPage("/search?q=solaris");
    await screen.findByText("Solaris");

    await user.clear(queryField());
    const recent = await screen.findByRole("button", { name: "solaris" });
    await user.click(recent);

    await waitFor(() => expect(screen.getByTestId("search-params").textContent).toBe("?q=solaris"));
  });

  it("shows what is trending, as the same cards a search draws", async () => {
    getTrending.mockImplementation(async (type) => ({
      metas: type === "movie" ? [{ id: "tt1", type: "movie", name: "Dune", year: 2021, rating: 8 }] : [],
    }));
    renderPage();

    // #1124: the section passes through a skeleton on the way to the row,
    // so wait for the row itself, then check the heading of the section
    // it landed in.
    expect(await screen.findByRole("button", { name: "Open details for Dune" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Trending this week" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Add Dune to a list" })).toBeInTheDocument();
  });

  // #1070: the browse view draws the same cards as the results, so it is
  // isolated too, keeping them under the sticky query panel.
  it("stacks the trending cards in their own context, under the sticky query panel", async () => {
    getTrending.mockImplementation(async (type) => ({
      metas: type === "movie" ? [{ id: "tt1", type: "movie", name: "Dune", year: 2021, rating: 8 }] : [],
    }));
    renderPage();

    await screen.findByRole("button", { name: "Open details for Dune" });
    const section = screen.getByRole("heading", { name: "Trending this week" }).closest("section");
    expect(section?.parentElement).toHaveClass("isolate");
  });

  // Trending rows carry no membership of their own, so a title already on the
  // watchlist would otherwise offer "Add" and carry no list mark.
  it("marks a trending title that is already on the watchlist", async () => {
    getTrending.mockImplementation(async (type) => ({
      metas: type === "movie" ? [{ id: "tt1", type: "movie", name: "Dune", year: 2021, rating: 8 }] : [],
    }));
    getAllListItems.mockResolvedValue({
      items: [
        { listId: WATCHLIST.id, type: "movie", imdbId: "tt1", addedAt: "2026-01-01T00:00:00.000Z", metadata: null },
        // The same id as a show is a different title.
        { listId: SCIFI.id, type: "series", imdbId: "tt1", addedAt: "2026-01-01T00:00:00.000Z", metadata: null },
      ],
    });
    renderPage();

    expect(await screen.findByText("In Watchlist")).toBeInTheDocument();
    expect(screen.queryByText(/Sci-Fi Night/)).not.toBeInTheDocument();
    const actions = screen.getByRole("group", { name: "Quick actions for Dune" });
    expect(within(actions).getByRole("button", { name: "Remove Dune from Watchlist" })).toBeInTheDocument();
  });

  // #1124: the section promises what is coming rather than appearing with a
  // jump, and both calls failing is the only dead end — a Retry.
  it("shows trending skeletons under the heading until trending loads", async () => {
    const resolvers: ((value: { metas: [] }) => void)[] = [];
    getTrending.mockImplementation(() => new Promise<{ metas: [] }>((resolve) => { resolvers.push(resolve); }));
    renderPage();

    expect(await screen.findByRole("heading", { name: "Trending this week" })).toBeInTheDocument();
    expect(screen.getByTestId("trending-skeleton")).toBeInTheDocument();

    resolvers.forEach((resolve) => resolve({ metas: [] }));
    await waitFor(() => expect(screen.queryByTestId("trending-skeleton")).not.toBeInTheDocument());
  });

  it("offers a Retry when both trending calls fail, and a successful retry shows the row", async () => {
    const user = userEvent.setup();
    getTrending.mockRejectedValue(new Error("TMDB down"));
    renderPage();

    expect(await screen.findByRole("button", { name: "Retry" })).toBeInTheDocument();
    expect(screen.getByText("Trending could not be loaded.")).toBeInTheDocument();

    getTrending.mockImplementation(async (type) => ({
      metas: type === "movie" ? [{ id: "tt1", type: "movie", name: "Dune", year: 2021, rating: 8 }] : [],
    }));
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("button", { name: "Open details for Dune" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });

  // One type failing alone is not a failure: the other still shows.
  it("still shows the movies when only the series trending call fails", async () => {
    getTrending.mockImplementation(async (type) => {
      if (type === "series") throw new Error("TMDB down");
      return { metas: [{ id: "tt1", type: "movie", name: "Dune", year: 2021, rating: 8 }] };
    });
    renderPage();

    expect(await screen.findByRole("button", { name: "Open details for Dune" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });
});

describe("SearchPage list membership", () => {
  beforeEach(() => {
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
  });

  const openAddMenu = async (user: ReturnType<typeof userEvent.setup>) => {
    renderPage("/search?q=solaris");
    await screen.findByText("Solaris");
    await user.click(screen.getByRole("button", { name: "Add Solaris to a list" }));
    return within(screen.getByRole("group", { name: "Add Solaris to a list" }));
  };

  // #1089: what has been watched, from the same `/watch/titles` Discover reads.
  it("marks a result already watched", async () => {
    const { resetDataCacheForTests } = await import("../utils/dataCache");
    resetDataCacheForTests();
    getWatchedTitles.mockResolvedValue({ movies: ["tt-solaris"], series: [] });
    renderPage("/search?q=solaris");

    await screen.findByText("Solaris");
    expect(await screen.findByText("Watched")).toBeInTheDocument();
    expect(getWatchedTitles).toHaveBeenCalledTimes(1);
  });

  it("puts a result on the watchlist from its quick actions", async () => {
    const user = userEvent.setup();
    renderPage("/search?q=solaris");
    await screen.findByText("Solaris");

    const actions = await screen.findByRole("group", { name: "Quick actions for Solaris" });
    await user.click(within(actions).getByRole("button", { name: "Add Solaris to Watchlist" }));

    expect(addToList).toHaveBeenCalledWith(WATCHLIST.id, { type: "movie", imdbId: "tt-solaris", title: "Solaris" });
    expect(await screen.findByText("In Watchlist")).toBeInTheDocument();
  });

  it("adds to the chosen list and shows the membership on the card", async () => {
    const user = userEvent.setup();
    const menu = await openAddMenu(user);

    await user.click(menu.getByRole("button", { name: "Sci-Fi Night" }));

    expect(addToList).toHaveBeenCalledWith(SCIFI.id, {
      type: "movie",
      imdbId: "tt-solaris",
      title: "Solaris",
    });
    expect(await screen.findByText(/Added "Solaris" to Sci-Fi Night/)).toBeInTheDocument();
    expect(await screen.findByText("In Sci-Fi Night")).toBeInTheDocument();
  });

  it("leaves the card unchanged when the add fails", async () => {
    const user = userEvent.setup();
    addToList.mockRejectedValue(new Error("Unable to add item"));
    const menu = await openAddMenu(user);

    await user.click(menu.getByRole("button", { name: "Sci-Fi Night" }));

    expect(await screen.findByText(/Couldn't add "Solaris" \(Unable to add item\)/)).toBeInTheDocument();
    expect(screen.queryByText("In Sci-Fi Night")).not.toBeInTheDocument();
  });

  // The same control the title panel uses: a list the title is in is ticked,
  // and choosing it again takes the title back out — with an Undo.
  it("takes a title back out of a list it is already in", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) =>
      type === "movie" ? [result("Solaris", { lists: [SCIFI.id] })] : []
    );
    vi.mocked(api.removeFromList).mockResolvedValue(undefined as never);
    const menu = await openAddMenu(user);

    const already = menu.getByRole("button", { name: "Sci-Fi Night" });
    expect(already).toHaveAttribute("aria-pressed", "true");

    await user.click(already);
    expect(api.removeFromList).toHaveBeenCalledWith(SCIFI.id, { type: "movie", imdbId: "tt-solaris" });
    expect(addToList).not.toHaveBeenCalled();
    expect(await screen.findByText(/Removed "Solaris" from Sci-Fi Night/)).toBeInTheDocument();
    expect(screen.queryByText("In Sci-Fi Night")).not.toBeInTheDocument();
  });

  it("creates a list and adds the title to it in one go", async () => {
    const user = userEvent.setup();
    createList.mockResolvedValue({
      list: { id: "l-new", name: "Tarkovsky", kind: "custom", itemCount: 0 },
    });
    const menu = await openAddMenu(user);

    await user.click(menu.getByRole("button", { name: /new list/i }));
    await user.type(menu.getByLabelText("New list name"), "Tarkovsky");
    await user.click(menu.getByRole("button", { name: "Add" }));

    expect(createList).toHaveBeenCalledWith("Tarkovsky");
    expect(addToList).toHaveBeenCalledWith("l-new", {
      type: "movie",
      imdbId: "tt-solaris",
      title: "Solaris",
    });
    expect(await screen.findByText(/Created "Tarkovsky" and added "Solaris"/)).toBeInTheDocument();
  });

  // The create and the add are two calls: a list that was made must stay in the
  // menu even when the add behind it fails, or retrying makes a second list.
  it("keeps a created list when the add into it fails", async () => {
    const user = userEvent.setup();
    createList.mockResolvedValue({
      list: { id: "l-new", name: "Tarkovsky", kind: "custom", itemCount: 0 },
    });
    addToList.mockRejectedValue(new Error("list is full"));
    const menu = await openAddMenu(user);

    await user.click(menu.getByRole("button", { name: /new list/i }));
    await user.type(menu.getByLabelText("New list name"), "Tarkovsky");
    await user.click(menu.getByRole("button", { name: "Add" }));

    expect(
      await screen.findByText(/Created "Tarkovsky", but couldn't add "Solaris" \(list is full\)/)
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Add Solaris to a list" }));
    expect(
      within(screen.getByRole("group", { name: "Add Solaris to a list" })).getByRole("button", {
        name: "Tarkovsky",
      })
    ).toBeInTheDocument();
    expect(createList).toHaveBeenCalledTimes(1);
  });

  it("says so when the list itself couldn't be created", async () => {
    const user = userEvent.setup();
    createList.mockRejectedValue(new Error("Name already taken"));
    const menu = await openAddMenu(user);

    await user.click(menu.getByRole("button", { name: /new list/i }));
    await user.type(menu.getByLabelText("New list name"), "Watchlist");
    await user.click(menu.getByRole("button", { name: "Add" }));

    expect(await screen.findByText("Name already taken")).toBeInTheDocument();
    expect(addToList).not.toHaveBeenCalled();
  });

  it("reports lists it couldn't load, instead of showing an empty menu as the answer", async () => {
    const user = userEvent.setup();
    getLists.mockRejectedValue(new Error("Lists unavailable"));
    const menu = await openAddMenu(user);

    expect(await screen.findByText("Lists unavailable")).toBeInTheDocument();
    expect(menu.getByText(/no lists yet/i)).toBeInTheDocument();
  });

  it("closes the add menu on Escape", async () => {
    const user = userEvent.setup();
    await openAddMenu(user);

    await user.keyboard("{Escape}");

    await waitFor(() =>
      expect(screen.queryByRole("group", { name: "Add Solaris to a list" })).not.toBeInTheDocument()
    );
    expect(screen.getByRole("button", { name: "Add Solaris to a list" })).toHaveFocus();
  });
});
