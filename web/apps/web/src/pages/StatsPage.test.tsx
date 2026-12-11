import { act, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router";
import userEvent from "@testing-library/user-event";
import { beforeEach, afterEach, describe, expect, it, vi } from "vitest";
import type { DetailedWatchStats, WatchPattern, WatchStats, YearInReviewStats } from "../api";
import { StatsPage } from "./StatsPage";
import { cacheKeys } from "../utils/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getWatchStats: vi.fn(),
      getDetailedStats: vi.fn(),
      getYearInReview: vi.fn(),
      getWatchHistoryMonths: vi.fn(),
      getWatchPattern: vi.fn(),
    },
  };
});

// The panel is the shell's; what matters here is that a poster asks for it.
const openTitle = vi.hoisted(() => vi.fn());
const titleClose = vi.hoisted(() => ({ current: null as ((event: { wrote: boolean }) => void) | null }));
vi.mock("../components/media-detail/titlePanel", () => ({
  useTitlePanel: () => ({ openTitle, current: null }),
  useOnTitleClose: (handler: (event: { wrote: boolean }) => void) => {
    titleClose.current = handler;
  },
}));

const { api } = await import("../api");
const getWatchStats = vi.mocked(api.getWatchStats);
const getDetailedStats = vi.mocked(api.getDetailedStats);
const getYearInReview = vi.mocked(api.getYearInReview);
const getWatchHistoryMonths = vi.mocked(api.getWatchHistoryMonths);
const getWatchPattern = vi.mocked(api.getWatchPattern);

const CURRENT_YEAR = new Date().getFullYear();

// A profile with history. The zeroed version below is its own case now: with
// nothing watched the page is an empty state and never renders the panels these
// tests are about.
const summary: WatchStats = { totalMovies: 12, totalEpisodes: 40, totalPlays: 52, playsThisWeek: 3 };
const noHistory: WatchStats = { totalMovies: 0, totalEpisodes: 0, totalPlays: 0, playsThisWeek: 0 };
const detailed: DetailedWatchStats = {
  monthly: [],
  genreDistribution: [],
  currentStreak: 0,
  longestStreak: 0,
  topRated: [],
};
const yearReview = (year: number): YearInReviewStats => ({
  year,
  totalMovies: 0,
  totalEpisodes: 0,
  totalRuntimeMinutes: 0,
  topGenres: [],
  // A 9 out of ten, which the panel has to draw as 4.5 out of five.
  topRated: [{ imdbId: "tt1", name: "Heat", type: "movie", rating: 9, poster: null }],
  busiestMonth: null,
  busiestMonthCount: 0,
});

const renderPage = () =>
  render(
    <MemoryRouter>
      <StatsPage />
    </MemoryRouter>
  );

describe("StatsPage — Year in Review", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  const yearPicker = () => screen.getByLabelText("Year in review: year") as HTMLSelectElement;
  // The picker renders after the request for the year resolves, a tick after the call
  // itself, so a test that just waited for the call waits for the picker too.
  const findYearPicker = async () => (await screen.findByLabelText("Year in review: year")) as HTMLSelectElement;

  it("opens on the year you are in, not the one that just ended", async () => {
    renderPage();

    await waitFor(() => expect(getYearInReview).toHaveBeenCalled());
    expect(getYearInReview).toHaveBeenCalledWith(CURRENT_YEAR);
    expect((await findYearPicker()).value).toBe(String(CURRENT_YEAR));
  });

  it("lists the current year first and still offers the earlier ones", async () => {
    renderPage();

    await waitFor(() => expect(getYearInReview).toHaveBeenCalled());
    const options = Array.from((await findYearPicker()).options).map((option) => option.value);
    expect(options[0]).toBe(String(CURRENT_YEAR));
    expect(options).toContain(String(CURRENT_YEAR - 1));
  });

  it("shows your own ratings on the five-star scale", async () => {
    // Your rating, unlike the TMDB community score elsewhere on the page.
    renderPage();

    await waitFor(() => expect(getYearInReview).toHaveBeenCalled());
    expect(await screen.findByRole("img", { name: "Your rating: 4.5 out of 5" })).toBeInTheDocument();
  });

  it("offers every year with history, however long ago", async () => {
    getWatchHistoryMonths.mockResolvedValue([
      { month: `${CURRENT_YEAR}-01`, events: 4 },
      { month: "2009-06", events: 2 },
    ]);
    renderPage();

    await waitFor(() =>
      expect(Array.from(yearPicker().options).map((option) => option.value)).toContain("2009")
    );
    const options = Array.from(yearPicker().options).map((option) => Number(option.value));
    expect(options).toEqual([...options].sort((a, b) => b - a));
  });

  it("loads the year the reader picks", async () => {
    renderPage();
    await waitFor(() => expect(getYearInReview).toHaveBeenCalled());

    await userEvent.selectOptions(await findYearPicker(), String(CURRENT_YEAR - 1));

    await waitFor(() => expect(getYearInReview).toHaveBeenCalledWith(CURRENT_YEAR - 1));
    expect(yearPicker().value).toBe(String(CURRENT_YEAR - 1));
  });
});

describe("StatsPage — a profile with no history", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(noHistory);
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
  });


  // Four zero tiles, a flat chart and "No badges earned yet" is a screen that
  // reads as broken. It is the expected state for a new profile, and the page
  // has to say so and point somewhere.
  it("explains the emptiness and offers a way out of it", async () => {
    renderPage();

    expect(await screen.findByText(/nothing watched yet/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /find something to watch/i })).toHaveAttribute("href", "/search");
  });

  it("shows none of the zeroed panels", async () => {
    renderPage();
    await screen.findByText(/nothing watched yet/i);

    expect(screen.queryByLabelText("Year in review: year")).not.toBeInTheDocument();
    expect(screen.queryByText(/no badges earned yet/i)).not.toBeInTheDocument();
  });

  // #976: a warm-up can land after the first render (no cached value, so the
  // skeleton) and before the load effect, which then sees both keys fresh.
  // Skipping there left the skeleton up for good.
  it("does not stay on its skeleton when the cache fills between render and load", async () => {
    const { writeCache } = await import("../utils/dataCache");
    // Rendered after the page, so its render runs after the page's and before
    // either's effects — the window the warm-up lands in.
    function WarmUpLands() {
      writeCache(cacheKeys.statsSummary, noHistory);
      writeCache(cacheKeys.statsDetailed, detailed);
      return null;
    }
    render(
      <MemoryRouter>
        <StatsPage />
        <WarmUpLands />
      </MemoryRouter>
    );

    expect(await screen.findByText(/nothing watched yet/i)).toBeInTheDocument();
  });

  // The empty state is about having watched nothing, not about the request
  // failing — a load error still has to report itself.
  it("reports a failed load instead", async () => {
    getWatchStats.mockRejectedValue(new Error("Stats unavailable"));
    renderPage();

    expect(await screen.findByRole("alert")).toHaveTextContent("Stats unavailable");
    expect(screen.queryByText(/nothing watched yet/i)).not.toBeInTheDocument();
  });
});

// #521: the page was a dead end — nothing on it was clickable.
describe("StatsPage — everything leads somewhere", () => {
  const rich: DetailedWatchStats = {
    monthly: [
      { month: "2026-02", movies: 0, episodes: 142 },
      { month: "2026-03", movies: 3, episodes: 0 },
      { month: "2026-04", movies: 1, episodes: 12 },
    ],
    genreDistribution: [{ genre: "Science Fiction", count: 9 }, { genre: "Drama", count: 4 }],
    currentStreak: 2,
    longestStreak: 9,
    topRated: [{ imdbId: "tt-heat", name: "Heat", type: "movie", rating: 8.3, poster: null }],
  };
  const richYear = (year: number): YearInReviewStats => ({
    year,
    totalMovies: 4,
    totalEpisodes: 154,
    totalRuntimeMinutes: 6_000,
    topGenres: [{ genre: "Crime", count: 30 }],
    topRated: [{ imdbId: "tt-ronin", name: "Ronin", type: "movie", rating: 9, poster: null }],
    mostWatched: [{ imdbId: "tt-svu", type: "series", name: "Law & Order: SVU", poster: null, plays: 142 }],
    busiestMonth: 1,
    busiestMonthCount: 142,
  });

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue(rich);
    getYearInReview.mockImplementation(async (year: number) => richYear(year));
  });

  it("is called what the navigation calls it", async () => {
    renderPage();
    await screen.findByRole("heading", { name: `${CURRENT_YEAR} in review` });
    expect(screen.getByRole("heading", { level: 1, name: "Stats" })).toBeInTheDocument();
  });

  it("leads with the year, said as a sentence, before anything else on the page", async () => {
    renderPage();

    const year = await screen.findByRole("heading", { name: `${CURRENT_YEAR} in review` });
    expect(await screen.findByText("4 films and 154 episodes.")).toBeInTheDocument();
    const chart = screen.getByRole("heading", { name: "Last 12 months" });
    expect(year.compareDocumentPosition(chart) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it("opens a title from every poster on the page", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Open details for Law & Order: SVU" }));
    expect(openTitle).toHaveBeenLastCalledWith(expect.objectContaining({ imdbId: "tt-svu", type: "series" }));

    await user.click(screen.getByRole("button", { name: "Open details for Ronin" }));
    expect(openTitle).toHaveBeenLastCalledWith(expect.objectContaining({ imdbId: "tt-ronin", type: "movie" }));

    await user.click(screen.getByRole("button", { name: "Open details for Heat" }));
    expect(openTitle).toHaveBeenLastCalledWith(expect.objectContaining({ imdbId: "tt-heat", type: "movie" }));
  });

  it("opens History on a genre, not the Shelf's list items, from the all-time list and from the year's (#1102)", async () => {
    renderPage();

    expect(await screen.findByRole("link", { name: /^Science Fiction, 9 watched\./ })).toHaveAttribute(
      "href",
      "/history?genre=Science+Fiction"
    );
    // The year on screen is the current one, so no month: the list starts there.
    expect(await screen.findByRole("link", { name: /^Crime, 30 watched this year\./ })).toHaveAttribute(
      "href",
      "/history?genre=Crime"
    );
  });

  it("opens History at a month, from the chart and from the busiest month", async () => {
    renderPage();

    // A month with only films has a column of its own to read, and a name
    // that says so.
    const march = await screen.findByRole("link", { name: /^March 2026: 0 episodes, 3 films\. Open in History$/ });
    expect(march).toHaveAttribute("href", "/history?month=2026-03");
    expect(screen.getByRole("link", { name: /^February 2026: 142 episodes, 0 films/ })).toHaveAttribute(
      "href",
      "/history?month=2026-02"
    );
    expect(await screen.findByRole("link", { name: "February" })).toHaveAttribute(
      "href",
      `/history?month=${CURRENT_YEAR}-02`
    );
  });

  it("draws your rating as stars and a community score as a labelled number", async () => {
    renderPage();

    expect(await screen.findByRole("img", { name: "Your rating: 4.5 out of 5" })).toBeInTheDocument();
    expect(screen.getByRole("img", { name: "TMDB: Rated 8.3 out of 10" })).toHaveTextContent("TMDB 8.3");
  });

  it("captions posters in words, not with the API's type", async () => {
    renderPage();
    await screen.findByRole("button", { name: "Open details for Heat" });

    expect(screen.queryByText("movie")).toBeNull();
    expect(screen.queryByText("series")).toBeNull();
    expect(screen.getByText("Show · 142 episodes")).toBeInTheDocument();
  });
});

describe("StatsPage — a refresh that fails", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  it("says a refresh failed on a profile with nothing watched yet, too", async () => {
    getWatchStats.mockResolvedValue(noHistory);
    renderPage();
    await screen.findByText("Nothing watched yet");

    getWatchStats.mockRejectedValueOnce(new Error("offline"));
    await act(async () => {
      titleClose.current?.({ wrote: true });
    });

    expect(await screen.findByText(/couldn't refresh your stats/i)).toBeInTheDocument();
    expect(screen.getByText("Nothing watched yet")).toBeInTheDocument();
  });

  it("says older years couldn't be listed, and asks again on Retry", async () => {
    getWatchHistoryMonths
      .mockRejectedValueOnce(new Error("offline"))
      .mockResolvedValueOnce([{ month: "2009-06", events: 2 }]);
    renderPage();

    await userEvent.click(await screen.findByRole("button", { name: "Retry" }));

    await waitFor(() =>
      expect(Array.from((screen.getByLabelText("Year in review: year") as HTMLSelectElement).options).map((o) => o.value)).toContain("2009")
    );
    expect(screen.queryByText(/older years with history/i)).not.toBeInTheDocument();
  });

  it("keeps the figures on screen and says the refresh failed, with Retry", async () => {
    renderPage();
    const picker = await screen.findByLabelText("Year in review: year");

    getWatchStats.mockRejectedValueOnce(new Error("offline"));
    await act(async () => {
      titleClose.current?.({ wrote: true });
    });

    const refreshError = await screen.findByText(/couldn't refresh your stats/i);
    expect(picker).toBeInTheDocument();

    // The Retry beside that message, not the year summary's own.
    const row = refreshError.closest("[role=alert]") ?? refreshError.parentElement!;
    await userEvent.click(within(row as HTMLElement).getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(screen.queryByText(/couldn't refresh your stats/i)).not.toBeInTheDocument());
  });
});

describe("StatsPage tells the truth", () => {
  const thisMonth = (() => {
    const now = new Date();
    return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}`;
  })();

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  // A month that has barely begun is not "down 12 on last month".
  it("says the month in progress is so far, with no comparison", async () => {
    getDetailedStats.mockResolvedValue({
      ...detailed,
      monthly: [
        { month: "2000-01", movies: 10, episodes: 20 },
        { month: thisMonth, movies: 1, episodes: 2 },
      ],
    });
    renderPage();

    expect(await screen.findByText("3 watches so far this month")).toBeInTheDocument();
    expect(screen.queryByText(/vs last month/)).not.toBeInTheDocument();
  });

  it("counts a show's TV genres under the film names", async () => {
    getDetailedStats.mockResolvedValue({
      ...detailed,
      genreDistribution: [
        { genre: "Science Fiction", count: 4 },
        { genre: "Sci-Fi & Fantasy", count: 3 },
      ],
    });
    renderPage();

    expect(await screen.findByRole("link", { name: /^Science Fiction, 7 watched/ })).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /^Sci-Fi & Fantasy/ })).not.toBeInTheDocument();
  });

  it("keeps trailers out of Best reviewed", async () => {
    getDetailedStats.mockResolvedValue({
      ...detailed,
      topRated: [
        { imdbId: "tt0110912", name: "Pulp Fiction", type: "movie", rating: 8.5, poster: null },
        { imdbId: "tt0110912", name: "Pulp Fiction (Official Trailer)", type: "movie", rating: 8.5, poster: null },
      ],
    });
    renderPage();

    expect(await screen.findByRole("heading", { name: "Best reviewed" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Open details for Pulp Fiction" })).toBeInTheDocument();
    expect(screen.queryByText(/Official Trailer/)).not.toBeInTheDocument();
  });
});

// The all-time row gains the hours watched (#1316) — but only when the API
// reports them: an older deployment's answer has no field to show.
describe("StatsPage — all-time hours watched (#1316)", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  /** The ruled cell holding the "Hours watched" figure. */
  const hoursFigure = async () => {
    const label = await screen.findByText("Hours watched");
    return label.closest("div") as HTMLElement;
  };

  it("shows the hours watched, rounded to the hour", async () => {
    // 300 minutes is five hours.
    getWatchStats.mockResolvedValue({ ...summary, totalRuntimeMinutes: 300 });

    renderPage();

    const figure = await hoursFigure();
    expect(within(figure).getByText("5")).toBeInTheDocument();
    expect(within(figure).getByText("hours")).toBeInTheDocument();
  });

  it("says one hour in the singular", async () => {
    getWatchStats.mockResolvedValue({ ...summary, totalRuntimeMinutes: 60 });

    renderPage();

    const figure = await hoursFigure();
    expect(within(figure).getByText("1")).toBeInTheDocument();
    expect(within(figure).getByText("hour")).toBeInTheDocument();
  });

  it("hides the figure from an API older than the field", async () => {
    renderPage();

    await screen.findByText("Films");
    expect(screen.queryByText("Hours watched")).not.toBeInTheDocument();
  });
});

describe("StatsPage — all-time plays (#1320)", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue({ ...summary, totalPlays: 120, playsThisWeek: 4 });
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  const figure = async (label: string) => (await screen.findByText(label)).closest("div") as HTMLElement;

  it("shows total plays and the plays of the last 7 days", async () => {
    renderPage();

    const plays = await figure("Plays");
    expect(within(plays).getByText("120")).toBeInTheDocument();
    const week = await figure("Last 7 days");
    expect(within(week).getByText("4")).toBeInTheDocument();
    expect(within(week).getByText("plays")).toBeInTheDocument();
  });

  it("rules no figure that starts a row, at either width", async () => {
    renderPage();

    // Six figures: two to a row on a phone, three from `sm` up.
    const cells = Array.from((await screen.findByText("Plays")).closest("dl")!.children);
    expect(cells).toHaveLength(6);
    cells.forEach((cell, i) => {
      const classes = cell.className.split(/\s+/);
      expect(classes.includes("border-l"), `cell ${i} on a phone`).toBe(i % 2 === 1);
      const ruledFromSm = classes.includes("sm:border-l") || (classes.includes("border-l") && !classes.includes("sm:border-l-0"));
      expect(ruledFromSm, `cell ${i} from sm`).toBe(i % 3 !== 0);
    });
  });
});

describe("StatsPage — the month chart on a phone (#1206)", () => {
  // A full year, with both counts climbing towards December: a page's
  // tallest bar is never the year's tallest, so a page-local scale would
  // give itself away the moment the pager moved.
  const twelveMonths: DetailedWatchStats["monthly"] = Array.from({ length: 12 }, (_, index) => ({
    month: `${CURRENT_YEAR}-${String(index + 1).padStart(2, "0")}`,
    movies: index + 1,
    episodes: 12 - index,
  }));

  /** Makes `matchMedia` report a phone-width viewport. */
  function mockCompactViewport(matches: boolean) {
    vi.spyOn(window, "matchMedia").mockImplementation((query: string) => ({
      matches,
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }) as MediaQueryList);
  }

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue({ ...detailed, monthly: twelveMonths });
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  afterEach(() => {
    // The phone-width mock is per-test; jsdom's matchMedia is the desktop
    // case the rest of this file runs under.
    vi.restoreAllMocks();
  });

  it("still draws all twelve at desktop width, with no pager", async () => {
    renderPage();

    const chart = await screen.findByRole("list", { name: "Films and episodes watched in each of the last 12 months" });
    expect(within(chart).getAllByRole("link")).toHaveLength(12);
    expect(screen.queryByText("Earlier")).not.toBeInTheDocument();
    expect(screen.queryByText("Later")).not.toBeInTheDocument();
  });

  it("shows the latest six months on a phone, with the range said and the way back", async () => {
    mockCompactViewport(true);
    renderPage();

    const chart = await screen.findByRole("list", { name: "Films and episodes watched in each of the last 12 months" });
    expect(within(chart).getAllByRole("link")).toHaveLength(6);
    expect(within(chart).getByRole("link", { name: /^December/ })).toBeInTheDocument();
    expect(screen.queryByRole("link", { name: /^January/ })).not.toBeInTheDocument();

    // The window as words; the buttons are its tap targets, not tap-toys.
    expect(screen.getByText(`Jul – Dec ${CURRENT_YEAR}`)).toBeInTheDocument();
    const later = screen.getByRole("button", { name: "Later" });
    expect(later).toBeDisabled();
    const earlier = screen.getByRole("button", { name: `Show Jan–Jun ${CURRENT_YEAR}` });
    expect(earlier).toBeEnabled();
    expect(earlier).toHaveTextContent("Earlier");
    expect(earlier).toHaveClass("min-h-11");
    expect(later).toHaveClass("min-h-11");
  });

  it("pages back half a year at a time, and a bar keeps its height on either page", async () => {
    const user = userEvent.setup();
    mockCompactViewport(true);
    renderPage();

    // December's films are the year's tallest, so the scale is 12.
    const december = await screen.findByRole("link", { name: /^December .*12 films/ });
    expect((december.querySelector(".bg-chart-film") as HTMLElement).style.height).toBe("100%");

    await user.click(screen.getByRole("button", { name: `Show Jan–Jun ${CURRENT_YEAR}` }));

    // The other half of the year, with its own range said.
    expect(screen.getByText(`Jan – Jun ${CURRENT_YEAR}`)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Earlier" })).toBeDisabled();
    expect(screen.getByRole("button", { name: `Show Jul–Dec ${CURRENT_YEAR}` })).toBeEnabled();
    expect(screen.queryByRole("link", { name: /^December/ })).not.toBeInTheDocument();

    // One film in January, against the year's twelve — the bar is a
    // twelfth of the band, not a sixth: the scale never pages.
    const january = screen.getByRole("link", { name: /^January .*1 film/ });
    // Compared as a number: jsdom, like a browser, rounds the serialized
    // percentage, so the exact float string isn't what comes back.
    const januaryHeight = (january.querySelector(".bg-chart-film") as HTMLElement).style.height;
    expect(januaryHeight).toMatch(/%$/);
    expect(parseFloat(januaryHeight)).toBeCloseTo((1 / 12) * 100, 3);
  });
});

describe("StatsPage — top networks (#1317)", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
  });

  const withNetworks = (coverage: { known: number; total: number }): DetailedWatchStats => ({
    ...detailed,
    topNetworks: [
      { network: "HBO", shows: 2, episodes: 30 },
      { network: "BBC One", shows: 1, episodes: 1 },
    ],
    networkCoverage: coverage,
  });

  it("lists the networks with their episodes and shows, and says what the list is based on", async () => {
    getDetailedStats.mockResolvedValue(withNetworks({ known: 3, total: 5 }));
    renderPage();

    const section = (await screen.findByRole("heading", { name: "Top networks" })).closest("section") as HTMLElement;
    const rows = within(section).getAllByRole("listitem");
    expect(rows.map((row) => row.textContent)).toEqual([
      "HBO30 episodes · 2 shows",
      "BBC One1 episode · 1 show",
    ]);
    expect(within(section).getByText(/Based on 3 of 5 shows\./)).toBeInTheDocument();
  });

  it("has no footnote when every watched show's network is known", async () => {
    getDetailedStats.mockResolvedValue(withNetworks({ known: 3, total: 3 }));
    renderPage();

    await screen.findByRole("heading", { name: "Top networks" });
    expect(screen.queryByText(/Based on/)).not.toBeInTheDocument();
  });

  it("draws nothing for a profile with no network data, or an API older than the field", async () => {
    getDetailedStats.mockResolvedValue({ ...detailed, topNetworks: [], networkCoverage: { known: 0, total: 4 } });
    const { unmount } = renderPage();
    await screen.findByText("Films");
    expect(screen.queryByRole("heading", { name: "Top networks" })).not.toBeInTheDocument();
    unmount();

    window.localStorage.clear();
    getDetailedStats.mockResolvedValue(detailed);
    renderPage();
    await screen.findByText("Films");
    expect(screen.queryByRole("heading", { name: "Top networks" })).not.toBeInTheDocument();
  });
});

describe("StatsPage — when you watch (#1318)", () => {
  const weekdays = [0, 14, 0, 0, 0, 3, 1];
  const hours = Array.from({ length: 24 }, (_, h) => (h === 21 ? 12 : h === 0 ? 6 : 0));
  const pattern: WatchPattern = { weekdays, hours, timeZone: "Europe/Berlin" };

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    getWatchStats.mockResolvedValue(summary);
    getDetailedStats.mockResolvedValue(detailed);
    getYearInReview.mockImplementation(async (year: number) => yearReview(year));
    getWatchHistoryMonths.mockResolvedValue([]);
    getWatchPattern.mockResolvedValue(pattern);
  });

  const longDay = (isoIndex: number) =>
    new Intl.DateTimeFormat(undefined, { weekday: "long", timeZone: "UTC" }).format(new Date(Date.UTC(2024, 0, 1 + isoIndex)));
  const hourName = (hour: number) =>
    new Intl.DateTimeFormat(undefined, { hour: "numeric", timeZone: "UTC" }).format(new Date(Date.UTC(2024, 0, 1, hour)));

  it("draws plays by weekday and by hour, each bar named with its count", async () => {
    renderPage();

    const section = (await screen.findByRole("heading", { name: "When you watch" })).closest("section") as HTMLElement;
    const byDay = within(section).getByRole("list", { name: "Plays by day of the week" });
    expect(within(byDay).getAllByRole("img")).toHaveLength(7);
    expect(within(byDay).getByRole("img", { name: `${longDay(1)}: 14 plays` })).toBeInTheDocument();
    expect(within(byDay).getByRole("img", { name: `${longDay(6)}: 1 play` })).toBeInTheDocument();

    const byHour = within(section).getByRole("list", { name: "Plays by hour of the day" });
    expect(within(byHour).getAllByRole("img")).toHaveLength(24);
    expect(within(byHour).getByRole("img", { name: `${hourName(21)}: 12 plays` })).toBeInTheDocument();
    expect(within(byHour).getByRole("img", { name: `${hourName(3)}: 0 plays` })).toBeInTheDocument();

    expect(within(section).getByText(/Europe\/Berlin time/)).toBeInTheDocument();
  });

  it("leaves the section out when nothing has a known date", async () => {
    getWatchPattern.mockResolvedValue({
      weekdays: Array.from({ length: 7 }, () => 0),
      hours: Array.from({ length: 24 }, () => 0),
      timeZone: "UTC",
    });
    renderPage();

    await screen.findByText("Films");
    await waitFor(() => expect(getWatchPattern).toHaveBeenCalled());
    expect(screen.queryByRole("heading", { name: "When you watch" })).not.toBeInTheDocument();
  });

  it("leaves the section out, and the rest of the page up, when it can't be loaded", async () => {
    getWatchPattern.mockRejectedValue(new Error("offline"));
    renderPage();

    await screen.findByText("Films");
    await waitFor(() => expect(getWatchPattern).toHaveBeenCalled());
    expect(screen.queryByRole("heading", { name: "When you watch" })).not.toBeInTheDocument();
  });
});
