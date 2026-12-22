import { act, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TrendingMeta, WatchProvider } from "../../api";
import { DiscoverFeature, FEATURE_ROTATE_MS } from "./DiscoverFeature";

/*
 * Discover's lead turns through a few titles (#1083): on a timer, held while a
 * mouse is over it, focus is in it or the tab is hidden, never by itself under
 * reduced motion, and by hand with the dots or a swipe.
 */

const title = (name: string): TrendingMeta => ({
  id: `tt-${name.toLowerCase()}`,
  name,
  type: "movie",
  background: `https://img.example/${name}.jpg`,
  description: `${name}, described.`,
});
const ITEMS = [title("Arrival"), title("Solaris"), title("Stalker"), title("Mirror")];

const renderFeature = (items: TrendingMeta[] = ITEMS, onOpen = vi.fn()) =>
  render(
    <DiscoverFeature
      items={items}
      reasonFor={() => "Trending this week"}
      onOpen={onOpen}
      watchlistFor={() => null}
    />
  );

/** The title on show: hidden slides are aria-hidden, so only one heading is exposed. */
const shown = () => screen.getByRole("heading", { level: 2 }).textContent;
const hero = () => screen.getByRole("region", { name: "Featured" });
const tick = (ms = FEATURE_ROTATE_MS) => act(() => void vi.advanceTimersByTime(ms));

let visibility: DocumentVisibilityState = "visible";

beforeEach(() => {
  vi.useFakeTimers();
  visibility = "visible";
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => visibility });
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  Reflect.deleteProperty(document, "visibilityState");
});

describe("DiscoverFeature rotation", () => {
  it("moves to the next title on a timer and wraps round", () => {
    renderFeature();
    expect(shown()).toBe("Arrival");

    tick(FEATURE_ROTATE_MS - 1);
    expect(shown()).toBe("Arrival");
    tick(1);
    expect(shown()).toBe("Solaris");

    tick();
    tick();
    tick();
    expect(shown()).toBe("Arrival");
  });

  it("holds while a mouse is over it, and carries on when it leaves", () => {
    renderFeature();

    fireEvent.pointerEnter(hero(), { pointerType: "mouse" });
    tick(FEATURE_ROTATE_MS * 3);
    expect(shown()).toBe("Arrival");

    fireEvent.pointerLeave(hero(), { pointerType: "mouse" });
    tick();
    expect(shown()).toBe("Solaris");
  });

  it("holds while focus is inside it", () => {
    renderFeature();

    act(() => screen.getByRole("button", { name: "Open details for Arrival" }).focus());
    tick(FEATURE_ROTATE_MS * 2);
    expect(shown()).toBe("Arrival");

    act(() => screen.getByRole("button", { name: "Open details for Arrival" }).blur());
    tick();
    expect(shown()).toBe("Solaris");
  });

  // WCAG 2.2.2: hover and focus only hold it; the button stops it.
  it("stays stopped once paused, until resumed", () => {
    renderFeature();

    fireEvent.click(screen.getByRole("button", { name: "Pause changing titles" }));
    tick(FEATURE_ROTATE_MS * 3);
    expect(shown()).toBe("Arrival");

    fireEvent.click(screen.getByRole("button", { name: "Resume changing titles" }));
    tick();
    expect(shown()).toBe("Solaris");
  });

  it("holds while the tab is hidden", () => {
    renderFeature();

    visibility = "hidden";
    act(() => void document.dispatchEvent(new Event("visibilitychange")));
    tick(FEATURE_ROTATE_MS * 3);
    expect(shown()).toBe("Arrival");

    visibility = "visible";
    act(() => void document.dispatchEvent(new Event("visibilitychange")));
    tick();
    expect(shown()).toBe("Solaris");
  });

  it("never moves by itself under reduced motion, but the dots still work", () => {
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: query === "(prefers-reduced-motion: reduce)",
      media: query,
      onchange: null,
      addListener() {},
      removeListener() {},
      addEventListener() {},
      removeEventListener() {},
      dispatchEvent: () => false,
    }));
    renderFeature();

    tick(FEATURE_ROTATE_MS * 5);
    expect(shown()).toBe("Arrival");

    fireEvent.click(screen.getByRole("button", { name: "Show Stalker, 3 of 4" }));
    expect(shown()).toBe("Stalker");
  });
});

describe("DiscoverFeature dots", () => {
  it("has one dot per title, marks the current one, and shows the one clicked", () => {
    const onOpen = vi.fn();
    renderFeature(ITEMS, onOpen);

    const dots = screen.getAllByRole("button", { name: /^Show / });
    expect(dots).toHaveLength(4);
    expect(dots[0]).toHaveAttribute("aria-current", "true");
    expect(dots[1]).not.toHaveAttribute("aria-current");

    fireEvent.click(screen.getByRole("button", { name: "Show Mirror, 4 of 4" }));
    expect(shown()).toBe("Mirror");
    expect(screen.getByRole("button", { name: "Show Mirror, 4 of 4" })).toHaveAttribute("aria-current", "true");
    expect(screen.getByRole("button", { name: "Show Arrival, 1 of 4" })).not.toHaveAttribute("aria-current");

    // The card under it opens the title now showing, and only that one is reachable.
    expect(screen.queryByRole("button", { name: "Open details for Arrival" })).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Open details for Mirror" }));
    expect(onOpen).toHaveBeenCalledWith(ITEMS[3]);
  });

  it("gives the title a dot lands on the full interval", () => {
    renderFeature();

    tick(FEATURE_ROTATE_MS - 100);
    fireEvent.click(screen.getByRole("button", { name: "Show Stalker, 3 of 4" }));
    // Clicking focuses the dot in a browser; here it doesn't, so nothing holds.
    tick(FEATURE_ROTATE_MS - 1);
    expect(shown()).toBe("Stalker");
    tick(1);
    expect(shown()).toBe("Mirror");
  });

  it("shows no dots for a single title and doesn't rotate", () => {
    renderFeature([ITEMS[0]!]);

    expect(screen.queryAllByRole("button", { name: /^Show / })).toHaveLength(0);
    tick(FEATURE_ROTATE_MS * 2);
    expect(shown()).toBe("Arrival");
  });
});

describe("DiscoverFeature swipe", () => {
  const swipe = (fromX: number, toX: number, dy = 0) => {
    fireEvent.touchStart(hero(), { touches: [{ clientX: fromX, clientY: 100 }] });
    fireEvent.touchEnd(hero(), { changedTouches: [{ clientX: toX, clientY: 100 + dy }] });
  };

  it("moves forward on a swipe left and back on a swipe right", () => {
    renderFeature();

    swipe(300, 100);
    expect(shown()).toBe("Solaris");
    swipe(100, 300);
    expect(shown()).toBe("Arrival");
    swipe(100, 300);
    expect(shown()).toBe("Mirror");
  });

  it("ignores a short or mostly vertical drag", () => {
    renderFeature();

    swipe(200, 180);
    expect(shown()).toBe("Arrival");
    swipe(300, 240, 200);
    expect(shown()).toBe("Arrival");
  });
});

describe("DiscoverFeature on a phone", () => {
  it("keeps the overview out below sm", () => {
    renderFeature();

    // The breakpoint is CSS, which jsdom doesn't apply: the paragraph is hidden
    // by default and only laid out from `sm` up.
    const overview = screen.getAllByText("Arrival, described.")[0]!;
    expect(overview).toHaveClass("hidden", "sm:line-clamp-3");
  });
});

// #1085: the press and hover rules scale a card's `.card-art`, which the
// slide's art used to lack, so pressing the hero did nothing.
describe("DiscoverFeature press and hover", () => {
  it("draws each slide's art inside a .card-art in a pressable slide", () => {
    const { container } = renderFeature();

    const art = container.querySelector("img.poster-image");
    const frame = art?.closest(".card-art");
    expect(frame).not.toBeNull();
    expect(frame?.closest(".card-pressable")).toHaveClass("feature-slide");
    // The press rule keys on the hit button being a direct child of the slide.
    expect(frame?.closest(".card-pressable")?.querySelector(":scope > .card-hit")).not.toBeNull();
  });
});

// #1084: a second action, the reason for the pick, and where it streams.
describe("DiscoverFeature details, reasons and providers", () => {
  const provider = (id: number, name: string): WatchProvider => ({ id, name, logo: null });
  /** Lets the answers already given land (the timers are fake, so no findBy). */
  const flush = () => act(async () => {});

  it("opens the title on show from its Details button, with or without a watchlist", () => {
    const onOpen = vi.fn();
    renderFeature(ITEMS, onOpen);

    fireEvent.click(screen.getByRole("button", { name: "Details" }));
    expect(onOpen).toHaveBeenCalledWith(ITEMS[0]);
  });

  it("says a personal pick's own reason above its title", () => {
    render(
      <DiscoverFeature
        items={ITEMS}
        reasonFor={(item) => (item.name === "Arrival" ? "Because you watched Dune" : "Trending this week")}
        onOpen={vi.fn()}
        watchlistFor={() => null}
      />
    );

    expect(screen.getByRole("group", { name: "Arrival" })).toHaveTextContent("Because you watched Dune");
  });

  it("names where the slide on show streams, asking for that slide only", async () => {
    const providersFor = vi.fn(async (item: TrendingMeta) =>
      item.name === "Arrival"
        ? [provider(1, "Netflix"), provider(2, "Max"), provider(3, "Hulu"), provider(4, "Mubi")]
        : [provider(5, "Criterion")]
    );
    render(
      <DiscoverFeature items={ITEMS} reasonFor={() => "Trending"} onOpen={vi.fn()} watchlistFor={() => null} providersFor={providersFor} />
    );

    await flush();
    const services = screen.getByRole("list", { name: "Where to watch" });
    expect(Array.from(services.querySelectorAll("li"), (li) => li.textContent)).toEqual(["Netflix", "Max", "Hulu"]);
    expect(providersFor).toHaveBeenCalledTimes(1);
    expect(providersFor.mock.calls[0]?.[0]).toBe(ITEMS[0]);

    fireEvent.click(screen.getByRole("button", { name: "Show Stalker, 3 of 4" }));
    await flush();
    expect(screen.getByText("Criterion")).toBeInTheDocument();
    expect(providersFor.mock.calls.map(([item]) => item.name)).toEqual(["Arrival", "Stalker"]);
    // Only the slide on show names any.
    expect(screen.getAllByRole("list", { name: "Where to watch" })).toHaveLength(1);

    // Back to one already asked about: named at once, not asked again.
    fireEvent.click(screen.getByRole("button", { name: "Show Arrival, 1 of 4" }));
    expect(screen.getByText("Netflix")).toBeInTheDocument();
    expect(providersFor).toHaveBeenCalledTimes(2);
  });

  it("cancels the question for a slide that is moved on from, and names nothing on a failure", async () => {
    const signals: AbortSignal[] = [];
    const providersFor = vi.fn((_item: TrendingMeta, signal: AbortSignal) => {
      signals.push(signal);
      return Promise.reject(new Error("TMDB down"));
    });
    render(
      <DiscoverFeature items={ITEMS} reasonFor={() => "Trending"} onOpen={vi.fn()} watchlistFor={() => null} providersFor={providersFor} />
    );

    fireEvent.click(screen.getByRole("button", { name: "Show Solaris, 2 of 4" }));
    expect(signals[0]?.aborted).toBe(true);
    await flush();
    expect(screen.queryByRole("list", { name: "Where to watch" })).toBeNull();
  });
});
