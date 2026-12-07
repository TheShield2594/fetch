import { afterEach, describe, expect, it, vi } from "vitest";
import { navigateWithTransition } from "./viewTransition";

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
