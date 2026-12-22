import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import type { CatalogList } from "../api";
import { invalidate } from "../utils/dataCache";
import { PIN_KEY, SIDEBAR_MANAGE_ITEMS, SIDEBAR_NAV_ITEMS, Sidebar, initialPinned } from "./Sidebar";
import { cachePrefixes } from "../utils/cacheKeys";

// The rail reads two things besides its routes: the profile's lists, which it
// fetches itself (they are on screen long before anyone visits /lists), and the
// shell's health report, which the Settings page shares. Both are stubbed here
// so this file stays about the rail.
const lists = vi.hoisted(() => ({
  value: [] as CatalogList[],
  shared: [] as CatalogList[],
  // When set, answers the shared request in place of `shared`.
  respondShared: null as null | (() => Promise<{ lists: CatalogList[] }>),
}));
vi.mock("../api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api")>()),
  api: { getLists: vi.fn(async () => ({ lists: lists.value })) },
}));
// #1016: the rail's "Shared with you" rows ask the client directly.
vi.mock("../api/client", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api/client")>();
  return {
    ...actual,
    request: (path: string, init?: RequestInit) =>
      path === "/lists/shared?fields=summary"
        ? (lists.respondShared?.() ?? Promise.resolve({ lists: lists.shared }))
        : actual.request(path, init),
  };
});

const health = vi.hoisted(() => ({
  value: {} as Record<string, { tone: "ok" | "warn" | "bad" | "idle"; label: string }>,
}));
vi.mock("../hooks/useSettingsHealth", () => ({
  useSettingsHealth: () => ({ sections: health.value, refresh: () => {} }),
}));

const list = (over: Partial<CatalogList> = {}): CatalogList => ({
  id: "l1",
  name: "Watchlist",
  kind: "watchlist",
  itemCount: 0,
  ...over,
});

// The rail is `hidden sm:flex`, and it asks `matchMedia` whether it is on screen
// before offering its one-time tip. The shared setup stubs every query as
// unmatched, which would be a phone — where there is no rail to hint about.
beforeEach(() => {
  lists.value = [];
  lists.shared = [];
  lists.respondShared = null;
  health.value = {};
  vi.stubGlobal("matchMedia", (query: string) => ({
    matches: query === "(min-width: 640px)",
    media: query,
    onchange: null,
    addListener() {},
    removeListener() {},
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent: () => false,
  }));
});

function renderSidebar(pinned = false, path = "/") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Sidebar pinned={pinned} onPinnedChange={() => {}} />
    </MemoryRouter>
  );
}

/** Every rail row announcing itself as the page you are on. Should be one. */
const currentRows = () =>
  [...screen.getByRole("navigation", { name: "Primary" }).querySelectorAll('[aria-current="page"]')].map(
    (el) => el.textContent
  );

// The rail's width is the only thing that says "expanded" — the labels stay in
// the DOM either way, which is exactly why hover-only expansion was invisible
// to a keyboard user rather than merely inconvenient.
//
// Compared as the authored `calc()` rather than a pixel count: the rail adds
// `env(safe-area-inset-left)` so its material can run under a landscape notch
// while its rows stay clear of one, and jsdom neither resolves `env()` nor
// evaluates `calc()`. Read off the inline style, not `toHaveStyle`: that goes
// through `getComputedStyle`, which jsdom now resolves `rem` to `px` in, so the
// comparison would hinge on jsdom's root font size rather than on the rail.
const COLLAPSED_WIDTH = "calc(4rem + env(safe-area-inset-left))";
const EXPANDED_WIDTH = "calc(15rem + env(safe-area-inset-left))";

const rail = () => screen.getByRole("navigation", { name: "Primary" }).parentElement as HTMLElement;

describe("Sidebar", () => {
  /*
   * `NavLink` matches the pathname and nothing else, and the list rows differ
   * only by their query string — so all of them, plus the "All Lists" row that
   * `end` was supposed to hold back, announced themselves as the current page
   * at once. Three answers to "where am I", and the marker takes the first one
   * it finds, so it parked on the wrong row too.
   */
  it("marks exactly one row current on a list route, and it is the open list", async () => {
    lists.value = [
      list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 }),
      list({ id: "m", name: "Movie Night", kind: "custom", itemCount: 2 }),
    ];
    renderSidebar(true, "/lists?list=m");

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await within(nav).findByRole("link", { name: /Movie Night/ });

    expect(currentRows()).toHaveLength(1);
    expect(within(nav).getByRole("link", { name: /Movie Night/ })).toHaveAttribute("aria-current", "page");
  });

  // #1016: lists shared with this profile have a group of their own, and the
  // open one is the row you are on.
  it("lists the lists shared with the profile under Shared with you", async () => {
    lists.value = [list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 })];
    lists.shared = [
      list({ id: "s", name: "Sam's picks", kind: "custom", itemCount: 4, role: "view", owner: { profileId: "p", name: "Sam" } }),
    ];
    renderSidebar(true, "/lists?list=s");

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const row = await within(nav).findByRole("link", { name: /Sam's picks/ });

    expect(within(nav).getByText("Shared with you")).toBeInTheDocument();
    expect(row).toHaveAttribute("title", "Sam");
    expect(currentRows()).toEqual(["Sam's picks4"]);
  });

  // A list mutation invalidates the shared rows; the pinned rail asks again
  // instead of keeping the old counts until it remounts.
  it("refreshes the shared rows when a mutation invalidates them", async () => {
    lists.value = [list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 })];
    const shared = (itemCount: number) =>
      list({ id: "s", name: "Sam's picks", kind: "custom", itemCount, role: "edit", owner: { profileId: "p", name: "Sam" } });
    lists.shared = [shared(4)];
    renderSidebar(true, "/lists");
    const nav = screen.getByRole("navigation", { name: "Primary" });
    expect(await within(nav).findByRole("link", { name: /Sam's picks/ })).toHaveTextContent("4");

    lists.shared = [shared(5)];
    act(() => invalidate(cachePrefixes.lists));

    await waitFor(() => expect(within(nav).getByRole("link", { name: /Sam's picks/ })).toHaveTextContent("5"));
  });

  it("asks again when a second mutation lands while the first refetch is out, and drops the older answer", async () => {
    const shared = (itemCount: number) =>
      list({ id: "s", name: "Sam's picks", kind: "custom", itemCount, role: "edit", owner: { profileId: "p", name: "Sam" } });
    lists.shared = [shared(4)];
    renderSidebar(true, "/lists");
    const nav = screen.getByRole("navigation", { name: "Primary" });
    expect(await within(nav).findByRole("link", { name: /Sam's picks/ })).toHaveTextContent("4");

    const answers: Array<(value: { lists: CatalogList[] }) => void> = [];
    lists.respondShared = () => new Promise((resolve) => answers.push(resolve));
    act(() => invalidate(cachePrefixes.lists));
    await waitFor(() => expect(answers).toHaveLength(1));
    // The cache entry is gone while that request runs; this one must still be heard.
    act(() => invalidate(cachePrefixes.lists));
    await waitFor(() => expect(answers).toHaveLength(2));

    await act(async () => answers[1]!({ lists: [shared(6)] }));
    await act(async () => answers[0]!({ lists: [shared(5)] }));
    expect(within(nav).getByRole("link", { name: /Sam's picks/ })).toHaveTextContent("6");
  });

  it("drops an answer that arrives between an invalidation and the next render", async () => {
    const shared = (itemCount: number) =>
      list({ id: "s", name: "Sam's picks", kind: "custom", itemCount, role: "edit", owner: { profileId: "p", name: "Sam" } });
    lists.shared = [shared(4)];
    renderSidebar(true, "/lists");
    const nav = screen.getByRole("navigation", { name: "Primary" });
    expect(await within(nav).findByRole("link", { name: /Sam's picks/ })).toHaveTextContent("4");

    const answers: Array<(value: { lists: CatalogList[] }) => void> = [];
    lists.respondShared = () => new Promise((resolve) => answers.push(resolve));
    act(() => invalidate(cachePrefixes.lists));
    await waitFor(() => expect(answers).toHaveLength(1));
    // Outside act, so React has not rendered or run cleanups when the old
    // answer lands right after the second invalidation.
    invalidate(cachePrefixes.lists);
    answers[0]!({ lists: [shared(5)] });
    await act(async () => {});
    await waitFor(() => expect(answers).toHaveLength(2));
    await act(async () => answers[1]!({ lists: [shared(6)] }));
    expect(within(nav).getByRole("link", { name: /Sam's picks/ })).toHaveTextContent("6");
  });

  // The bare page is its own destination: with no `?list=`, the row that
  // manages the lists is the one you are on.
  it("marks All Lists current only when no list is open", async () => {
    lists.value = [list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 })];
    renderSidebar(true, "/lists");

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await within(nav).findByRole("link", { name: /Watchlist/ });

    expect(currentRows()).toHaveLength(1);
    expect(within(nav).getByRole("link", { name: "All lists" })).toHaveAttribute("aria-current", "page");
  });

  /*
   * The source rows are shortcuts into Settings, not destinations of their
   * own — the Settings row above them is the page. As NavLinks they all lit up
   * beside it the moment you arrived there.
   */
  /*
   * The rail was a menu of routes with a column of empty space under it. A
   * source list on the platform carries the app's own contents: your lists by
   * name, with how many are in each. "Lists" as a single row is a menu item —
   * it makes you open a page to find out that the watchlist has 27 things in it.
   */
  it("lists the lists themselves, with what is in each", async () => {
    lists.value = [
      list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 27 }),
      list({ id: "m", name: "Movie Night", kind: "custom", itemCount: 9 }),
    ];
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const row = await within(nav).findByRole("link", { name: /Watchlist/ });
    expect(row).toHaveAttribute("href", "/lists?list=w");
    expect(row).toHaveTextContent("27");
    expect(within(nav).getByRole("link", { name: /Movie Night/ })).toHaveAttribute("href", "/lists?list=m");
    expect(within(nav).getByText("Lists")).toBeInTheDocument();
  });

  /*
   * The collection is the one list nobody makes or fills by hand — a Trakt
   * import of owned titles does it — so at zero its row was a count next to
   * nothing, and the Lists index already hid it (#991). The rail answers by
   * the same shared rule, and a watchlist at zero is still the add target,
   * so it stays.
   */
  it("leaves the empty collection off the rail, as the Lists page does", async () => {
    lists.value = [
      list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 0 }),
      list({ id: "c", name: "Collection", kind: "collection", itemCount: 0 }),
    ];
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await within(nav).findByRole("link", { name: /Watchlist/ });

    expect(within(nav).queryByRole("link", { name: /Collection/ })).not.toBeInTheDocument();
    expect(within(nav).queryByRole("link", { name: /Owned/ })).not.toBeInTheDocument();
  });

  /*
   * "Collection" is also what TV Home folders and franchises are called; what
   * this list holds is everything marked owned, so once there is something in
   * it that is its row's name (#991). A renamed name is the owner's own words
   * and would show as given.
   */
  it("calls the collection Owned once something is in it", async () => {
    lists.value = [
      list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 }),
      list({ id: "c", name: "Collection", kind: "collection", itemCount: 4 }),
    ];
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const row = await within(nav).findByRole("link", { name: /Owned/ });

    expect(row).toHaveAttribute("href", "/lists?list=c");
    expect(row).toHaveTextContent("4");
    expect(within(nav).queryByRole("link", { name: /Collection/ })).not.toBeInTheDocument();
  });

  /*
   * The page that makes and renames lists sits at the foot of the group it
   * manages. With no lists yet there is no group to head — just the one row,
   * so /lists stays reachable on a fresh install without an empty heading.
   */
  it("keeps the page that manages lists at the foot of the list group", async () => {
    lists.value = [list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 })];
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const all = await within(nav).findByRole("link", { name: "All lists" });
    expect(all).toHaveAttribute("href", "/lists");
  });

  it("draws no Lists heading over a profile with no lists, only the Lists row", async () => {
    const { api } = await import("../api");
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await waitFor(() => expect(vi.mocked(api.getLists)).toHaveBeenCalled());
    expect(within(nav).getByRole("link", { name: "Lists" })).toHaveAttribute("href", "/lists");
    expect(within(nav).queryByText("All lists")).toBeNull();
    expect(nav.querySelectorAll("p")).toHaveLength(1); // the "TV & settings" heading alone
  });

  it("groups the destinations, then lists, then the TV and settings", () => {
    expect(SIDEBAR_NAV_ITEMS.map((i) => i.label)).toEqual(["Shelf", "Discover", "Search", "Calendar", "History", "Stats"]);
    expect(SIDEBAR_MANAGE_ITEMS.map((i) => i.label)).toEqual(["TV", "Settings"]);
  });

  /*
   * Collapsed, a list was a coloured dot and a source a health dot, with no
   * name until hovered: five unlabeled dots in a column. Now the collapsed rail
   * is icons only, every one of them named.
   */
  it("draws nothing in the collapsed rail that is an unlabeled dot", async () => {
    lists.value = [
      list({ id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 }),
      list({ id: "m", name: "Movie Night", kind: "custom", itemCount: 2 }),
    ];
    health.value = { trakt: { tone: "ok", label: "Synced 4m ago" } };
    const { api } = await import("../api");
    renderSidebar(false);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await waitFor(() => expect(vi.mocked(api.getLists)).toHaveBeenCalled());
    expect(within(nav).queryByRole("link", { name: /Watchlist|Movie Night|Trakt/ })).toBeNull();
    for (const link of within(nav).getAllByRole("link")) {
      expect(link).toHaveAttribute("title");
      expect(link.querySelector("svg")).not.toBeNull();
    }
  });

  it("marks the Lists row current on a list route while collapsed", async () => {
    lists.value = [list({ id: "m", name: "Movie Night", kind: "custom", itemCount: 2 })];
    renderSidebar(false, "/lists?list=m");

    const nav = screen.getByRole("navigation", { name: "Primary" });
    await waitFor(() => expect(currentRows()).toHaveLength(1));
    expect(within(nav).getByRole("link", { name: "Lists" })).toHaveAttribute("aria-current", "page");
  });

  /*
   * The dot is never the whole message (SC 1.4.1) — the words beside it are
   * what separate "Synced 4m ago" from "Token expired".
   */
  /*
   * The rail is not where the household's plumbing lives: no Sources section,
   * just one dot on Settings, and only when something wants a look.
   */
  it("lists no sources, only a dot on Settings when one needs a look", async () => {
    health.value = { trakt: { tone: "ok", label: "Synced 4m ago" } };
    const { unmount } = renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const settings = await within(nav).findByRole("link", { name: "Settings" });
    expect(within(nav).queryByText("Sources")).toBeNull();
    expect(within(nav).queryByRole("link", { name: /Trakt/ })).toBeNull();
    expect(settings.querySelector(".status-dot")).toBeNull();
    unmount();

    health.value = { trakt: { tone: "bad", label: "Token expired" } };
    renderSidebar(true);
    const flagged = await within(screen.getByRole("navigation", { name: "Primary" })).findByRole("link", {
      name: /^Settings.*something isn.t working$/,
    });
    expect(flagged.querySelector(".status-dot--bad")).not.toBeNull();
  });

  // Below `sm` this component is `display: none` and the tab bar navigates
  // instead — a phone should not pay for a rail it never sees.
  it("fetches nothing while the rail is off screen", async () => {
    const { api } = await import("../api");
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }));

    renderSidebar(true);

    expect(vi.mocked(api.getLists)).not.toHaveBeenCalled();
  });

  /*
   * The second group. Lists and History were a row of links inside the
   * Shelf's own header — a page carrying navigation to other pages,
   * level with its subtitle. They belong in the source list, under a heading
   * that says what kind of destination they are.
   */
  it("files the manage surfaces in a group of their own", () => {
    renderSidebar(true);

    const nav = screen.getByRole("navigation", { name: "Primary" });
    expect(within(nav).getByText("TV & settings")).toBeInTheDocument();
    for (const item of SIDEBAR_MANAGE_ITEMS) {
      expect(within(nav).getByRole("link", { name: item.label })).toHaveAttribute("href", item.to);
    }
  });

  /*
   * Hovering used to open the rail over the left 240px of the page every time
   * the cursor reached the window's edge. The icons carry tooltips instead.
   */
  it("does not open over the page when the pointer rests on it", async () => {
    const user = userEvent.setup();
    renderSidebar();

    await user.hover(screen.getByRole("link", { name: "Shelf" }));
    await new Promise((resolve) => setTimeout(resolve, 300));

    expect(rail().style.width).toBe(COLLAPSED_WIDTH);
    expect(screen.getByRole("link", { name: "Shelf" })).toHaveAttribute("title", "Shelf");
  });

  it("expands when focus reaches the rail from the keyboard", async () => {
    const user = userEvent.setup();
    renderSidebar();

    expect(rail().style.width).toBe(COLLAPSED_WIDTH);

    await user.tab();
    expect(screen.getByRole("link", { name: "Shelf" })).toHaveFocus();
    expect(rail().style.width).toBe(EXPANDED_WIDTH);
  });

  it("stays expanded while focus moves between two of its own controls", async () => {
    const user = userEvent.setup();
    renderSidebar();

    await user.tab();
    await user.tab();

    expect(screen.getByRole("link", { name: "Discover" })).toHaveFocus();
    expect(rail().style.width).toBe(EXPANDED_WIDTH);
  });

  it("collapses again once focus leaves for something outside the rail", async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter>
        <Sidebar pinned={false} onPinnedChange={() => {}} />
        <button type="button">elsewhere</button>
      </MemoryRouter>
    );

    await user.tab();
    expect(rail().style.width).toBe(EXPANDED_WIDTH);

    await user.click(screen.getByRole("button", { name: "elsewhere" }));
    expect(rail().style.width).toBe(COLLAPSED_WIDTH);
  });

  it("names each collapsed icon with a title, and drops it once the label is readable", async () => {
    const user = userEvent.setup();
    renderSidebar();

    expect(screen.getByRole("link", { name: "Shelf" })).toHaveAttribute("title", "Shelf");
    expect(screen.getByRole("link", { name: "Settings" })).toHaveAttribute("title", "Settings");

    await user.tab();
    expect(screen.getByRole("link", { name: "Shelf" })).not.toHaveAttribute("title");
  });

  // The rail's marker is one element that moves, so there is exactly one of it
  // no matter which route is open — and none when no item matches.
  it("keeps a single active marker in the rail", () => {
    render(
      <MemoryRouter initialEntries={["/stats"]}>
        <Sidebar pinned onPinnedChange={() => {}} />
      </MemoryRouter>
    );

    const nav = screen.getByRole("navigation", { name: "Primary" });
    const markers = nav.querySelectorAll(':scope > span[aria-hidden="true"]');
    expect(markers).toHaveLength(1);
    expect(screen.getByRole("link", { name: "Stats" })).toHaveAttribute("aria-current", "page");
  });

  it("shows the pin tip on the first visit, before any hover has happened", async () => {
    const user = userEvent.setup();
    renderSidebar();

    expect(screen.getByText("Quick tip")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /Got it/ }));
    // It fades out first (#1094), then goes.
    await waitFor(() => expect(screen.queryByText("Quick tip")).not.toBeInTheDocument());
  });

  it("keeps the tip off a phone held sideways, unspent", () => {
    const matches = (query: string) => query === "(max-height: 479px)" || query.includes("min-width: 640px");
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: matches(query),
      media: query,
      addEventListener() {},
      removeEventListener() {},
    }));
    renderSidebar();
    expect(screen.queryByText("Quick tip")).not.toBeInTheDocument();
    expect(localStorage.getItem("fetch:sidebar-hint-seen")).toBeNull();
    vi.unstubAllGlobals();
  });

  it("moves the tip by transform, clear of a notch, and fades it in and out (#1094)", async () => {
    const user = userEvent.setup();
    renderSidebar();
    const card = screen.getByText("Quick tip").parentElement!;

    expect(card).toHaveClass("overlay-fade", "transition-transform");
    expect(card.style.transform).toContain("env(safe-area-inset-left)");
    expect(card.style.left).toBe("");

    await user.click(screen.getByRole("button", { name: /Got it/ }));
    expect(card).toHaveClass("overlay-exit");
  });

  it("fades the labels with the rail rather than popping them (#1094)", () => {
    renderSidebar();
    const label = within(screen.getByRole("link", { name: "Stats" })).getByText("Stats");
    expect(label).toHaveClass("transition-opacity");
  });

  it("does not show the tip again once it has been seen", () => {
    localStorage.setItem("fetch:sidebar-hint-seen", "1");
    renderSidebar();

    expect(screen.queryByText("Quick tip")).not.toBeInTheDocument();
  });

  it("does not spend the one-time tip on a viewport with no rail to hint about", () => {
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }));
    renderSidebar();

    expect(screen.queryByText("Quick tip")).not.toBeInTheDocument();
    // Unseen, so it is still there for the first desktop visit.
    expect(localStorage.getItem("fetch:sidebar-hint-seen")).toBeNull();
  });

  it("does not offer a tip about pinning to someone whose rail is already pinned", () => {
    renderSidebar(true);

    expect(screen.queryByText("Quick tip")).not.toBeInTheDocument();
  });

  // #1064: a browser with site storage blocked (privacy mode, cookies turned
  // off) throws on the write instead of storing nothing, and the pin write sat
  // right in the click handler — so the person's click surfaced as a broken
  // rail rather than a pin that merely failed to survive a reload. The click
  // has to keep doing its job in the session it was made in.
  it("still toggles the pin when the browser has site storage blocked", async () => {
    const user = userEvent.setup();
    const onPinnedChange = vi.fn();
    render(
      <MemoryRouter>
        <Sidebar pinned={false} onPinnedChange={onPinnedChange} />
      </MemoryRouter>
    );

    // A DOMException the way a real browser throws it, not a plain Error —
    // and spied on the prototype, which is what every `localStorage` in the
    // page goes through.
    const denied = () => {
      throw new DOMException("Access is denied for this document.", "SecurityError");
    };
    const setItem = vi.spyOn(Storage.prototype, "setItem").mockImplementation(denied);

    await user.click(screen.getByRole("button", { name: "Pin sidebar open" }));

    // The rail moved, and the write that failed was genuinely attempted —
    // the guarded path ran, it just didn't get to persist.
    expect(onPinnedChange).toHaveBeenCalledWith(true);
    expect(setItem).toHaveBeenCalledWith(PIN_KEY, "1");
  });

  // #1066: a live region announces by its change, not its presence, and the
  // tip's region used to mount together with its text — which reads as no
  // announcement at all. The region is always in the tree and the text
  // arrives in it, so there is a change to speak.
  it("mounts the announcement region before there is any tip to put in it", () => {
    localStorage.setItem("fetch:sidebar-hint-seen", "1");
    renderSidebar();

    const region = screen.getByRole("status");
    expect(region).toHaveClass("sr-only");
    expect(region).toBeEmptyDOMElement();
  });

  it("puts the tip's words in the region, and keeps the button out of it", () => {
    renderSidebar();

    const region = screen.getByRole("status");
    expect(region).toHaveTextContent(
      "Quick tip: Point at an icon for its name, or pin the sidebar open to keep the labels."
    );
    // A live region reads its contents out, it doesn't hand you what's
    // inside — the "Got it" button lives outside it and is still the next
    // tab stop after the prose.
    expect(within(region).queryByRole("button")).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Got it/ })).toBeInTheDocument();
  });

  // #1076: nothing on a touch screen can point at an icon.
  it("tells a touch screen to tap the pin instead of pointing", () => {
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: query === "(min-width: 640px)" || query === "(pointer: coarse)",
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }));
    renderSidebar();

    expect(screen.getByRole("status")).toHaveTextContent("Quick tip: Tap the pin to keep the labels open.");
    expect(screen.queryByText(/Point at an icon/)).not.toBeInTheDocument();
  });

  it("gives every rail row the touch-height class", () => {
    renderSidebar();
    for (const link of screen.getAllByRole("link")) expect(link).toHaveClass("rail-row");
    expect(screen.getByRole("button", { name: "Pin sidebar open" })).toHaveClass("rail-row");
  });

  // #1068: someone who loads with the rail pinned never gets the tip (it
  // isn't offered to a pinned rail), so their unpin used to leave the
  // one-time key unwritten — and the tip appeared on the next load to
  // explain a feature they had just used unprompted. Any pin toggle now
  // spends the one-time tip.
  it("spends the one-time tip on a pin toggle made without the tip up", async () => {
    const user = userEvent.setup();
    localStorage.setItem(PIN_KEY, "1");
    const onPinnedChange = vi.fn();
    const { unmount } = render(
      <MemoryRouter>
        <Sidebar pinned={true} onPinnedChange={onPinnedChange} />
      </MemoryRouter>
    );

    await user.click(screen.getByRole("button", { name: "Unpin sidebar" }));

    expect(onPinnedChange).toHaveBeenCalledWith(false);
    expect(localStorage.getItem("fetch:sidebar-hint-seen")).toBe("1");

    // The next load, with no rail pinned: the tip stays spent.
    unmount();
    render(
      <MemoryRouter>
        <Sidebar pinned={false} onPinnedChange={vi.fn()} />
      </MemoryRouter>
    );

    expect(screen.queryByText("Quick tip")).not.toBeInTheDocument();
    expect(screen.getByRole("status")).toBeEmptyDOMElement();
  });
});

describe("initialPinned", () => {
  // A mouse at desktop width, or at a width under `lg`.
  const widthIs = (wide: boolean) => screenIs(wide ? 1280 : 800, "fine");

  beforeEach(() => localStorage.removeItem(PIN_KEY));

  it("opens pinned from lg up when nobody has chosen", () => {
    widthIs(true);
    expect(initialPinned()).toBe(true);
    widthIs(false);
    expect(initialPinned()).toBe(false);
  });

  /**
   * A small media-query evaluator for one screen: each comma-separated branch
   * matches when all its `(min-width)`, `(min-height)` and `(pointer)` features do.
   */
  const screenIs = (width: number, pointer: "fine" | "coarse", height = 1000) =>
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: query.split(",").some((branch) =>
        [...branch.matchAll(/\(([^)]+)\)/g)].every(([, feature = ""]) => {
          const [name, value = ""] = feature.split(":").map((part) => part.trim());
          if (name === "min-width") return width >= parseInt(value, 10);
          if (name === "min-height") return height >= parseInt(value, 10);
          if (name === "pointer") return pointer === value;
          return false;
        })
      ),
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }));

  // #1076: a collapsed rail names its icons only on hover, which a finger
  // can't do — so a touch tablet opens pinned, with labels, from md up.
  it("opens pinned on an 800px touch screen, and collapsed for an 800px mouse", () => {
    screenIs(800, "coarse");
    expect(initialPinned()).toBe(true);
    screenIs(800, "fine");
    expect(initialPinned()).toBe(false);
    // Below md, a touch screen keeps the collapsed rail.
    screenIs(700, "coarse");
    expect(initialPinned()).toBe(false);
  });

  it("opens collapsed on a phone held sideways", () => {
    screenIs(844, "coarse", 390);
    expect(initialPinned()).toBe(false);
  });

  it("keeps a saved choice on a touch tablet", () => {
    screenIs(800, "coarse");
    localStorage.setItem(PIN_KEY, "0");
    expect(initialPinned()).toBe(false);
  });

  it("keeps what the person chose, either way, at any width", () => {
    widthIs(true);
    localStorage.setItem(PIN_KEY, "0");
    expect(initialPinned()).toBe(false);
    widthIs(false);
    localStorage.setItem(PIN_KEY, "1");
    expect(initialPinned()).toBe(true);
  });
});
