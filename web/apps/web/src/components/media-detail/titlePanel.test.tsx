import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { MemoryRouter, useLocation, useNavigate } from "react-router";
import type { SearchResult } from "../../api";
import { ToastProvider } from "../../hooks/useToast";
import { parseTitleParam, TitlePanelProvider, titleHref, useOnTitleClose, useTitlePanel } from "./titlePanel";

// The panel and its loader have suites of their own. What is under test here is
// the address: which title the URL names, and what Back, Close and a reload do.
vi.mock("../MediaDetailPanel", async () => {
  const { useState } = await import("react");
  return {
    DetailPanel: ({
      item,
      onClose,
      onSelectItem,
      episodeParam,
    }: {
      item: SearchResult;
      onClose: () => void;
      onSelectItem: (item: SearchResult) => void;
      episodeParam?: string | null;
    }) => {
      // Which mount of the panel this is: a hop must not start a new one.
      const [mount] = useState(() => (mounts.count += 1));
      if (item.name === "Explodes") throw new Error("a title whose data breaks the panel");
      return (
      <div>
        <p>Panel: {item.name}</p>
        <p data-testid="mount">{mount}</p>
        <p data-testid="episode">{episodeParam ?? ""}</p>
        <button type="button" onClick={onClose}>close panel</button>
        <button type="button" onClick={() => onSelectItem(title("tt-next", "Stalker"))}>more like this</button>
      </div>
      );
    },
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

const mounts = vi.hoisted(() => ({ count: 0 }));

// The client's count of writes sent, which the close callback compares across
// the time the panel was open. Moved by hand here rather than by real requests.
const writes = vi.hoisted(() => ({ count: 0 }));
vi.mock("../../api/client", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../../api/client")>()),
  getWriteCount: () => writes.count,
}));

function title(imdbId: string, name: string, type: "movie" | "series" = "movie"): SearchResult {
  return {
    imdbId,
    type,
    name,
    year: null,
    poster: null,
    description: null,
    genres: [],
    rating: null,
    inWatchlist: false,
    lists: [],
  };
}

const onClosed = vi.fn();

function Page() {
  const { openTitle } = useTitlePanel();
  const location = useLocation();
  const navigate = useNavigate();
  useOnTitleClose(onClosed);
  return (
    <div>
      <p data-testid="url">{location.pathname + location.search}</p>
      <button type="button" onClick={() => openTitle(title("tt-solaris", "Solaris"))}>open Solaris</button>
      <button type="button" onClick={() => openTitle(title("tt-bad", "Explodes"))}>open broken</button>
      <button type="button" onClick={() => openTitle(title("tt-sev", "Severance", "series"), { episode: "2x5" })}>
        open Severance 2x5
      </button>
      <button type="button" onClick={() => openTitle(title("tt-sev", "Severance", "series"), { episode: "1x3" })}>
        open Severance 1x3
      </button>
      <button type="button" onClick={() => void navigate(-1)}>back</button>
      <button type="button" onClick={() => void navigate(1)}>forward</button>
    </div>
  );
}

function renderAt(...entries: string[]) {
  return render(
    <MemoryRouter initialEntries={entries} initialIndex={entries.length - 1}>
      <ToastProvider>
        <TitlePanelProvider pageTitle="Lists · Fetch" appName="Fetch">
          <Page />
        </TitlePanelProvider>
      </ToastProvider>
    </MemoryRouter>
  );
}

const url = () => screen.getByTestId("url").textContent;

describe("title panel address", () => {
  // #1304
  describe("at an episode", () => {
    it("puts the episode beside the title, and hands it to the panel", async () => {
      const user = userEvent.setup();
      renderAt("/history");

      await user.click(screen.getByRole("button", { name: "open Severance 2x5" }));

      expect(url()).toBe("/history?title=series%3Att-sev&episode=2x5");
      expect(screen.getByTestId("episode")).toHaveTextContent("2x5");
    });

    it("moves to another episode of the title already open in place", async () => {
      const user = userEvent.setup();
      renderAt("/history");
      await user.click(screen.getByRole("button", { name: "open Severance 2x5" }));
      const mount = screen.getByTestId("mount").textContent;

      await user.click(screen.getByRole("button", { name: "open Severance 1x3" }));
      expect(url()).toBe("/history?title=series%3Att-sev&episode=1x3");
      expect(screen.getByTestId("episode")).toHaveTextContent("1x3");
      expect(screen.getByTestId("mount").textContent).toBe(mount);

      // Replaced, not pushed: one Back leaves the panel.
      await user.click(screen.getByRole("button", { name: "back" }));
      expect(url()).toBe("/history");
    });

    it("drops the episode on a hop to another title", async () => {
      const user = userEvent.setup();
      renderAt("/history");
      await user.click(screen.getByRole("button", { name: "open Severance 2x5" }));

      await user.click(screen.getByRole("button", { name: "more like this" }));

      expect(url()).toBe("/history?title=movie%3Att-next");
    });

    it("drops both on close", async () => {
      const user = userEvent.setup();
      renderAt("/history");
      await user.click(screen.getByRole("button", { name: "open Severance 2x5" }));

      await user.click(screen.getByRole("button", { name: "close panel" }));

      expect(url()).toBe("/history");
    });

    it("drops both on close from a pasted link, which has nothing to go back to", async () => {
      const user = userEvent.setup();
      renderAt("/history?title=series:tt-sev&episode=2x5");
      expect(await screen.findByTestId("episode")).toHaveTextContent("2x5");

      await user.click(screen.getByRole("button", { name: "close panel" }));

      expect(url()).toBe("/history");
    });
  });

  it("parses only a type and an id it recognises", () => {
    expect(parseTitleParam("series:tt0903747")).toEqual({ type: "series", imdbId: "tt0903747" });
    expect(parseTitleParam("movie:tmdb:603")).toEqual({ type: "movie", imdbId: "tmdb:603" });
    expect(parseTitleParam("episode:tt1")).toBeNull();
    expect(parseTitleParam("tt0903747")).toBeNull();
    expect(parseTitleParam("movie:")).toBeNull();
    expect(parseTitleParam(null)).toBeNull();
  });

  it("builds a link that round-trips", () => {
    const href = titleHref("/calendar", { type: "series", imdbId: "tt1" });
    expect(parseTitleParam(new URL(href, "https://x.test").searchParams.get("title"))).toEqual({
      type: "series",
      imdbId: "tt1",
    });
  });

  it("puts the title in the URL when one is opened, keeping the page's own parameters", async () => {
    const user = userEvent.setup();
    renderAt("/lists?list=abc");

    await user.click(screen.getByRole("button", { name: "open Solaris" }));

    expect(await screen.findByText("Panel: Solaris")).toBeInTheDocument();
    expect(url()).toBe("/lists?list=abc&title=movie%3Att-solaris");
    expect(document.title).toBe("Solaris · Fetch");
  });

  it("closes on Back, and reopens on Forward", async () => {
    const user = userEvent.setup();
    renderAt("/lists");

    await user.click(screen.getByRole("button", { name: "open Solaris" }));
    await screen.findByText("Panel: Solaris");

    await user.click(screen.getByRole("button", { name: "back" }));
    await waitFor(() => expect(screen.queryByText("Panel: Solaris")).toBeNull());
    expect(url()).toBe("/lists");
    expect(document.title).toBe("Lists · Fetch");

    await user.click(screen.getByRole("button", { name: "forward" }));
    expect(await screen.findByText("Panel: Solaris")).toBeInTheDocument();
  });

  it("walks recommendation hops with Back, and leaves all of them with Close", async () => {
    const user = userEvent.setup();
    renderAt("/lists");

    await user.click(screen.getByRole("button", { name: "open Solaris" }));
    await user.click(await screen.findByRole("button", { name: "more like this" }));
    expect(await screen.findByText("Panel: Stalker")).toBeInTheDocument();
    expect(url()).toBe("/lists?title=movie%3Att-next");

    // Back is one hop: the title that was open before.
    await user.click(screen.getByRole("button", { name: "back" }));
    expect(await screen.findByText("Panel: Solaris")).toBeInTheDocument();

    // Close from two deep goes all the way out, not to the previous title.
    await user.click(screen.getByRole("button", { name: "more like this" }));
    await screen.findByText("Panel: Stalker");
    onClosed.mockClear();
    await user.click(screen.getByRole("button", { name: "close panel" }));

    await waitFor(() => expect(url()).toBe("/lists"));
    expect(screen.queryByText(/^Panel:/)).toBeNull();
    expect(onClosed).toHaveBeenCalledTimes(1);
    // Every title shown on the way, once each, so a page can refresh just those.
    expect(onClosed).toHaveBeenCalledWith({
      wrote: false,
      titles: [
        { type: "movie", imdbId: "tt-solaris" },
        { type: "movie", imdbId: "tt-next" },
      ],
    });
  });

  it("keeps the same panel across a recommendation hop rather than remounting it (#1086)", async () => {
    // Remounting replayed the scrim fade and the panel's pop, and passed the
    // scroll lock's count through zero, on every hop.
    const user = userEvent.setup();
    renderAt("/lists");

    await user.click(screen.getByRole("button", { name: "open Solaris" }));
    const mount = (await screen.findByTestId("mount")).textContent;
    await user.click(screen.getByRole("button", { name: "more like this" }));

    expect(await screen.findByText("Panel: Stalker")).toBeInTheDocument();
    expect(screen.getByTestId("mount").textContent).toBe(mount);
  });

  it("tells the page whether anything was written while the panel was open", async () => {
    const user = userEvent.setup();
    renderAt("/lists");

    // Looked, and closed: nothing for the page to reload.
    await user.click(screen.getByRole("button", { name: "open Solaris" }));
    await screen.findByText("Panel: Solaris");
    onClosed.mockClear();
    await user.click(screen.getByRole("button", { name: "close panel" }));
    const solaris = [{ type: "movie", imdbId: "tt-solaris" }];
    await waitFor(() => expect(onClosed).toHaveBeenCalledWith({ wrote: false, titles: solaris }));

    // A write before opening doesn't count; one while open does.
    writes.count += 1;
    await user.click(screen.getByRole("button", { name: "open Solaris" }));
    await screen.findByText("Panel: Solaris");
    writes.count += 1;
    onClosed.mockClear();
    await user.click(screen.getByRole("button", { name: "close panel" }));
    // A fresh run: the titles of the last one are not carried into it.
    await waitFor(() => expect(onClosed).toHaveBeenCalledWith({ wrote: true, titles: solaris }));
  });

  it("shows the title a cold URL names, and closes it in place", async () => {
    const user = userEvent.setup();
    renderAt("/calendar?title=series%3Att-severance");

    // Nothing is known about it yet but its id, which stands in for the name
    // until the bundle arrives — and is not a name fit for the tab.
    expect(await screen.findByText("Panel: tt-severance")).toBeInTheDocument();
    expect(document.title).toBe("Lists · Fetch");

    // No entry behind it that the app pushed, so Close rewrites this one.
    await user.click(screen.getByRole("button", { name: "close panel" }));
    await waitFor(() => expect(url()).toBe("/calendar"));
  });

  it("leaves in one Close after hopping from a cold title, with Back still walking the hops", async () => {
    const user = userEvent.setup();
    renderAt("/calendar?title=series%3Att-severance");
    await screen.findByText("Panel: tt-severance");

    await user.click(screen.getByRole("button", { name: "more like this" }));
    await screen.findByText("Panel: Stalker");

    // Back is still one hop, to the title the link named.
    await user.click(screen.getByRole("button", { name: "back" }));
    expect(await screen.findByText("Panel: tt-severance")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "forward" }));
    await screen.findByText("Panel: Stalker");

    // Going back one entry would land on that title, still open. Close gets out.
    await user.click(screen.getByRole("button", { name: "close panel" }));
    await waitFor(() => expect(url()).toBe("/calendar"));
    expect(screen.queryByText(/^Panel:/)).toBeNull();
  });

  // The panel sits outside every page's error boundary now. A title that
  // breaks it must cost that title, not the navigation around it.
  it("closes a panel that throws, and leaves the page standing", async () => {
    const user = userEvent.setup();
    const consoleError = vi.spyOn(console, "error").mockImplementation(() => {});
    try {
      renderAt("/lists");

      await user.click(screen.getByRole("button", { name: "open broken" }));

      await waitFor(() => expect(url()).toBe("/lists"));
      expect(screen.getByRole("button", { name: "open Solaris" })).toBeInTheDocument();
      expect(await screen.findByText("That title could not be shown")).toBeInTheDocument();

      // …and the next title opens as if nothing had happened.
      await user.click(screen.getByRole("button", { name: "open Solaris" }));
      expect(await screen.findByText("Panel: Solaris")).toBeInTheDocument();
    } finally {
      consoleError.mockRestore();
    }
  });

  it("ignores a title parameter it cannot parse", () => {
    renderAt("/lists?title=nonsense");
    expect(screen.queryByText(/^Panel:/)).toBeNull();
  });
});
