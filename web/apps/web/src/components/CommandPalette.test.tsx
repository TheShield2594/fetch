import { act, render, screen, waitFor, within } from "@testing-library/react";
import { useState } from "react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, useLocation, useNavigate } from "react-router";
import { useCommandPalette } from "../hooks/useCommandPalette";
import { resetDataCacheForTests, writeCache } from "../utils/dataCache";
import { SHELF_ITEMS_CACHE_KEY } from "../utils/libraryMatches";
import { loadRecentTitles, rememberTitle } from "../utils/recentTitles";
import type { SearchResult } from "../api";
import { ToastProvider } from "../hooks/useToast";
import { lockActiveProfile, ProfileContext } from "../hooks/useProfile";
import { ThemeContext } from "../hooks/useTheme";
import { signOut } from "../utils/signOut";
import { CommandPalette } from "./CommandPalette";
import { TitlePanelProvider } from "./media-detail/titlePanel";
import { NAV_DESTINATIONS } from "./navDestinations";
import { cacheKeys } from "../utils/cacheKeys";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { search: vi.fn() } };
});

// Stubbed, but statefully: opening a result is the palette's job, and the real
// panel would go fetching a bundle, a check-in and a rating to prove it.
vi.mock("./MediaDetailPanel", async () => {
  const { useState } = await import("react");
  return {
    DetailPanel: ({ item, onClose }: { item: SearchResult; onClose: () => void }) => (
      <div>
        <p>Detail panel: {item.name}</p>
        <button type="button" onClick={onClose}>close panel</button>
      </div>
    ),
    useDetailPanel: () => {
      const [selectedItem, setSelectedItem] = useState<SearchResult | null>(null);
      return {
        selectedItem,
        setSelectedItem,
        panelHistory: [],
        setPanelHistory: () => {},
        panelHistoryLoading: false,
        detail: null,
        detailLoading: false,
      };
    },
  };
});

// What the profile menu's controls do, checked from here by being called (#1291).
vi.mock("../hooks/useProfile", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../hooks/useProfile")>();
  return { ...actual, lockActiveProfile: vi.fn() };
});
vi.mock("../utils/signOut", () => ({ signOut: vi.fn().mockResolvedValue(undefined) }));

const { api } = await import("../api");
const search = vi.mocked(api.search);

function result(name: string, type: "movie" | "series" = "movie"): SearchResult {
  return {
    imdbId: `tt-${name.toLowerCase()}`,
    type,
    name,
    year: 2001,
    poster: null,
    description: null,
    genres: [],
    rating: null,
    inWatchlist: false,
    lists: [],
  };
}

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="path">{location.pathname + location.search}</p>;
}

function renderPalette(open = true) {
  const onClose = vi.fn();
  const view = render(
    <MemoryRouter initialEntries={["/"]}>
      <ToastProvider>
        {/* The shell's job in the app: it draws the panel the palette opens. */}
        <TitlePanelProvider pageTitle="Shelf" appName="Fetch">
          <CommandPalette open={open} onClose={onClose} />
          <LocationProbe />
        </TitlePanelProvider>
      </ToastProvider>
    </MemoryRouter>
  );
  return { ...view, onClose };
}

const path = () => screen.getByTestId("path").textContent;

beforeEach(() => {
  search.mockResolvedValue([]);
  resetDataCacheForTests();
});

describe("CommandPalette", () => {
  it("renders nothing until it is opened", () => {
    renderPalette(false);

    expect(screen.queryByRole("dialog", { name: "Command palette" })).not.toBeInTheDocument();
  });

  it("takes focus on open, so typing goes to the palette", async () => {
    renderPalette();

    await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());
  });

  it("runs the highlighted action on Enter, having arrowed down to it", async () => {
    const user = userEvent.setup();
    renderPalette();
    await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());

    // Shelf, Discover, Search — the third action down.
    await user.keyboard("{ArrowDown}{ArrowDown}{Enter}");

    await waitFor(() => expect(path()).toBe("/search"));
  });

  // #1072: one order for the rail, the More sheet and the palette.
  it("lists the destinations first, in the rail's order", () => {
    renderPalette();

    const labels = screen.getAllByRole("option").map((option) => option.textContent ?? "");
    const destinations = NAV_DESTINATIONS.map((item) => `Go to ${item.label}`);
    // "Sign in a TV" sits beside "Go to TV"; nothing else comes between them.
    expect(labels.slice(0, destinations.length + 1).filter((label) => label !== "Sign in a TV")).toEqual(destinations);
  });

  // #1071: /pair had no way in from any navigator.
  it.each(["sign in", "tv"])("offers Sign in a TV for %j, and goes to /pair", async (query) => {
    const user = userEvent.setup();
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), query);
    await user.click(await screen.findByRole("option", { name: "Sign in a TV" }));

    await waitFor(() => expect(path()).toBe("/pair"));
  });

  // #1207: "Home folders" doesn't say what it holds on its own.
  it("says what Home folders are under the label, and tells assistive tech too", () => {
    renderPalette();

    const folders = screen.getByRole("option", { name: "Go to Home folders" });
    expect(folders).toHaveTextContent("Rows on the TV's Home screen");
    expect(folders).toHaveAccessibleDescription("Rows on the TV's Home screen");
    // The others are as they were: a label and nothing under it.
    expect(screen.getByRole("option", { name: "Go to your profile" })).not.toHaveAttribute("aria-describedby");
  });

  it("keeps a kids profile out of the TV and Settings, and signing in a TV", () => {
    render(
      <MemoryRouter>
        <ProfileContext.Provider
          value={{
            profile: { id: "k", name: "Kid", hasPin: false, parental: { isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE", allowUnrated: false } },
            setProfile: vi.fn(),
            patchProfile: vi.fn(),
            setProfileLoadFailed: vi.fn(),
            switcherOpen: false,
            openSwitcher: vi.fn(),
            closeSwitcher: vi.fn(),
          }}
        >
          <ToastProvider>
            <TitlePanelProvider pageTitle="Shelf" appName="Fetch">
              <CommandPalette open onClose={vi.fn()} />
            </TitlePanelProvider>
          </ToastProvider>
        </ProfileContext.Provider>
      </MemoryRouter>
    );

    const labels = screen.getAllByRole("option").map((option) => option.textContent);
    expect(labels).toContain("Go to Calendar");
    for (const hidden of ["Go to TV", "Sign in a TV", "Go to Settings", "Go to Appearance", "Go to Home folders", "Go to Profiles"]) {
      expect(labels).not.toContain(hidden);
    }
  });

  it("stops at the first row rather than wrapping past the top", async () => {
    const user = userEvent.setup();
    renderPalette();
    await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());

    await user.keyboard("{ArrowDown}{ArrowUp}{ArrowUp}{Enter}");

    await waitFor(() => expect(path()).toBe("/"));
  });

  it("filters the actions as you type", async () => {
    const user = userEvent.setup();
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "settings");

    expect(screen.getByRole("option", { name: /go to settings/i })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /go to lists/i })).not.toBeInTheDocument();
  });

  // #1165: a setting is reachable from the palette by what is in its section.
  it.each([
    ["two-factor", /settings: account/i, "/settings?section=account"],
    ["trakt", /settings: trakt/i, "/settings?section=trakt"],
    ["access tokens", /settings: access tokens/i, "/settings?section=access-tokens"],
  ])("goes from %j to the Settings section that holds it", async (query, option, href) => {
    const user = userEvent.setup();
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), query);
    await user.click(await screen.findByRole("option", { name: option }));

    await waitFor(() => expect(path()).toBe(href));
  });

  it("names the setting inside a section that matched", async () => {
    const user = userEvent.setup();
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "recovery codes");

    expect(await screen.findByRole("option", { name: /settings: account.*recovery codes/i })).toBeInTheDocument();
  });

  it("leaves the admin's sections out for anyone else", async () => {
    const user = userEvent.setup();
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "invite");

    expect(screen.queryByRole("option", { name: /settings: invites/i })).not.toBeInTheDocument();
  });

  it("opens a title from the results without leaving the page", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "sol");
    await user.click(await screen.findByRole("option", { name: /Solaris/ }));

    expect(await screen.findByText("Detail panel: Solaris")).toBeInTheDocument();
    // Same page, with the title in its address.
    expect(path()).toBe("/?title=movie%3Att-solaris");
  });

  it("hands the palette back when that panel closes, query intact", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "sol");
    await user.click(await screen.findByRole("option", { name: /Solaris/ }));
    await user.click(screen.getByRole("button", { name: "close panel" }));

    expect(await screen.findByLabelText("Search everything")).toHaveValue("sol");
    expect(screen.getByRole("option", { name: /Solaris/ })).toBeInTheDocument();
  });

  it("Enter on the highlighted title opens it rather than running an action", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "sol");
    await screen.findByRole("option", { name: /Solaris/ });
    await user.keyboard("{Enter}");

    expect(await screen.findByText("Detail panel: Solaris")).toBeInTheDocument();
  });

  // Arrow keys move a highlight that decides what Enter does, while focus stays
  // in the input so typing keeps working. Which means the highlight has to be
  // published as `aria-activedescendant` — a background colour is not a state.
  it("publishes the highlighted row, not just its background", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    // "se" so the list holds the title *and* the actions it matches — with a
    // single option there is nowhere for ArrowDown to go.
    await user.type(input, "se");
    const solaris = await screen.findByRole("option", { name: /Solaris/ });

    expect(input).toHaveAttribute("role", "combobox");
    expect(input).toHaveAttribute("aria-expanded", "true");
    expect(solaris).toHaveAttribute("aria-selected", "true");
    expect(input).toHaveAttribute("aria-activedescendant", solaris.id);

    await user.keyboard("{ArrowDown}");

    await waitFor(() => {
      expect(solaris).toHaveAttribute("aria-selected", "false");
      expect(input.getAttribute("aria-activedescendant")).not.toBe(solaris.id);
    });
    // The options are reached through the input, so none of them is a tab stop.
    for (const option of screen.getAllByRole("option")) {
      expect(option).toHaveAttribute("tabindex", "-1");
    }
  });

  // Whatever aria-activedescendant names has to be in the document — through a
  // search that keeps the previous titles on screen while it runs, and a list
  // that shrinks under a highlight the arrow keys have already moved.
  const activeDescendantIsRendered = (input: HTMLElement) => {
    const id = input.getAttribute("aria-activedescendant");
    if (id === null) return;
    const target = document.getElementById(id);
    expect(target).not.toBeNull();
    expect(target).toHaveAttribute("role", "option");
  };

  it("never points at a row that isn't rendered", async () => {
    const user = userEvent.setup();
    search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    await user.type(input, "se");
    await screen.findByRole("option", { name: /Solaris/ });
    activeDescendantIsRendered(input);

    // A second search, held open. One shared promise, so releasing it settles
    // every call the debounce made rather than only the last.
    let release: () => void = () => {};
    const pending = new Promise<SearchResult[]>((r) => { release = () => r([]); });
    search.mockImplementation((type) => (type === "movie" ? pending : Promise.resolve([])));
    await user.type(input, "a");
    await waitFor(() => expect(screen.getByRole("listbox")).toHaveAttribute("aria-busy", "true"));
    activeDescendantIsRendered(input);

    await user.keyboard("{ArrowDown}{ArrowDown}{ArrowDown}");
    activeDescendantIsRendered(input);

    release();
    await waitFor(() => expect(screen.queryByRole("option", { name: /Solaris/ })).not.toBeInTheDocument());
    activeDescendantIsRendered(input);
  });

  it("points at nothing when there are no options to point at", async () => {
    const user = userEvent.setup();
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    await user.type(input, "zzzz");
    await waitFor(() => expect(screen.getAllByRole("option")).toHaveLength(1));
    await user.clear(input);
    // Nothing but the "See all" row was left, and it went with the query; the
    // destinations are back, and the highlight is on the first of them.
    activeDescendantIsRendered(input);
    expect(input).toHaveAttribute("aria-activedescendant", screen.getAllByRole("option")[0]!.id);
  });

  // #1292: the list held still while a search runs, and a fixed way on to Search.
  describe("while searching", () => {
    it("keeps the earlier titles on screen, dimmed, until the new ones replace them", async () => {
      const user = userEvent.setup();
      search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
      renderPalette();

      const input = screen.getByLabelText("Search everything");
      await user.type(input, "s");
      await waitFor(() => expect(screen.getByRole("listbox")).not.toHaveAttribute("aria-busy"));
      expect(screen.getByRole("option", { name: /Solaris/ })).not.toHaveClass("opacity-60");

      let release: () => void = () => {};
      const pending = new Promise<SearchResult[]>((r) => { release = () => r([result("Solaris 2")]); });
      search.mockImplementation((type) => (type === "movie" ? pending : Promise.resolve([])));
      await user.type(input, "o");

      await waitFor(() => expect(screen.getByRole("listbox")).toHaveAttribute("aria-busy", "true"));
      expect(screen.getByRole("option", { name: /Solaris/ })).toHaveClass("opacity-60");
      // Something is on screen, so no bare "Searching…" line in its place.
      expect(screen.queryByText("Searching…", { selector: "p:not([role=status])" })).not.toBeInTheDocument();

      await act(async () => {
        release();
      });
      await waitFor(() => expect(screen.getByRole("listbox")).not.toHaveAttribute("aria-busy"));
      expect(screen.getByRole("option", { name: /Solaris 2/ })).not.toHaveClass("opacity-60");
    });

    it("ends the list with \"See all results\", reachable by the arrow keys", async () => {
      const user = userEvent.setup();
      search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "sol");
      await screen.findByRole("option", { name: /Solaris/ });
      const options = screen.getAllByRole("option");
      expect(options.at(-1)).toHaveAccessibleName("See all results for “sol”");

      // Past the last row there is nowhere to go; Enter runs the row.
      await user.keyboard("{ArrowDown}".repeat(options.length + 2));
      expect(options.at(-1)).toHaveAttribute("aria-selected", "true");
      await user.keyboard("{Enter}");

      await waitFor(() => expect(path()).toBe("/search?q=sol"));
    });

    it("goes to Search on Enter during the debounce, whatever is highlighted", async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
        search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
        renderPalette();
        const input = screen.getByLabelText("Search everything");

        await user.type(input, "sol");
        await act(async () => {
          await vi.advanceTimersByTimeAsync(300);
        });
        expect(screen.getByRole("option", { name: /Solaris/ })).toHaveAttribute("aria-selected", "true");

        // A new letter, and Enter before the debounce has run the search.
        await user.type(input, "a");
        await user.keyboard("{Enter}");

        await waitFor(() => expect(path()).toBe("/search?q=sola"));
        expect(screen.queryByText("Detail panel: Solaris")).not.toBeInTheDocument();
      } finally {
        vi.useRealTimers();
      }
    });

    it("opens the highlighted row on Enter once the results are in", async () => {
      vi.useFakeTimers({ shouldAdvanceTime: true });
      try {
        const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
        search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
        renderPalette();

        await user.type(screen.getByLabelText("Search everything"), "sol");
        await act(async () => {
          await vi.advanceTimersByTimeAsync(300);
        });
        await user.keyboard("{Enter}");

        expect(await screen.findByText("Detail panel: Solaris")).toBeInTheDocument();
      } finally {
        vi.useRealTimers();
      }
    });
  });
  it("says search is unavailable instead of reporting no matches", async () => {
    const user = userEvent.setup();
    search.mockRejectedValue(new Error("TMDB is not configured"));
    renderPalette();

    await user.type(screen.getByLabelText("Search everything"), "sol");

    expect(await screen.findByText(/search isn.t working right now/i)).toBeInTheDocument();
  });

  /*
   * The debounce only ever cancelled the timer, which does nothing about a
   * request already on the wire — so whichever round trip finished last won,
   * and typing "dun" then "dune" could leave the results for "dun" sitting
   * under the query "dune".
   */
  it("shows the newest query's results even when an older search lands last", async () => {
    const user = userEvent.setup();
    let releaseStale: () => void = () => {};
    const stale = new Promise<SearchResult[]>((r) => {
      releaseStale = () => r([result("Dungeon")]);
    });
    search.mockImplementation((type, query) => {
      if (query === "dune") return Promise.resolve(type === "movie" ? [result("Dune")] : []);
      return type === "movie" ? stale : Promise.resolve([]);
    });
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    await user.type(input, "dun");
    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "dun", expect.any(AbortSignal)));
    await user.type(input, "e");
    expect(await screen.findByRole("option", { name: /Dune/ })).toBeInTheDocument();

    // The abandoned search finally answers. The mocked `api.search` ignores the
    // abort, which is the point: the request id has to be what keeps it out,
    // since a response already in flight when the signal fires still arrives.
    await act(async () => {
      releaseStale();
    });

    expect(screen.queryByRole("option", { name: /Dungeon/ })).not.toBeInTheDocument();
    expect(screen.getByRole("option", { name: /Dune/ })).toBeInTheDocument();
  });

  // The spinner belongs to the live search, so a superseded one clearing it
  // would report a finished search that is still running.
  it("keeps the spinner up when the search it replaced finishes", async () => {
    const user = userEvent.setup();
    let releaseStale: () => void = () => {};
    const stale = new Promise<SearchResult[]>((r) => { releaseStale = () => r([]); });
    const neverSettles = new Promise<SearchResult[]>(() => {});
    search.mockImplementation((_type, query) => (query === "dune" ? neverSettles : stale));
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    await user.type(input, "dun");
    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "dun", expect.any(AbortSignal)));
    await user.type(input, "e");
    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "dune", expect.any(AbortSignal)));

    await act(async () => {
      releaseStale();
    });

    expect(screen.getByText("Searching…", { selector: "p:not([role=status])" })).toBeInTheDocument();
  });

  // Emptying the box takes the effect's early return, which schedules no timer
  // — so the cleanup is the only thing standing between a request already in
  // flight and a set of results rendered under a query that is no longer there.
  it("shows nothing when the query is cleared out from under a running search", async () => {
    const user = userEvent.setup();
    let releaseAbandoned: () => void = () => {};
    const abandoned = new Promise<SearchResult[]>((r) => {
      releaseAbandoned = () => r([result("Solaris")]);
    });
    search.mockImplementation((type) => (type === "movie" ? abandoned : Promise.resolve([])));
    renderPalette();

    const input = screen.getByLabelText("Search everything");
    await user.type(input, "sol");
    await waitFor(() => expect(search).toHaveBeenCalledWith("movie", "sol", expect.any(AbortSignal)));
    await user.clear(input);

    await act(async () => {
      releaseAbandoned();
    });

    expect(screen.queryByRole("option", { name: /Solaris/ })).not.toBeInTheDocument();
    expect(input).toHaveValue("");
  });

  it("gives up the request when the palette closes", async () => {
    const user = userEvent.setup();
    const signals: AbortSignal[] = [];
    search.mockImplementation((_type, _query, signal) => {
      if (signal) signals.push(signal);
      return new Promise<SearchResult[]>(() => {});
    });
    const onClose = vi.fn();
    const palette = (open: boolean) => (
      <MemoryRouter initialEntries={["/"]}>
        <ToastProvider>
          <CommandPalette open={open} onClose={onClose} />
          <LocationProbe />
        </ToastProvider>
      </MemoryRouter>
    );
    const { rerender } = render(palette(true));

    await user.type(screen.getByLabelText("Search everything"), "sol");
    await waitFor(() => expect(signals.length).toBeGreaterThan(0));
    expect(signals.every((s) => !s.aborted)).toBe(true);

    // The palette stays mounted when it closes, so nothing else would stop it.
    rerender(palette(false));

    expect(signals.every((s) => s.aborted)).toBe(true);
  });

  it("closes on Escape", async () => {
    const user = userEvent.setup();
    const { onClose } = renderPalette();
    await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());

    await user.keyboard("{Escape}");

    await waitFor(() => expect(onClose).toHaveBeenCalled(), { timeout: 1000 });
  });

  it("opens on a clean slate the next time", async () => {
    const user = userEvent.setup();
    const onClose = vi.fn();
    const { rerender } = render(
      <MemoryRouter initialEntries={["/"]}>
        <ToastProvider>
          <CommandPalette open onClose={onClose} />
          <LocationProbe />
        </ToastProvider>
      </MemoryRouter>
    );
    await user.type(screen.getByLabelText("Search everything"), "sol");

    const palette = (open: boolean) => (
      <MemoryRouter initialEntries={["/"]}>
        <ToastProvider>
          <CommandPalette open={open} onClose={onClose} />
          <LocationProbe />
        </ToastProvider>
      </MemoryRouter>
    );
    rerender(palette(false));
    rerender(palette(true));

    expect(await screen.findByLabelText("Search everything")).toHaveValue("");
  });

  // #1075: open is a history entry, as the shell wires it.
  describe("history", () => {
    function Shell() {
      const { open, setOpen } = useCommandPalette();
      const navigate = useNavigate();
      const location = useLocation();
      return (
        <>
          <output data-testid="where">{location.pathname + location.search}</output>
          <button type="button" onClick={() => setOpen(true)}>Open palette</button>
          <button type="button" onClick={() => void navigate(-1)}>Browser back</button>
          <CommandPalette open={open} onClose={() => setOpen(false)} />
        </>
      );
    }
    const renderShell = () =>
      render(
        <MemoryRouter initialEntries={["/", "/stats"]} initialIndex={1}>
          <ToastProvider>
            <TitlePanelProvider pageTitle="Stats" appName="Fetch">
              <Shell />
            </TitlePanelProvider>
          </ToastProvider>
        </MemoryRouter>
      );
    const where = () => screen.getByTestId("where").textContent;
    const browserBack = () => userEvent.click(screen.getByRole("button", { name: "Browser back", hidden: true }));
    const paletteGone = () =>
      waitFor(() => expect(screen.queryByRole("dialog", { name: "Command palette" })).not.toBeInTheDocument());

    it("closes on Back and stays on the page", async () => {
      renderShell();
      await userEvent.click(screen.getByRole("button", { name: "Open palette" }));
      expect(screen.getByRole("dialog", { name: "Command palette" })).toBeInTheDocument();

      await browserBack();

      await paletteGone();
      expect(where()).toBe("/stats");
    });

    it("leaves no entry behind when closed with Escape", async () => {
      renderShell();
      await userEvent.click(screen.getByRole("button", { name: "Open palette" }));
      await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());
      await userEvent.keyboard("{Escape}");
      await paletteGone();

      await browserBack();

      expect(where()).toBe("/");
    });

    it("takes the palette's place with the page it goes to", async () => {
      renderShell();
      await userEvent.click(screen.getByRole("button", { name: "Open palette" }));
      await userEvent.click(screen.getByRole("option", { name: "Go to Calendar" }));
      await paletteGone();
      expect(where()).toBe("/calendar");

      await browserBack();

      expect(where()).toBe("/stats");
      expect(screen.queryByRole("dialog", { name: "Command palette" })).not.toBeInTheDocument();
    });

    it("walks back from a title to the palette, then off the palette", async () => {
      search.mockImplementation(async (type) => (type === "movie" ? [result("Solaris")] : []));
      renderShell();
      await userEvent.click(screen.getByRole("button", { name: "Open palette" }));
      await userEvent.type(screen.getByLabelText("Search everything"), "sol");
      await userEvent.click(await screen.findByRole("option", { name: /Solaris/ }));
      expect(await screen.findByText("Detail panel: Solaris")).toBeInTheDocument();

      await browserBack();
      expect(screen.queryByText("Detail panel: Solaris")).not.toBeInTheDocument();
      expect(screen.getByLabelText("Search everything")).toHaveValue("sol");

      await browserBack();
      await paletteGone();
      expect(where()).toBe("/stats");
    });
  });

  // #1295: the titles last opened, before anything is typed.
  describe("recent titles", () => {
    const remember = (...names: string[]) => {
      for (const name of names) rememberTitle({ imdbId: `tt-${name.toLowerCase()}`, type: "movie", name, year: 1999, poster: null });
    };
    const recentGroup = () => screen.queryByRole("group", { name: "Recent titles" });

    it("lists them, most recent first, above the destinations, and opens one", async () => {
      const user = userEvent.setup();
      remember("Arrival", "Dune", "Solaris");
      renderPalette();

      const group = recentGroup()!;
      expect(within(group).getAllByRole("option").map((o) => o.textContent)).toEqual([
        expect.stringContaining("Solaris"),
        expect.stringContaining("Dune"),
        expect.stringContaining("Arrival"),
      ]);
      // First in the list, so the arrow keys start on them.
      expect(screen.getAllByRole("option")[0]).toHaveTextContent("Solaris");

      await waitFor(() => expect(screen.getByLabelText("Search everything")).toHaveFocus());
      await user.keyboard("{ArrowDown}{Enter}");
      expect(await screen.findByText("Detail panel: Dune")).toBeInTheDocument();
    });

    it("never shows more than five", () => {
      remember("A1", "A2", "A3", "A4", "A5", "A6");
      renderPalette();

      expect(within(recentGroup()!).getAllByRole("option")).toHaveLength(5);
    });

    it("clears them, and the group goes", async () => {
      const user = userEvent.setup();
      remember("Arrival");
      renderPalette();

      await user.click(screen.getByRole("button", { name: "Clear recent titles" }));

      expect(recentGroup()).not.toBeInTheDocument();
      expect(screen.queryByText("Recent titles")).not.toBeInTheDocument();
      expect(loadRecentTitles()).toEqual([]);
    });

    it("is hidden once a query is typed", async () => {
      const user = userEvent.setup();
      remember("Arrival");
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "go");

      expect(recentGroup()).not.toBeInTheDocument();
      expect(screen.queryByRole("option", { name: /Arrival/ })).not.toBeInTheDocument();
    });

    it("shows nothing for a profile that has opened nothing", () => {
      renderPalette();

      expect(recentGroup()).not.toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Clear recent titles" })).not.toBeInTheDocument();
    });
  });

  // #1291: what the profile menu does, from the palette.
  describe("profile actions", () => {
    function renderWithProfile({ hasPin = false, kids = false } = {}) {
      const openSwitcher = vi.fn();
      const chooseTheme = vi.fn();
      const onClose = vi.fn();
      render(
        <MemoryRouter initialEntries={["/"]}>
          <ProfileContext.Provider
            value={{
              profile: {
                id: "p1",
                name: "Sam",
                hasPin,
                ...(kids ? { parental: { isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE" as const, allowUnrated: false } } : {}),
              },
              setProfile: vi.fn(),
              patchProfile: vi.fn(),
              setProfileLoadFailed: vi.fn(),
              switcherOpen: false,
              openSwitcher,
              closeSwitcher: vi.fn(),
            }}
          >
            <ThemeContext.Provider value={{ theme: "midnight", chooseTheme }}>
              <ToastProvider>
                <TitlePanelProvider pageTitle="Shelf" appName="Fetch">
                  <ClosingPalette onClose={onClose} />
                </TitlePanelProvider>
              </ToastProvider>
            </ThemeContext.Provider>
          </ProfileContext.Provider>
        </MemoryRouter>
      );
      return { openSwitcher, chooseTheme, onClose };
    }

    // The shell's part: onClose drops `open`, as popping the palette's history entry does.
    function ClosingPalette({ onClose }: { onClose: () => void }) {
      const [open, setOpen] = useState(true);
      return <CommandPalette open={open} onClose={() => { onClose(); setOpen(false); }} />;
    }

    beforeEach(() => {
      vi.mocked(lockActiveProfile).mockClear();
      vi.mocked(signOut).mockClear();
    });

    it("switches profile, closing the palette", async () => {
      const user = userEvent.setup();
      const { openSwitcher, onClose } = renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), "switch");
      await user.click(screen.getByRole("option", { name: "Switch profile" }));

      // Only once the palette has closed, so its focus trap has let go first.
      await waitFor(() => expect(openSwitcher).toHaveBeenCalledOnce());
      expect(onClose).toHaveBeenCalledOnce();
      expect(onClose.mock.invocationCallOrder[0]).toBeLessThan(openSwitcher.mock.invocationCallOrder[0]!);
    });

    it("locks a profile that has a PIN", async () => {
      const user = userEvent.setup();
      const { onClose } = renderWithProfile({ hasPin: true });

      await user.type(screen.getByLabelText("Search everything"), "lock");
      await user.click(screen.getByRole("option", { name: "Lock Sam" }));

      // After the palette has closed (and dropped its history entry), so it
      // doesn't come back when the shell returns from the profile picker.
      await waitFor(() => expect(lockActiveProfile).toHaveBeenCalledOnce());
      expect(onClose.mock.invocationCallOrder[0]).toBeLessThan(vi.mocked(lockActiveProfile).mock.invocationCallOrder[0]!);
    });

    it("offers no lock without a PIN", async () => {
      const user = userEvent.setup();
      renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), "lock");

      expect(screen.queryByRole("option", { name: /^Lock/ })).not.toBeInTheDocument();
    });

    it("signs out", async () => {
      const user = userEvent.setup();
      renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), "sign out");
      await user.click(screen.getByRole("option", { name: "Sign out" }));

      expect(signOut).toHaveBeenCalledOnce();
    });

    it("keeps switch, lock, theme and sign out for a kids profile", async () => {
      const user = userEvent.setup();
      renderWithProfile({ hasPin: true, kids: true });
      const input = screen.getByLabelText("Search everything");

      for (const [query, name] of [["switch", "Switch profile"], ["lock", "Lock Sam"], ["sign out", "Sign out"], ["light", /Theme: Light/]] as const) {
        await user.clear(input);
        await user.type(input, query);
        expect(screen.getByRole("option", { name })).toBeInTheDocument();
      }
    });

    it("lists no themes until the query asks for one", () => {
      renderWithProfile();

      expect(screen.queryByRole("option", { name: /^Theme:/ })).not.toBeInTheDocument();
    });

    it("offers every theme for \"theme\", marking the current one", async () => {
      const user = userEvent.setup();
      renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), "theme");

      const themes = screen.getAllByRole("option", { name: /^Theme:/ }).map((option) => option.textContent);
      expect(themes).toEqual([
        "Theme: Fetch",
        "Theme: Light",
        "Theme: Glass",
        "Theme: Midnight CinemaCurrent",
        "Theme: Matinee",
        "Theme: Match system",
      ]);
    });

    it.each([
      ["midnight", /Theme: Midnight Cinema/, "midnight"],
      ["matinee", /Theme: Matinee/, "matinee"],
      ["match system", /Theme: Match system/, "system"],
    ])("goes from %j to choosing that theme", async (query, name, id) => {
      const user = userEvent.setup();
      const { chooseTheme } = renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), query);
      await user.click(screen.getByRole("option", { name }));

      expect(chooseTheme).toHaveBeenCalledWith(id);
    });

    it("finds the dark themes for \"dark\", and not Light", async () => {
      const user = userEvent.setup();
      renderWithProfile();

      await user.type(screen.getByLabelText("Search everything"), "dark");

      expect(screen.getByRole("option", { name: /Theme: Fetch/ })).toBeInTheDocument();
      expect(screen.queryByRole("option", { name: /Theme: Light/ })).not.toBeInTheDocument();
    });
  });

  // #1293: one list, by name, from what the rail last loaded.
  describe("lists", () => {
    const cacheLists = () =>
      writeCache(cacheKeys.listsAll, [
        { id: "watchlist", name: "Watchlist", kind: "watchlist", itemCount: 12 },
        { id: "l-horror", name: "October horror", kind: "custom", itemCount: 9 },
        { id: "l-heist", name: "Heist nights", kind: "custom", itemCount: 4 },
      ]);

    it("opens a list whose name has the query in it", async () => {
      const user = userEvent.setup();
      cacheLists();
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "HORR");
      expect(screen.queryByRole("option", { name: /Open list: Heist/ })).not.toBeInTheDocument();
      await user.click(screen.getByRole("option", { name: "Open list: October horror" }));

      await waitFor(() => expect(path()).toBe("/lists?list=l-horror"));
    });

    it("comes after the destinations and before Settings", async () => {
      const user = userEvent.setup();
      cacheLists();
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "list");

      const labels = screen.getAllByRole("option").map((option) => option.textContent ?? "");
      const at = labels.indexOf("Open list: Watchlist");
      expect(at).toBeGreaterThan(labels.indexOf("Go to Lists"));
      const firstSetting = labels.findIndex((label) => label.startsWith("Settings:"));
      expect(firstSetting === -1 || firstSetting > at).toBe(true);
    });

    it("shows none without a query", () => {
      cacheLists();
      renderPalette();

      expect(screen.queryByRole("option", { name: /^Open list:/ })).not.toBeInTheDocument();
    });

    it("shows none with nothing cached, and asks the server for nothing", async () => {
      const user = userEvent.setup();
      const fetchSpy = vi.spyOn(globalThis, "fetch");
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "horror");

      expect(screen.queryByRole("option", { name: /^Open list:/ })).not.toBeInTheDocument();
      expect(fetchSpy).not.toHaveBeenCalled();
      fetchSpy.mockRestore();
    });
  });

  // #1208: a library title could be missing from the quick matches.
  describe("library titles", () => {
    const cacheLibrary = (...names: string[]) =>
      writeCache(
        SHELF_ITEMS_CACHE_KEY,
        names.map((name) => ({
          listId: "watchlist",
          type: "movie",
          imdbId: `tt-${name.toLowerCase()}`,
          addedAt: "2026-01-01T00:00:00Z",
          metadata: { name, poster: null, year: 2016, genres: [], rating: null },
        }))
      );

    it("shows a library title before the search answers, and keeps it when the search finds nothing", async () => {
      const user = userEvent.setup();
      cacheLibrary("Arrival", "Dune");
      let release: () => void = () => {};
      const pending = new Promise<SearchResult[]>((r) => { release = () => r([]); });
      search.mockReturnValue(pending);
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "arr");

      expect(screen.getByRole("option", { name: /Arrival/ })).toBeInTheDocument();
      expect(screen.queryByRole("option", { name: /Dune/ })).not.toBeInTheDocument();
      release();
      await waitFor(() => expect(screen.queryByText("Searching…", { selector: "p:not([role=status])" })).not.toBeInTheDocument());
      expect(screen.getByRole("option", { name: /Arrival/ })).toBeInTheDocument();
      expect(screen.queryByText(/no quick matches/i)).not.toBeInTheDocument();
    });

    it("lists a title the search also found once, and moves on to the search's own", async () => {
      const user = userEvent.setup();
      cacheLibrary("Arrival");
      search.mockImplementation(async (type) => (type === "movie" ? [result("Arrival"), result("Arrival of the Fittest")] : []));
      renderPalette();

      const input = screen.getByLabelText("Search everything");
      await user.type(input, "arr");
      await screen.findByRole("option", { name: /Arrival of the Fittest/ });

      const titles = screen.getAllByRole("option").filter((option) => option.textContent?.includes("Arrival"));
      // The library's Arrival (2016), once, then the search's other title.
      expect(titles).toHaveLength(2);
      expect(titles[0]).toHaveTextContent("Arrival2016");
      expect(titles[1]).toHaveTextContent("Arrival of the Fittest2001");

      // Arrow from the library row to the search's row, and open it.
      await user.keyboard("{ArrowDown}{Enter}");
      expect(await screen.findByText("Detail panel: Arrival of the Fittest")).toBeInTheDocument();
    });

    it("is the same as before with nothing cached", async () => {
      const user = userEvent.setup();
      renderPalette();

      await user.type(screen.getByLabelText("Search everything"), "arr");

      expect(await screen.findByText(/no quick matches/i)).toBeInTheDocument();
    });
  });
});
