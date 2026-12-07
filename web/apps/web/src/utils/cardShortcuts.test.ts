import { afterEach, describe, expect, it, vi } from "vitest";
import { rateFromCard, registerCardShortcuts } from "./cardShortcuts";
import { handleCardShortcut, resetCardShortcutsForTests } from "./cardKeys";
import { api } from "../api";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { getRating: vi.fn(), setRating: vi.fn(async () => ({})), deleteRating: vi.fn(async () => undefined) } };
});

/** A card as the app builds one: a root with its `.card-hit` button inside. */
function card() {
  const root = document.createElement("div");
  const hit = document.createElement("button");
  hit.className = "card-hit";
  root.append(hit);
  document.body.append(root);
  return { root, hit };
}

const press = (target: Element, key: string, init: KeyboardEventInit = {}) => {
  const event = new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true, ...init });
  Object.defineProperty(event, "target", { value: target });
  return { handled: handleCardShortcut(event), event };
};

afterEach(() => {
  resetCardShortcutsForTests();
  document.body.innerHTML = "";
});

describe("card shortcuts", () => {
  it("W, M and 1–5 act on the focused card", () => {
    const { root, hit } = card();
    const handlers = { watchlist: vi.fn(), markWatched: vi.fn(), rate: vi.fn() };
    registerCardShortcuts(root, handlers);

    expect(press(hit, "w").handled).toBe(true);
    expect(press(hit, "M").handled).toBe(true);
    expect(press(hit, "4").handled).toBe(true);
    expect(handlers.watchlist).toHaveBeenCalledTimes(1);
    expect(handlers.markWatched).toHaveBeenCalledTimes(1);
    expect(handlers.rate).toHaveBeenCalledWith(4);
  });

  it("leaves other keys, chords and other elements alone", () => {
    const { root, hit } = card();
    const handlers = { watchlist: vi.fn(), markWatched: vi.fn(), rate: vi.fn() };
    registerCardShortcuts(root, handlers);

    expect(press(hit, "6").handled).toBe(false);
    expect(press(hit, "w", { metaKey: true }).handled).toBe(false);
    expect(press(root, "w").handled).toBe(false);
    expect(handlers.watchlist).not.toHaveBeenCalled();
  });

  it("does nothing for W where the profile has no watchlist", () => {
    const { root, hit } = card();
    registerCardShortcuts(root, { watchlist: null, markWatched: vi.fn(), rate: vi.fn() });
    expect(press(hit, "w").handled).toBe(false);
  });

  it("forgets a card when it unregisters", () => {
    const { root, hit } = card();
    const markWatched = vi.fn();
    const undo = registerCardShortcuts(root, { watchlist: null, markWatched, rate: vi.fn() });
    undo();
    expect(press(hit, "m").handled).toBe(false);
    expect(markWatched).not.toHaveBeenCalled();
  });

  it("moves along a row with the arrow keys, and stays put at either end", () => {
    const row = document.createElement("div");
    const cards = [card(), card(), card()];
    for (const { root } of cards) row.append(root);
    document.body.append(row);
    const [a, b, c] = cards.map((x) => x.hit);

    a!.focus();
    expect(press(a!, "ArrowRight").handled).toBe(true);
    expect(document.activeElement).toBe(b);
    expect(press(c!, "ArrowRight").handled).toBe(false);
    expect(press(b!, "ArrowLeft").handled).toBe(true);
    expect(document.activeElement).toBe(a);
  });
});

describe("W on a card that then leaves the row", () => {
  it("moves focus to the card that took its place", async () => {
    const row = document.createElement("div");
    const cards = [card(), card(), card()];
    for (const { root } of cards) row.append(root);
    document.body.append(row);
    const [first, second] = cards;
    registerCardShortcuts(first!.root, { watchlist: () => first!.root.remove(), markWatched: vi.fn(), rate: vi.fn() });

    first!.hit.focus();
    press(first!.hit, "w");
    await new Promise((resolve) => setTimeout(resolve, 10));

    expect(document.activeElement).toBe(second!.hit);
  });
});

describe("rateFromCard", () => {
  const title = { imdbId: "tt1", type: "movie" as const, name: "Heat" };

  it("saves the stars and offers Undo back to the rating it replaced", async () => {
    vi.mocked(api.getRating).mockResolvedValue({ rating: { rating: 6 } } as never);
    const showToast = vi.fn();

    await rateFromCard(title, 4, showToast);

    expect(api.setRating).toHaveBeenCalledWith("tt1", "movie", 8);
    expect(showToast).toHaveBeenCalledWith("Rated Heat 4 out of 5", "success", expect.anything());
    showToast.mock.calls[0]![2].action.onAction();
    expect(api.setRating).toHaveBeenLastCalledWith("tt1", "movie", 6);
  });

  it("undoes a first rating by clearing it", async () => {
    vi.mocked(api.getRating).mockResolvedValue({ rating: null } as never);
    const showToast = vi.fn();

    await rateFromCard(title, 2, showToast);
    showToast.mock.calls[0]![2].action.onAction();

    expect(api.deleteRating).toHaveBeenCalledWith("movie", "tt1");
  });
});

describe("Up and Down in a grid", () => {
  /** A 3-column grid of 100px cards, laid out by stubbing their rectangles. */
  function grid(count: number, columns: number) {
    const group = document.createElement("div");
    document.body.append(group);
    return Array.from({ length: count }, (_, i) => {
      const root = document.createElement("div");
      const hit = document.createElement("button");
      hit.className = "card-hit";
      root.append(hit);
      group.append(root);
      const left = (i % columns) * 110;
      const top = Math.floor(i / columns) * 160;
      hit.getBoundingClientRect = () => ({ left, top, width: 100, height: 150, right: left + 100, bottom: top + 150, x: left, y: top, toJSON: () => ({}) }) as DOMRect;
      return hit;
    });
  }

  it("moves to the card in the same column of the next and previous row", () => {
    const cards = grid(7, 3);
    expect(press(cards[1]!, "ArrowDown").handled).toBe(true);
    expect(document.activeElement).toBe(cards[4]);
    press(cards[4]!, "ArrowUp");
    expect(document.activeElement).toBe(cards[1]);
  });

  it("lands on the nearest card of a short last row", () => {
    const cards = grid(7, 3);
    press(cards[5]!, "ArrowDown");
    expect(document.activeElement).toBe(cards[6]);
  });

  it("leaves Up and Down to the page in a one-row rail", () => {
    const cards = grid(4, 10);
    expect(press(cards[1]!, "ArrowDown").handled).toBe(false);
  });
});

describe("Home and End", () => {
  it("jump to the first and last card of the row", () => {
    const group = document.createElement("div");
    document.body.append(group);
    const hits = Array.from({ length: 4 }, () => {
      const root = document.createElement("div");
      const hit = document.createElement("button");
      hit.className = "card-hit";
      root.append(hit);
      group.append(root);
      return hit;
    });
    press(hits[1]!, "End");
    expect(document.activeElement).toBe(hits[3]);
    press(hits[3]!, "Home");
    expect(document.activeElement).toBe(hits[0]);
  });
});

describe("W held or pressed twice", () => {
  it("acts once, so focus moving on doesn't take the next title too", () => {
    const watchlist = vi.fn();
    const { root, hit } = card();
    registerCardShortcuts(root, { watchlist, markWatched: vi.fn(), rate: vi.fn() });
    press(hit, "w");
    press(hit, "w");
    press(hit, "w", { repeat: true });
    expect(watchlist).toHaveBeenCalledTimes(1);
  });
});
