import { afterEach, describe, expect, it, vi } from "vitest";
import { navigateWithTransition, openWithTransition, TITLE_ART_ATTR } from "./viewTransition";
import { closeWithTransition } from "./viewTransitionClose";

type Doc = { startViewTransition?: unknown };
const doc = () => document as unknown as Doc;

const originalMatchMedia = window.matchMedia;

const setReducedMotion = (reduce: boolean) => {
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: reduce && query.includes("reduce"),
    media: query,
    addEventListener: () => {},
    removeEventListener: () => {},
  })) as unknown as typeof window.matchMedia;
};

afterEach(() => {
  window.matchMedia = originalMatchMedia;
  delete doc().startViewTransition;
  document.documentElement.classList.remove("vt-route");
});

describe("navigateWithTransition (#1096)", () => {
  it("navigates directly where the browser has no View Transitions API", () => {
    setReducedMotion(false);
    const go = vi.fn();
    navigateWithTransition("/discover", go);
    expect(go).toHaveBeenCalledOnce();
  });

  it("navigates directly, without a transition, under reduced motion", () => {
    setReducedMotion(true);
    const start = vi.fn();
    doc().startViewTransition = start;
    const go = vi.fn();
    navigateWithTransition("/discover", go);
    expect(go).toHaveBeenCalledOnce();
    expect(start).not.toHaveBeenCalled();
  });

  it("doesn't start a transition for the page already showing", () => {
    setReducedMotion(false);
    const start = vi.fn();
    doc().startViewTransition = start;
    const go = vi.fn();
    navigateWithTransition(window.location.pathname, go);
    expect(go).toHaveBeenCalledOnce();
    expect(start).not.toHaveBeenCalled();
  });

  it("runs the navigation inside a transition where it can, on the fast tier", async () => {
    setReducedMotion(false);
    let update: (() => Promise<void> | void) | undefined;
    let finish: () => void = () => {};
    const finished = new Promise<void>((resolve) => { finish = resolve; });
    doc().startViewTransition = vi.fn((cb: () => Promise<void> | void) => {
      update = cb;
      return { finished };
    });
    const go = vi.fn();
    navigateWithTransition("/discover", go);

    expect(document.documentElement).toHaveClass("vt-route");
    expect(go).not.toHaveBeenCalled();
    const page = document.createElement("div");
    page.className = "route-enter";
    const running = update?.();
    expect(go).toHaveBeenCalledOnce();
    document.body.appendChild(page);
    await running;
    expect(page).toHaveAttribute("data-vt-entered");

    finish();
    await finished;
    await Promise.resolve();
    expect(document.documentElement).not.toHaveClass("vt-route");
    page.remove();
  });
});

describe("closeWithTransition (#1087)", () => {
  /** A card on screen, opened from, and the panel's art that marks it open. */
  function openFromCard() {
    const card = document.createElement("div");
    card.getBoundingClientRect = () => ({ top: 10, left: 10, bottom: 110, right: 80, width: 70, height: 100, x: 10, y: 10, toJSON: () => ({}) });
    document.body.appendChild(card);
    // No API yet: the open just happens, and the card is remembered.
    openWithTransition(card, () => {});
    const art = document.createElement("div");
    art.setAttribute(TITLE_ART_ATTR, "");
    document.body.appendChild(art);
    return { card, art };
  }

  afterEach(() => {
    document.body.innerHTML = "";
  });

  it("falls back where the browser has no View Transitions API", () => {
    setReducedMotion(false);
    openFromCard();
    const close = vi.fn();
    const fallback = vi.fn();
    closeWithTransition(close, fallback);
    expect(fallback).toHaveBeenCalledOnce();
    expect(close).not.toHaveBeenCalled();
  });

  it("falls back under reduced motion", () => {
    setReducedMotion(true);
    openFromCard();
    const start = vi.fn();
    doc().startViewTransition = start;
    const fallback = vi.fn();
    closeWithTransition(vi.fn(), fallback);
    expect(fallback).toHaveBeenCalledOnce();
    expect(start).not.toHaveBeenCalled();
  });

  it("falls back when the card it opened from is gone, or scrolled away", () => {
    setReducedMotion(false);
    const start = vi.fn();
    const { card } = openFromCard();
    doc().startViewTransition = start;
    card.remove();
    const fallback = vi.fn();
    closeWithTransition(vi.fn(), fallback);
    expect(fallback).toHaveBeenCalledOnce();

    delete doc().startViewTransition;
    document.body.innerHTML = "";
    const second = openFromCard();
    second.card.getBoundingClientRect = () => ({ top: -500, left: 10, bottom: -400, right: 80, width: 70, height: 100, x: 10, y: -500, toJSON: () => ({}) });
    doc().startViewTransition = start;
    const fallbackAgain = vi.fn();
    closeWithTransition(vi.fn(), fallbackAgain);
    expect(fallbackAgain).toHaveBeenCalledOnce();
    expect(start).not.toHaveBeenCalled();
  });

  it("closes inside a transition, naming the card only once the panel has gone", async () => {
    setReducedMotion(false);
    const { card, art } = openFromCard();
    let update: (() => Promise<void> | void) | undefined;
    let finish: () => void = () => {};
    const finished = new Promise<void>((resolve) => { finish = resolve; });
    doc().startViewTransition = vi.fn((cb: () => Promise<void> | void) => {
      update = cb;
      return { finished };
    });
    const close = vi.fn(() => art.remove());
    const fallback = vi.fn();
    closeWithTransition(close, fallback);
    expect(fallback).not.toHaveBeenCalled();

    expect(card.style.getPropertyValue("view-transition-name")).toBe("");
    await update?.();
    expect(close).toHaveBeenCalledOnce();
    expect(card.style.getPropertyValue("view-transition-name")).toBe("title-art");

    finish();
    await finished;
    await Promise.resolve();
    expect(card.style.getPropertyValue("view-transition-name")).toBe("");
  });
});
