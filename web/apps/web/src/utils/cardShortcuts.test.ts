import { afterEach, describe, expect, it, vi } from "vitest";
import { handleCardShortcut, registerCardShortcuts } from "./cardShortcuts";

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
