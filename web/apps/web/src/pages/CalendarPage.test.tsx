import { act, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter, useLocation, useNavigate, useNavigationType } from "react-router";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { CalendarEntry } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { CalendarPage } from "./CalendarPage";
import { agendaWindow } from "../utils/calendarDate";
import { setWeekStartOverride } from "../utils/weekStart";
import { TitlePanelProvider } from "../components/media-detail/titlePanel";

// The agenda also asks for the week behind it, for "Aired, not watched"
// (#1313): eight days, a length no other window has. That question goes to a
// mock of its own, so the cases about the agenda's and the month's windows
// count and queue answers for those alone.
const calendarMocks = vi.hoisted(() => ({
  window: vi.fn<(days?: number, start?: string) => Promise<{ calendar: CalendarEntry[] }>>(),
  past: vi.fn<(days?: number, start?: string) => Promise<{ calendar: CalendarEntry[] }>>(),
}));

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getCalendar: (days?: number, start?: string) =>
        days === 8 ? calendarMocks.past(days, start) : calendarMocks.window(days, start),
      markEpisodeWatched: vi.fn(),
      unmarkEpisodeWatched: vi.fn(),
      logWatch: vi.fn(),
      deleteWatchEvent: vi.fn(),
    },
  };
});

// What the title panel is seeded with when a card opens it.
const panelSeed = vi.hoisted(() => ({ set: vi.fn() }));
vi.mock("../components/MediaDetailPanel", () => ({
  DetailPanel: () => null,
  useDetailPanel: () => ({
    selectedItem: null,
    setSelectedItem: panelSeed.set,
    panelHistory: [],
    setPanelHistory: vi.fn(),
    panelHistoryLoading: false,
  }),
}));

// The real panel plumbing, but with the page's close handler in hand, so a case
// can close a panel that wrote.
const titleClose = vi.hoisted(() => ({ current: null as ((event: { wrote: boolean }) => void) | null }));
vi.mock("../components/media-detail/titlePanel", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../components/media-detail/titlePanel")>()),
  useOnTitleClose: (handler: (event: { wrote: boolean }) => void) => {
    titleClose.current = handler;
  },
}));

const { api } = await import("../api");
const getCalendar = calendarMocks.window;
const getPastCalendar = calendarMocks.past;
const markEpisodeWatched = vi.mocked(api.markEpisodeWatched);
const unmarkEpisodeWatched = vi.mocked(api.unmarkEpisodeWatched);
const logWatch = vi.mocked(api.logWatch);
const deleteWatchEvent = vi.mocked(api.deleteWatchEvent);

// The 15th is inside whichever month the grid opens on, whatever today is.
const MID_MONTH = (() => {
  const now = new Date();
  return `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, "0")}-15`;
})();

function episode(name: string, episodeNumber: number, airDate = MID_MONTH): CalendarEntry {
  return {
    kind: episodeNumber === 1 ? "premiere" : "episode",
    seriesImdbId: `tt-${name.toLowerCase()}`,
    seriesName: name,
    poster: null,
    still: `https://image.tmdb.org/t/p/w500/${name}.jpg`,
    backdrop: null,
    season: 2,
    episode: episodeNumber,
    episodeName: `${name} episode`,
    airDate,
    airsAt: null,
    watched: false,
    overview: `What happens in ${name}.`,
  };
}

function film(name: string, airDate: string): CalendarEntry {
  return {
    kind: "movie",
    seriesImdbId: `tt-${name.toLowerCase()}`,
    seriesName: name,
    poster: null,
    still: null,
    backdrop: `https://image.tmdb.org/t/p/w1280/${name}.jpg`,
    season: null,
    episode: null,
    episodeName: null,
    airDate,
    airsAt: null,
    watched: false,
    overview: "A film.",
  };
}

/** `YYYY-MM-DD`, `days` from today in local time. */
function daysFromToday(days: number): string {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

const CROWDED_DAY = [episode("Severance", 1), episode("Andor", 2), episode("Silo", 3), episode("Foundation", 4), episode("Slow Horses", 5)];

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

function LocationProbe() {
  return <output data-testid="location">{useLocation().search}</output>;
}
const currentSearch = () => screen.getByTestId("location").textContent;

// Whether the last navigation pushed or replaced: a filter's write must
// replace, so one Back leaves the calendar rather than undoing the filter.
function NavigationProbe() {
  return <output data-testid="nav-type">{useNavigationType()}</output>;
}

const renderPage = (url = "/calendar") =>
  render(
    <MemoryRouter initialEntries={[url]}>
      <ToastProvider>
        <CalendarPage />
        <LocationProbe />
        <NavigationProbe />
      </ToastProvider>
    </MemoryRouter>
  );

/** Renders and switches to the month grid. */
async function renderMonthView(user: ReturnType<typeof userEvent.setup>) {
  renderPage();
  await user.click(await screen.findByRole("button", { name: /^month$/i }));
}

beforeEach(() => {
  vi.restoreAllMocks();
  getCalendar.mockResolvedValue({ calendar: CROWDED_DAY });
  getPastCalendar.mockResolvedValue({ calendar: [] });
});

describe("CalendarPage agenda", () => {
  it("picks up a watch logged in the title panel once it closes", async () => {
    getCalendar.mockResolvedValue({ calendar: [episode("Severance", 3, daysFromToday(0))] });
    renderPage();
    const card = await screen.findByRole("button", { name: /^Severance, S2 E3/ });
    expect(card).toBeInTheDocument();
    const calls = getCalendar.mock.calls.length;

    getCalendar.mockResolvedValue({ calendar: [{ ...episode("Severance", 3, daysFromToday(0)), watched: true }] });
    act(() => titleClose.current?.({ wrote: true }));

    expect(await screen.findByRole("button", { name: /^Severance, Watched · S2 E3/ })).toBeInTheDocument();
    // The same window, asked again.
    expect(getCalendar.mock.calls.length).toBe(calls + 1);
    expect(getCalendar.mock.lastCall).toEqual(getCalendar.mock.calls[calls - 1]);
  });

  it("draws a week of four episodes as four pieces of artwork", async () => {
    getCalendar.mockResolvedValue({
      calendar: [
        episode("Severance", 3, daysFromToday(0)),
        episode("Andor", 4, daysFromToday(1)),
        episode("Silo", 5, daysFromToday(3)),
        episode("Foundation", 6, daysFromToday(5)),
      ],
    });
    const { container } = renderPage();

    await screen.findByRole("heading", { name: /^today/i });
    expect(screen.getByRole("heading", { name: /^tomorrow/i })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: /^this week/i })).toBeInTheDocument();
    const art = new Set([...container.querySelectorAll("img.poster-image")].map((img) => img.getAttribute("src")));
    expect(art.size).toBe(4);
    expect(screen.getAllByRole("button", { name: /, S2 E\d/ })).toHaveLength(4);
  });

  it("shows only the range picked, though it asks a day past it", async () => {
    getCalendar.mockResolvedValue({
      calendar: [film("Arrival", daysFromToday(13)), film("Dune", daysFromToday(14))],
    });
    renderPage("/calendar?days=14");

    expect(await screen.findByRole("button", { name: /arrival, film release/i })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /dune, film release/i })).not.toBeInTheDocument();
  });

  // #1121: the panel's hero is there from the first frame.
  it("opens a title with its backdrop", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({ calendar: [film("Arrival", daysFromToday(10))] });
    render(
      <MemoryRouter initialEntries={["/calendar"]}>
        <ToastProvider>
          <TitlePanelProvider pageTitle="Calendar" appName="Fetch">
            <CalendarPage />
          </TitlePanelProvider>
        </ToastProvider>
      </MemoryRouter>
    );
    panelSeed.set.mockClear();

    await user.click(await screen.findByRole("button", { name: /arrival, film release/i }));

    await waitFor(() =>
      expect(panelSeed.set).toHaveBeenCalledWith(
        expect.objectContaining({ imdbId: "tt-arrival", background: "https://image.tmdb.org/t/p/w1280/Arrival.jpg" })
      )
    );
  });

  it("puts a watchlisted film on its release date", async () => {
    getCalendar.mockResolvedValue({ calendar: [film("Arrival", daysFromToday(10))] });
    renderPage();

    const card = await screen.findByRole("button", { name: /arrival, film release/i });
    expect(card).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: /^later/i })).toBeInTheDocument();
  });

  it("shows the time an episode airs, and files it under the local day of that time", async () => {
    // 01:30 local, tomorrow — the dated day is today, as TMDB would have it.
    const at = new Date();
    at.setDate(at.getDate() + 1);
    at.setHours(1, 30, 0, 0);
    getCalendar.mockResolvedValue({
      calendar: [{ ...episode("Severance", 3, daysFromToday(0)), airsAt: at.toISOString() }],
    });
    renderPage();

    const time = at.toLocaleTimeString(undefined, { hour: "numeric", minute: "2-digit" });
    expect(await screen.findByText(`${time} · S2 E3 · Severance episode`)).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: /^tomorrow/i })).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: /^today/i })).not.toBeInTheDocument();
  });

  it("leaves out an entry that aired earlier than today here, though it is dated today", async () => {
    const lastNight = new Date();
    lastNight.setDate(lastNight.getDate() - 1);
    lastNight.setHours(23, 30, 0, 0);
    getCalendar.mockResolvedValue({
      calendar: [
        { ...episode("Severance", 3, daysFromToday(0)), airsAt: lastNight.toISOString() },
        episode("Andor", 4, daysFromToday(0)),
      ],
    });
    renderPage();

    expect(await screen.findByText("Andor")).toBeInTheDocument();
    expect(screen.queryByText("Severance")).not.toBeInTheDocument();
  });

  it("calls an episode 1 a premiere", async () => {
    getCalendar.mockResolvedValue({ calendar: [episode("Severance", 1, daysFromToday(2))] });
    renderPage();

    expect(await screen.findByText("Season 2 premiere")).toBeInTheDocument();
  });

  it("badges a premiere and a finale on their cards", async () => {
    getCalendar.mockResolvedValue({
      calendar: [episode("Severance", 1, daysFromToday(2)), { ...episode("Andor", 12, daysFromToday(2)), finale: "series" }],
    });
    renderPage();

    expect(await screen.findByText("Premiere")).toBeInTheDocument();
    expect(screen.getByText("Series finale")).toBeInTheDocument();
    // The finale's card says so aloud; the premiere's caption already does.
    expect(screen.getByRole("button", { name: "Andor, Series finale, S2 E12 · Andor episode" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Severance, Season 2 premiere" })).toBeInTheDocument();
  });

  it("flags a finale in the month grid and names it on its day", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({ calendar: [{ ...episode("Andor", 12), finale: "season" }, episode("Silo", 3)] });
    await renderMonthView(user);

    const day = await screen.findByRole("button", { name: /2 episodes, Andor season finale$/ });
    expect(day.querySelectorAll("[data-badge]")).toHaveLength(1);
    expect(day.querySelector('[data-badge="Season finale"]')).not.toBeNull();
  });

  it("keeps unaired episodes' synopses off the page", async () => {
    getCalendar.mockResolvedValue({ calendar: [episode("Severance", 3, daysFromToday(2))] });
    renderPage();

    await screen.findByText("Severance");
    expect(screen.queryByText(/what happens in severance/i)).not.toBeInTheDocument();
  });

  it("shows a failed first load with Retry, not \"Nothing coming up\"", async () => {
    getCalendar.mockRejectedValueOnce(new Error("Server unavailable"));
    renderPage();

    expect(await screen.findByText("Server unavailable")).toBeInTheDocument();
    expect(screen.queryByText("Nothing coming up")).not.toBeInTheDocument();

    getCalendar.mockResolvedValueOnce({ calendar: [] });
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(await screen.findByText("Nothing coming up")).toBeInTheDocument();
  });

  it("clears a failed first load's error when a panel close's refresh succeeds", async () => {
    getCalendar.mockRejectedValueOnce(new Error("Server unavailable"));
    renderPage();
    expect(await screen.findByText("Server unavailable")).toBeInTheDocument();

    getCalendar.mockResolvedValueOnce({ calendar: [] });
    act(() => titleClose.current?.({ wrote: true }));

    expect(await screen.findByText("Nothing coming up")).toBeInTheDocument();
    expect(screen.queryByText("Server unavailable")).not.toBeInTheDocument();
  });

  // A quiet refresh that supersedes a first load still out has nothing on
  // screen to leave in place, so its failure is the page's.
  it("keeps Retry when a panel close's refresh replaces a first load and both fail", async () => {
    let rejectFirst!: (err: Error) => void;
    getCalendar.mockReturnValueOnce(new Promise((_, reject) => { rejectFirst = reject; }));
    getCalendar.mockRejectedValueOnce(new Error("Still unavailable"));
    renderPage();
    await waitFor(() => expect(getCalendar).toHaveBeenCalledTimes(1));

    act(() => titleClose.current?.({ wrote: true }));
    await act(async () => {
      rejectFirst(new Error("Server unavailable"));
    });

    expect(await screen.findByText("Still unavailable")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Retry" })).toBeInTheDocument();
    expect(screen.queryByText("Nothing coming up")).not.toBeInTheDocument();
  });

  it("asks from the reader's own date, not the server's UTC midnight", async () => {
    renderPage();
    await waitFor(() => expect(getCalendar).toHaveBeenCalled());

    const yesterday = new Date();
    yesterday.setDate(yesterday.getDate() - 1);
    const key = `${yesterday.getFullYear()}-${String(yesterday.getMonth() + 1).padStart(2, "0")}-${String(yesterday.getDate()).padStart(2, "0")}`;
    expect(getCalendar).toHaveBeenCalledWith(32, key);
  });

  it("keeps the range in the URL", async () => {
    const user = userEvent.setup();
    renderPage("/calendar?days=60");

    expect(await screen.findByRole("button", { name: "60 days" })).toHaveAttribute("aria-pressed", "true");
    expect(getCalendar).toHaveBeenCalledWith(62, agendaWindow(60).start);

    await user.click(screen.getByRole("button", { name: "14 days" }));
    expect(currentSearch()).toBe("?days=14");
  });

  // #976 reuses an agenda answered moments ago — but the agenda is "the next N
  // days from today", so across midnight the same range is a different window
  // and its new last day has to be asked for.
  it("asks again for the agenda after midnight even when the last answer is seconds old", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      getCalendar.mockClear();
      getCalendar.mockResolvedValue({ calendar: [] });
      vi.setSystemTime(new Date(2026, 10, 30, 23, 59, 50));
      const firstVisit = renderPage();
      await screen.findByText("Nothing coming up");
      expect(getCalendar).toHaveBeenCalledTimes(1);
      firstVisit.unmount();

      // Same window, fifteen seconds on: fresh, so not asked again.
      vi.setSystemTime(new Date(2026, 10, 30, 23, 59, 55));
      const sameDay = renderPage();
      expect(getCalendar).toHaveBeenCalledTimes(1);
      sameDay.unmount();

      vi.setSystemTime(new Date(2026, 11, 1, 0, 0, 5));
      renderPage();
      await waitFor(() => expect(getCalendar).toHaveBeenCalledTimes(2));
    } finally {
      vi.useRealTimers();
    }
  });

  // A revisit past the "fresh" mark still has the last answer cached: it stays
  // on screen while it is asked again, rather than flashing to a skeleton.
  it("keeps a cached window on screen while it is asked again (#1088)", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      vi.setSystemTime(new Date(2026, 10, 10, 12, 0, 0));
      getCalendar.mockResolvedValue({ calendar: [film("Sunfall", "2026-11-12")] });
      const firstVisit = renderPage();
      expect(await screen.findByRole("button", { name: /^Sunfall/ })).toBeInTheDocument();
      firstVisit.unmount();

      // A minute on: no longer fresh, so asked again, and the answer is slow.
      vi.setSystemTime(new Date(2026, 10, 10, 12, 1, 0));
      let answer: (value: { calendar: CalendarEntry[] }) => void = () => {};
      getCalendar.mockImplementation(() => new Promise((resolve) => (answer = resolve)));
      const { container } = renderPage();
      expect(screen.getByRole("button", { name: /^Sunfall/ })).toBeInTheDocument();
      expect(container.querySelector("[aria-busy='true']")).toBeNull();

      await act(async () => answer({ calendar: [film("Sunfall", "2026-11-12"), film("Ashgrove", "2026-11-13")] }));
      expect(await screen.findByRole("button", { name: /^Ashgrove/ })).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it("says what the calendar follows when nothing is coming", async () => {
    getCalendar.mockResolvedValue({ calendar: [] });
    renderPage();

    expect(await screen.findByText("Nothing coming up")).toBeInTheDocument();
    expect(screen.getByText(/films and shows on your Watchlist/i)).toBeInTheDocument();
  });
});

// #1075: the day list is in history, as `?day=`.
describe("CalendarPage day list and Back", () => {
  function BackButton() {
    const navigate = useNavigate();
    return <button type="button" onClick={() => void navigate(-1)}>Browser back</button>;
  }
  function PathProbe() {
    const location = useLocation();
    return <output data-testid="where">{location.pathname + location.search}</output>;
  }
  const where = () => screen.getByTestId("where").textContent;

  /** Opened from the Shelf, so there is a page behind the calendar to go back to. */
  const renderWithHistory = (url = "/calendar?view=month") =>
    render(
      <MemoryRouter initialEntries={["/", url]} initialIndex={1}>
        <ToastProvider>
          <TitlePanelProvider pageTitle="Calendar" appName="Fetch">
            <CalendarPage />
            <PathProbe />
            <BackButton />
          </TitlePanelProvider>
        </ToastProvider>
      </MemoryRouter>
    );

  it("puts the open day in the address, and Back closes it on the same page", async () => {
    const user = userEvent.setup();
    renderWithHistory();

    await user.click(await screen.findByRole("button", { name: /5 episodes/i }));
    expect(await screen.findByRole("dialog")).toBeInTheDocument();
    expect(where()).toBe(`/calendar?view=month&day=${MID_MONTH}`);

    await user.click(screen.getByRole("button", { name: "Browser back", hidden: true }));

    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    expect(where()).toBe("/calendar?view=month");
  });

  it("leaves no entry behind when closed with its button", async () => {
    const user = userEvent.setup();
    renderWithHistory();

    await user.click(await screen.findByRole("button", { name: /5 episodes/i }));
    const dialog = await screen.findByRole("dialog");
    await user.click(within(dialog).getByRole("button", { name: /close dialog/i }));
    await waitFor(() => expect(where()).toBe("/calendar?view=month"), { timeout: 1000 });
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();

    // One Back leaves the calendar, as it would have before the day was opened.
    await user.click(screen.getByRole("button", { name: "Browser back" }));
    expect(where()).toBe("/");
  });

  it("comes back to the day after a title opened from it closes", async () => {
    const user = userEvent.setup();
    renderWithHistory();

    await user.click(await screen.findByRole("button", { name: /5 episodes/i }));
    const dialog = await screen.findByRole("dialog");
    // Match the row itself, not its "Mark watched: Andor…" tick button, which
    // only appears once today reaches the 15th.
    await user.click(within(dialog).getByRole("button", { name: /^Andor/ }));

    expect(where()).toContain(`day=${MID_MONTH}`);
    expect(where()).toContain("title=series%3Att-andor");
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Browser back" }));

    expect(where()).toBe(`/calendar?view=month&day=${MID_MONTH}`);
    expect(await screen.findByRole("dialog")).toHaveTextContent("5 episodes");
  });

  it("opens the day a reloaded address names", async () => {
    renderPage(`/calendar?view=month&day=${MID_MONTH}`);

    expect(await screen.findByRole("dialog")).toHaveTextContent("5 episodes");
  });

  it("closes a reloaded day in place, there being nothing behind it", async () => {
    const user = userEvent.setup();
    renderPage(`/calendar?view=month&day=${MID_MONTH}`);

    const dialog = await screen.findByRole("dialog");
    await user.click(within(dialog).getByRole("button", { name: /close dialog/i }));

    await waitFor(() => expect(currentSearch()).toBe("?view=month"), { timeout: 1000 });
    expect(screen.getByTestId("nav-type")).toHaveTextContent("REPLACE");
  });
});

describe("CalendarPage month view", () => {
  it("draws posters in a day and opens the whole day on a tap", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);
    expect(currentSearch()).toBe("?view=month");

    const day = await screen.findByRole("button", { name: /5 episodes/i });
    // Three posters fit in the cell; the rest are counted.
    expect(day).toHaveTextContent("+2");

    await user.click(day);

    const dialog = await screen.findByRole("dialog");
    expect(within(dialog).getByText("5 episodes")).toBeInTheDocument();
    for (const entry of CROWDED_DAY) {
      expect(within(dialog).getByText(entry.seriesName)).toBeInTheDocument();
    }

    // Closing is a two-step now: the dialog marks itself exiting and unmounts
    // on the animationend — which jsdom never raises, so the wait rides the
    // hook's fallback timer.
    await user.click(within(dialog).getByRole("button", { name: /close dialog/i }));
    expect(dialog).toHaveClass("overlay-exit");
    expect(dialog).toHaveAttribute("inert");
    await waitFor(() => expect(screen.queryByRole("dialog")).not.toBeInTheDocument(), { timeout: 1000 });
  });

  it("closes the day list when the month changes under it", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);

    await user.click(await screen.findByRole("button", { name: /5 episodes/i }));
    expect(await screen.findByRole("dialog")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /next month/i }));
    expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
  });

  it("pages back into months that have aired, asking for that month with a day of margin either side", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);

    getCalendar.mockClear();
    await user.click(screen.getByRole("button", { name: /previous month/i }));

    const prev = new Date();
    prev.setDate(1);
    prev.setMonth(prev.getMonth() - 1);
    const key = `${prev.getFullYear()}-${String(prev.getMonth() + 1).padStart(2, "0")}`;
    const length = new Date(prev.getFullYear(), prev.getMonth() + 1, 0).getDate();
    const dayBefore = new Date(prev.getFullYear(), prev.getMonth(), 0);
    const startKey = `${dayBefore.getFullYear()}-${String(dayBefore.getMonth() + 1).padStart(2, "0")}-${String(dayBefore.getDate()).padStart(2, "0")}`;
    expect(currentSearch()).toBe(`?view=month&month=${key}`);
    await waitFor(() => expect(getCalendar).toHaveBeenCalledWith(length + 2, startKey));
  });

  /*
   * The API windows by dated day; an episode dated the last day of the month
   * before can air, by the clock here, on this month's first.
   */
  it("shows an entry dated the day before the month on the month's first, where it airs here", async () => {
    const user = userEvent.setup();
    const first = new Date();
    first.setDate(1);
    first.setHours(1, 0, 0, 0);
    const dayBefore = new Date(first.getFullYear(), first.getMonth(), 0);
    const dated = `${dayBefore.getFullYear()}-${String(dayBefore.getMonth() + 1).padStart(2, "0")}-${String(dayBefore.getDate()).padStart(2, "0")}`;
    getCalendar.mockResolvedValue({ calendar: [{ ...episode("Andor", 3, dated), airsAt: first.toISOString() }] });
    await renderMonthView(user);

    const label = first.toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric", year: "numeric" });
    expect(await screen.findByRole("button", { name: new RegExp(`^${label}.*1 episode`) })).toBeInTheDocument();
  });

  it("keeps only the newest window's answer when two land out of order", async () => {
    const user = userEvent.setup();
    let resolveSlow: (value: { calendar: CalendarEntry[] }) => void = () => {};
    // The default 30-day agenda, as the page asks for it: padded a day each side (agendaWindow).
    getCalendar.mockImplementation((days?: number) =>
      days === agendaWindow(30).days
        ? new Promise((resolve) => { resolveSlow = resolve; })
        : Promise.resolve({ calendar: [episode("Silo", 4, daysFromToday(2))] })
    );
    renderPage();

    await user.click(await screen.findByRole("button", { name: "14 days" }));
    expect(await screen.findByText("Silo")).toBeInTheDocument();

    expect(getCalendar).toHaveBeenCalledWith(agendaWindow(30).days, expect.any(String));
    resolveSlow({ calendar: [episode("Severance", 4, daysFromToday(2))] });
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(screen.getByText("Silo")).toBeInTheDocument();
    expect(screen.queryByText("Severance")).not.toBeInTheDocument();
  });

  it("stops a year back, and says why", async () => {
    const yearAgo = new Date();
    yearAgo.setDate(1);
    yearAgo.setMonth(yearAgo.getMonth() - 12);
    const key = `${yearAgo.getFullYear()}-${String(yearAgo.getMonth() + 1).padStart(2, "0")}`;
    renderPage(`/calendar?view=month&month=${key}`);

    expect(await screen.findByRole("button", { name: /previous month/i })).toBeDisabled();
    expect(screen.getByText(/a year either way/i)).toBeInTheDocument();
  });

  it("marks what has been watched in a past day", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({
      calendar: [{ ...episode("Severance", 2), watched: true }, episode("Andor", 3)],
    });
    await renderMonthView(user);

    const day = await screen.findByRole("button", { name: /2 episodes, 1 watched/i });
    await user.click(day);
    expect(await within(await screen.findByRole("dialog")).findByText(/^Watched · S2 E2/)).toBeInTheDocument();
  });

  it("says when a past month had nothing in it", async () => {
    getCalendar.mockResolvedValue({ calendar: [] });
    const prev = new Date();
    prev.setDate(1);
    prev.setMonth(prev.getMonth() - 2);
    const key = `${prev.getFullYear()}-${String(prev.getMonth() + 1).padStart(2, "0")}`;
    renderPage(`/calendar?view=month&month=${key}`);

    expect(await screen.findByText(/^Nothing aired in/)).toBeInTheDocument();
  });
});

describe("CalendarPage on a phone", () => {
  it("offers the month view, one poster to a day", async () => {
    mockCompactViewport(true);
    const user = userEvent.setup();
    renderPage();

    await user.click(await screen.findByRole("button", { name: /^month$/i }));
    const day = await screen.findByRole("button", { name: /5 episodes/i });
    expect(day).toHaveTextContent("+4");
  });
});

describe("CalendarPage subscribe link (#1128)", () => {
  it("links to the Calendar feed setting from the agenda header", async () => {
    renderPage();

    const subscribe = await screen.findByRole("link", { name: "Subscribe" });
    expect(subscribe).toHaveAttribute("href", "/settings?section=calendar-feed");
  });

  it("links to the Calendar feed setting from the month header too", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);

    const subscribe = screen.getByRole("link", { name: "Subscribe" });
    expect(subscribe).toHaveAttribute("href", "/settings?section=calendar-feed");
  });
});

describe("CalendarPage week start (#1127)", () => {
  it("lays the month out from Monday when the reader chose Monday", async () => {
    setWeekStartOverride("monday");
    const user = userEvent.setup();
    await renderMonthView(user);

    const headers = await screen.findAllByRole("columnheader");
    expect(headers[0]).toHaveAccessibleName("Monday");
    expect(headers[0]).toHaveTextContent(/^Mon$/);

    // Every cell names its weekday, so the first cell proves the grid itself
    // began on a Monday, not just the header row above it.
    const cells = screen.getAllByRole("cell");
    expect(cells[0]).toHaveTextContent(/^Monday/);
    const numbers = cells.map((cell) => cell.textContent ?? "");
    expect(new Set(numbers).size).toBe(numbers.length);
  });

  it("keeps the locale's Sunday-first grid by default", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);

    const headers = await screen.findAllByRole("columnheader");
    expect(headers[0]).toHaveAccessibleName("Sunday");
    expect(headers[0]).toHaveTextContent(/^Sun$/);
    expect(screen.getAllByRole("cell")[0]).toHaveTextContent(/^Sunday/);
  });

  it("re-lays the grid without a reload when the setting changes", async () => {
    const user = userEvent.setup();
    await renderMonthView(user);

    await screen.findAllByRole("columnheader");
    act(() => setWeekStartOverride("saturday"));
    const headers = await screen.findAllByRole("columnheader");
    expect(headers[0]).toHaveAccessibleName("Saturday");
    expect(screen.getAllByRole("cell")[0]).toHaveTextContent(/^Saturday/);
  });
});

describe("CalendarPage quick mark watched (#1129)", () => {
  beforeEach(() => {
    markEpisodeWatched.mockResolvedValue(undefined);
    unmarkEpisodeWatched.mockResolvedValue(undefined);
    logWatch.mockResolvedValue({ watchEvent: { id: "w-9" } });
    deleteWatchEvent.mockResolvedValue(undefined);
  });

  it("marks an aired episode from its card, and the toast's Undo unmarks it", async () => {
    const user = userEvent.setup();
    const base = episode("Severance", 2, daysFromToday(0));
    // The fetch answers with the state the writes have reached: unwatched
    // until the mark, watched until the unmark.
    getCalendar.mockImplementation(async () => ({
      calendar:
        unmarkEpisodeWatched.mock.calls.length > 0
          ? [base]
          : markEpisodeWatched.mock.calls.length > 0
            ? [{ ...base, watched: true }]
            : [base],
    }));
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Mark watched: Severance S2 E2" }));
    expect(markEpisodeWatched).toHaveBeenCalledWith("tt-severance", 2, 2);
    // The card flipped without waiting for the server, and its tick is gone.
    expect(await screen.findByRole("button", { name: /^Severance, Watched · S2 E2/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Mark watched: Severance S2 E2" })).not.toBeInTheDocument();
    expect(await screen.findByText("Marked S2 E2 of Severance")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(unmarkEpisodeWatched).toHaveBeenCalledWith("tt-severance", 2, 2));
    // The refreshed window puts the tick back.
    expect(await screen.findByRole("button", { name: "Mark watched: Severance S2 E2" })).toBeInTheDocument();
  });

  it("offers no tick on a future airing or an already-watched entry", async () => {
    getCalendar.mockResolvedValue({
      calendar: [
        episode("Silo", 5, daysFromToday(2)),
        { ...episode("Andor", 4, daysFromToday(0)), watched: true },
      ],
    });
    renderPage();

    await screen.findByRole("button", { name: /^Silo, S2 E5/ });
    await screen.findByRole("button", { name: /^Andor, Watched · S2 E4/ });
    expect(screen.queryByRole("button", { name: /^Mark watched:/ })).not.toBeInTheDocument();
    expect(markEpisodeWatched).not.toHaveBeenCalled();
  });

  it("marks from the month day list, tick beside the row", async () => {
    const user = userEvent.setup();
    const base = episode("Andor", 2, daysFromToday(0));
    // The month view fetches its own month-long window after the agenda's,
    // so the fetch answers by the writes' state rather than by call order.
    getCalendar.mockImplementation(async () => ({
      calendar:
        unmarkEpisodeWatched.mock.calls.length > 0
          ? [base]
          : markEpisodeWatched.mock.calls.length > 0
            ? [{ ...base, watched: true }]
            : [base],
    }));
    await renderMonthView(user);

    const day = await screen.findByRole("button", { name: /: 1 episode$/ });
    await user.click(day);
    const dialog = screen.getByRole("dialog");
    // The row stays one whole-row button; the tick sits beside it.
    expect(within(dialog).getByRole("button", { name: /^Andor S2 E2/ })).toBeInTheDocument();
    await user.click(within(dialog).getByRole("button", { name: "Mark watched: Andor S2 E2" }));

    expect(markEpisodeWatched).toHaveBeenCalledWith("tt-andor", 2, 2);
    await user.click(await screen.findByRole("button", { name: "Undo" }));
    await waitFor(() => expect(unmarkEpisodeWatched).toHaveBeenCalledWith("tt-andor", 2, 2));
    // The refreshed window puts the tick back in the still-open day list.
    expect(await within(dialog).findByRole("button", { name: "Mark watched: Andor S2 E2" })).toBeInTheDocument();
  });

  it("logs a film watch, and the Undo deletes the event", async () => {
    const user = userEvent.setup();
    const base = film("Dune", daysFromToday(0));
    // The fetch answers with the state the writes have reached: unwatched
    // until the watch is logged, watched until the event is deleted.
    getCalendar.mockImplementation(async () => ({
      calendar: deleteWatchEvent.mock.calls.length > 0 ? [base] : logWatch.mock.calls.length > 0 ? [{ ...base, watched: true }] : [base],
    }));
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Mark watched: Dune" }));
    expect(logWatch).toHaveBeenCalledWith({ type: "movie", imdbId: "tt-dune", watchedAt: expect.any(String) });
    expect(await screen.findByRole("button", { name: /^Dune, Watched ·/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Mark watched: Dune" })).not.toBeInTheDocument();
    expect(screen.getByText("Marked Dune watched")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Undo" }));
    await waitFor(() => expect(deleteWatchEvent).toHaveBeenCalledWith("w-9"));
  });

  it("restores the entry and says so when the write fails", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({ calendar: [episode("Foundation", 1, daysFromToday(0))] });
    markEpisodeWatched.mockRejectedValueOnce(new TypeError("network down"));
    renderPage();

    await user.click(await screen.findByRole("button", { name: "Mark watched: Foundation S2 E1" }));
    expect(await screen.findByText("Couldn't mark that watched")).toBeInTheDocument();
    // The optimistic flip came back off, so the tick is there to try again.
    expect(await screen.findByRole("button", { name: "Mark watched: Foundation S2 E1" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Foundation, Watched ·/ })).not.toBeInTheDocument();
    expect(markEpisodeWatched).toHaveBeenCalledTimes(1);
  });
});

describe("CalendarPage kind filter (#1314)", () => {
  it("narrows the agenda to films without asking again; All shows both kinds", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({
      calendar: [episode("Severance", 3, daysFromToday(0)), film("Dune", daysFromToday(1))],
    });
    renderPage();
    // All, the default: both kinds on screen.
    expect(await screen.findByRole("button", { name: /^Severance, S2 E3/ })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Dune, film release/i })).toBeInTheDocument();
    const calls = getCalendar.mock.calls.length;

    await user.click(screen.getByRole("button", { name: "Films" }));

    expect(await waitFor(() => screen.getByRole("button", { name: /Dune, film release/i }))).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Severance/ })).not.toBeInTheDocument();
    expect(currentSearch()).toBe("?type=movie");
    // The window's answer already held both kinds; the choice asks nothing further.
    expect(getCalendar.mock.calls.length).toBe(calls);
  });

  it("keeps a premiere under Shows, and writes the choice as a replaced entry", async () => {
    const user = userEvent.setup();
    getCalendar.mockResolvedValue({
      calendar: [
        episode("Severance", 1, daysFromToday(0)),
        episode("Andor", 3, daysFromToday(1)),
        film("Dune", daysFromToday(2)),
      ],
    });
    renderPage();
    await screen.findByRole("button", { name: /Dune, film release/i });

    await user.click(screen.getByRole("button", { name: "Shows" }));

    expect(await screen.findByRole("button", { name: "Severance, Season 2 premiere" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /^Andor, S2 E3/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /^Dune/ })).not.toBeInTheDocument();
    await waitFor(() => expect(currentSearch()).toBe("?type=series"));
    // A replaced entry: one Back leaves the calendar, not the filter.
    expect(screen.getByTestId("nav-type")).toHaveTextContent("REPLACE");
  });

  it("narrows the month grid and its day list, from the URL", async () => {
    const user = userEvent.setup();
    // The 14th, beside the episode's mid-month day.
    const filmDay = `${MID_MONTH.slice(0, -2)}14`;
    getCalendar.mockResolvedValue({ calendar: [episode("Severance", 3), film("Dune", filmDay)] });
    renderPage("/calendar?view=month&type=movie");

    expect(screen.getByRole("group", { name: "Show" })).toBeInTheDocument();
    // The film's day is there to open; the episode's is not a button at all.
    const day = await screen.findByRole("button", { name: /: 1 release$/ });
    expect(screen.queryByRole("button", { name: /: 1 episode$/ })).not.toBeInTheDocument();

    await user.click(day);
    const dialog = await screen.findByRole("dialog");
    expect(within(dialog).getByText("Dune")).toBeInTheDocument();
    expect(within(dialog).queryByText("Severance")).not.toBeInTheDocument();
  });

  it("reads a type it does not know as All", async () => {
    getCalendar.mockResolvedValue({
      calendar: [episode("Severance", 3, daysFromToday(0)), film("Dune", daysFromToday(1))],
    });
    renderPage("/calendar?type=trilogy");

    expect(await screen.findByRole("button", { name: /^Severance, S2 E3/ })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Dune, film release/i })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "All" })).toHaveAttribute("aria-pressed", "true");
  });

  it("says No films in this range when Films empties the agenda", async () => {
    getCalendar.mockResolvedValue({ calendar: [episode("Severance", 3, daysFromToday(0))] });
    renderPage("/calendar?type=movie");

    expect(await screen.findByText("No films in this range")).toBeInTheDocument();
    expect(screen.queryByText("Nothing coming up")).not.toBeInTheDocument();
  });

  it("says No shows in this range when Shows empties the agenda", async () => {
    getCalendar.mockResolvedValue({ calendar: [film("Dune", daysFromToday(0))] });
    renderPage("/calendar?type=series");

    expect(await screen.findByText("No shows in this range")).toBeInTheDocument();
    expect(screen.queryByText("Nothing coming up")).not.toBeInTheDocument();
  });
});

describe("CalendarPage aired, not watched (#1313)", () => {
  beforeEach(() => {
    getCalendar.mockResolvedValue({ calendar: [episode("Silo", 5, daysFromToday(2))] });
    markEpisodeWatched.mockResolvedValue(undefined);
    unmarkEpisodeWatched.mockResolvedValue(undefined);
  });

  const section = () => screen.queryByRole("region", { name: "Aired, not watched" });

  it("asks for the week behind, from a week ago", async () => {
    renderPage();
    await waitFor(() => expect(getPastCalendar).toHaveBeenCalledWith(8, daysFromToday(-7)));
  });

  it("lists an unwatched entry from three days ago, but not a watched one or one from ten days ago", async () => {
    getPastCalendar.mockResolvedValue({
      calendar: [
        episode("Severance", 3, daysFromToday(-3)),
        { ...episode("Andor", 4, daysFromToday(-2)), watched: true },
        episode("Foundation", 6, daysFromToday(-10)),
      ],
    });
    renderPage();

    const aired = await screen.findByRole("region", { name: "Aired, not watched" });
    expect(within(aired).getByRole("button", { name: /^Severance, S2 E3/ })).toBeInTheDocument();
    expect(within(aired).queryByText("Andor")).not.toBeInTheDocument();
    expect(within(aired).queryByText("Foundation")).not.toBeInTheDocument();
    // The agenda below is still the agenda.
    expect(screen.getByRole("button", { name: /^Silo, S2 E5/ })).toBeInTheDocument();
  });

  it("puts the newest first and counts past ten behind Show all", async () => {
    const user = userEvent.setup();
    getPastCalendar.mockResolvedValue({
      calendar: Array.from({ length: 12 }, (_, i) => episode(`Show${i}`, 2, daysFromToday(-1 - (i % 7)))),
    });
    renderPage();

    const aired = await screen.findByRole("region", { name: "Aired, not watched" });
    const cards = () => within(aired).getAllByRole("button", { name: /^Show\d+, S2 E2/ });
    expect(cards()).toHaveLength(10);
    // Yesterday's lead.
    expect(cards()[0]).toHaveAccessibleName(/^Show0,/);
    await user.click(within(aired).getByRole("button", { name: "Show all 12" }));
    expect(cards()).toHaveLength(12);
  });

  it("counts today only once it has aired", async () => {
    const earlier = new Date(Date.now() - 60_000);
    getPastCalendar.mockResolvedValue({
      calendar: [
        { ...episode("Severance", 3, daysFromToday(0)), airsAt: earlier.toISOString() },
        episode("Andor", 4, daysFromToday(0)),
      ],
    });
    renderPage();

    const aired = await screen.findByRole("region", { name: "Aired, not watched" });
    expect(within(aired).getByText("Severance")).toBeInTheDocument();
    expect(within(aired).queryByText("Andor")).not.toBeInTheDocument();
  });

  it("follows the kind filter", async () => {
    getPastCalendar.mockResolvedValue({
      calendar: [episode("Severance", 3, daysFromToday(-1)), film("Dune", daysFromToday(-2))],
    });
    renderPage("/calendar?type=movie");

    const aired = await screen.findByRole("region", { name: "Aired, not watched" });
    expect(within(aired).getByText("Dune")).toBeInTheDocument();
    expect(within(aired).queryByText("Severance")).not.toBeInTheDocument();
  });

  it("takes a ticked entry out, and Undo brings it back", async () => {
    const user = userEvent.setup();
    const base = episode("Severance", 3, daysFromToday(-1));
    getPastCalendar.mockImplementation(async () => ({
      calendar:
        unmarkEpisodeWatched.mock.calls.length > 0
          ? [base]
          : markEpisodeWatched.mock.calls.length > 0
            ? [{ ...base, watched: true }]
            : [base],
    }));
    renderPage();

    const aired = await screen.findByRole("region", { name: "Aired, not watched" });
    await user.click(within(aired).getByRole("button", { name: "Mark watched: Severance S2 E3" }));
    expect(markEpisodeWatched).toHaveBeenCalledWith("tt-severance", 2, 3);
    // Its only entry gone, the section goes with it.
    await waitFor(() => expect(section()).not.toBeInTheDocument());

    await user.click(await screen.findByRole("button", { name: "Undo" }));
    await waitFor(() => expect(unmarkEpisodeWatched).toHaveBeenCalledWith("tt-severance", 2, 3));
    const back = await screen.findByRole("region", { name: "Aired, not watched" });
    expect(within(back).getByRole("button", { name: "Mark watched: Severance S2 E3" })).toBeInTheDocument();
  });

  it("is absent when there is nothing to show, and in the month view", async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByRole("button", { name: /^Silo, S2 E5/ });
    expect(section()).not.toBeInTheDocument();

    getPastCalendar.mockResolvedValue({ calendar: [episode("Severance", 3, daysFromToday(-1))] });
    getPastCalendar.mockClear();
    await user.click(screen.getByRole("button", { name: /^month$/i }));
    await screen.findAllByRole("columnheader");
    expect(section()).not.toBeInTheDocument();
    expect(getPastCalendar).not.toHaveBeenCalled();
  });

  it("leaves the agenda working when the week behind fails", async () => {
    getPastCalendar.mockRejectedValue(new Error("Server unavailable"));
    renderPage();

    expect(await screen.findByRole("button", { name: /^Silo, S2 E5/ })).toBeInTheDocument();
    await waitFor(() => expect(getPastCalendar).toHaveBeenCalled());
    expect(section()).not.toBeInTheDocument();
    expect(screen.queryByText("Server unavailable")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });
});

describe("CalendarPage week view (#1315)", () => {
  const keyOf = (d: Date) =>
    `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  /** The `weekday` (0 = Sunday) on or before today, `weeks` weeks on. */
  const weekFrom = (weekday: number, weeks = 0) => {
    const d = new Date();
    return new Date(d.getFullYear(), d.getMonth(), d.getDate() - ((d.getDay() - weekday + 7) % 7) + weeks * 7);
  };
  const plusDays = (d: Date, n: number) => new Date(d.getFullYear(), d.getMonth(), d.getDate() + n);
  const longDay = (d: Date) => d.toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric" });
  const week = () => screen.getByRole("list", { name: /^The week of/ });
  const days = () => within(week()).getAllByRole("listitem");
  const dayHeading = (i: number) => within(days()[i]!).getByRole("heading");

  it("shows seven days from the first day of the week the reader chose", async () => {
    setWeekStartOverride("monday");
    const monday = weekFrom(1);
    getCalendar.mockResolvedValue({ calendar: [] });
    renderPage("/calendar?view=week");

    await screen.findByRole("list", { name: /^The week of/ });
    expect(days()).toHaveLength(7);
    expect(dayHeading(0)).toHaveAccessibleName(new RegExp(`^${longDay(monday)}`));
    expect(dayHeading(6)).toHaveAccessibleName(/^Sunday/);
    // An empty day says so, rather than leaving a blank.
    expect(within(week()).getAllByText("Nothing")).toHaveLength(7);
    // The week and a day of margin either side.
    expect(getCalendar).toHaveBeenCalledWith(9, keyOf(plusDays(monday, -1)));
    expect(screen.getByRole("button", { name: "Week" })).toHaveAttribute("aria-pressed", "true");
  });

  it("pages a week at a time in the URL, asking for each week", async () => {
    const user = userEvent.setup();
    const sunday = weekFrom(0);
    renderPage("/calendar?view=week");
    await screen.findByRole("list", { name: /^The week of/ });

    await user.click(screen.getByRole("button", { name: "Next week" }));
    const next = plusDays(sunday, 7);
    expect(currentSearch()).toBe(`?view=week&week=${keyOf(next)}`);
    await waitFor(() => expect(getCalendar).toHaveBeenCalledWith(9, keyOf(plusDays(next, -1))));
    expect(await screen.findByRole("heading", { name: new RegExp(`^${longDay(next)}`) })).toBeInTheDocument();
    // Replaced, as the month paging is: one Back leaves the calendar.
    expect(screen.getByTestId("nav-type")).toHaveTextContent("REPLACE");

    await user.click(screen.getByRole("button", { name: "Previous week" }));
    await user.click(screen.getByRole("button", { name: "Previous week" }));
    const prev = plusDays(sunday, -7);
    expect(currentSearch()).toBe(`?view=week&week=${keyOf(prev)}`);
    await waitFor(() => expect(getCalendar).toHaveBeenCalledWith(9, keyOf(plusDays(prev, -1))));

    await user.click(screen.getByRole("button", { name: "This week" }));
    expect(currentSearch()).toBe("?view=week");
  });

  it("opens on the week the URL names, read from any day in it", async () => {
    const start = weekFrom(0, 3);
    renderPage(`/calendar?view=week&week=${keyOf(plusDays(start, 2))}`);

    await screen.findByRole("list", { name: /^The week of/ });
    expect(getCalendar).toHaveBeenCalledWith(9, keyOf(plusDays(start, -1)));
    expect(dayHeading(0)).toHaveAccessibleName(new RegExp(`^${longDay(start)}`));
  });

  it("puts an entry on its local day, and follows the kind filter", async () => {
    const user = userEvent.setup();
    const sunday = weekFrom(0);
    // Dated Monday, airing at 01:00 on Tuesday here.
    const at = plusDays(sunday, 2);
    at.setHours(1, 0, 0, 0);
    getCalendar.mockResolvedValue({
      calendar: [
        { ...episode("Andor", 3, keyOf(plusDays(sunday, 1))), airsAt: at.toISOString() },
        film("Dune", keyOf(plusDays(sunday, 4))),
      ],
    });
    renderPage("/calendar?view=week");

    await screen.findByText("Andor");
    expect(within(days()[2]!).getByText("Andor")).toBeInTheDocument();
    expect(within(days()[1]!).queryByText("Andor")).not.toBeInTheDocument();
    expect(within(days()[4]!).getByText("Dune")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Films" }));
    expect(screen.queryByText("Andor")).not.toBeInTheDocument();
    expect(within(days()[4]!).getByText("Dune")).toBeInTheDocument();
  });
});
