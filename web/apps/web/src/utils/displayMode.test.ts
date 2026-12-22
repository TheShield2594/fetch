import { afterEach, describe, expect, it, vi } from "vitest";
import { applyDisplayMode, isStandalone, watchDisplayMode } from "./displayMode";

type ModeListener = () => void;

const listeners: ModeListener[] = [];
const disposers: Array<() => void> = [];

/** Stub matchMedia so that only the given display modes report a match. */
function mockDisplayModes(...modes: string[]) {
  vi.spyOn(window, "matchMedia").mockImplementation(
    (query: string) =>
      ({
        matches: modes.some((mode) => query === `(display-mode: ${mode})`),
        media: query,
        onchange: null,
        addListener() {},
        removeListener() {},
        addEventListener: (_type: string, listener: ModeListener) => listeners.push(listener),
        removeEventListener: (_type: string, listener: ModeListener) => {
          const index = listeners.indexOf(listener);
          if (index >= 0) listeners.splice(index, 1);
        },
        dispatchEvent: () => false,
      }) as unknown as MediaQueryList
  );
}

function viewportMeta() {
  const existing = document.querySelector('meta[name="viewport"]');
  if (existing) return existing;
  const meta = document.createElement("meta");
  meta.setAttribute("name", "viewport");
  meta.setAttribute("content", "width=device-width, initial-scale=1.0, viewport-fit=cover");
  document.head.appendChild(meta);
  return meta;
}

/** iOS < 16.4 reports being installed only through `navigator.standalone`. */
function setNavigatorStandalone(value: boolean | undefined) {
  Object.defineProperty(window.navigator, "standalone", { value, configurable: true });
}

afterEach(() => {
  while (disposers.length) disposers.pop()?.();
  listeners.length = 0;
  setNavigatorStandalone(undefined);
  document.querySelector('meta[name="viewport"]')?.remove();
  delete document.documentElement.dataset.displayMode;
});

describe("isStandalone", () => {
  it("matches every installed display mode, not just standalone", () => {
    for (const mode of ["standalone", "fullscreen", "minimal-ui"]) {
      mockDisplayModes(mode);
      expect(isStandalone(), mode).toBe(true);
    }
  });

  it("falls back to navigator.standalone for iOS home-screen apps", () => {
    mockDisplayModes();
    expect(isStandalone()).toBe(false);
    setNavigatorStandalone(true);
    expect(isStandalone()).toBe(true);
  });

  it("is false in a browser tab", () => {
    mockDisplayModes("browser");
    expect(isStandalone()).toBe(false);
  });
});

describe("applyDisplayMode", () => {
  // WCAG 1.4.4: the installed app used to pin the viewport.
  it("marks the mode and leaves zoom alone, installed or not", () => {
    const meta = viewportMeta();
    const before = meta.getAttribute("content");

    mockDisplayModes("standalone");
    applyDisplayMode();
    expect(document.documentElement.dataset.displayMode).toBe("standalone");
    expect(meta.getAttribute("content")).toBe(before);

    mockDisplayModes("browser");
    applyDisplayMode();
    expect(document.documentElement.dataset.displayMode).toBe("browser");
    expect(meta.getAttribute("content")).toBe(before);
  });
});

describe("watchDisplayMode", () => {
  it("follows installing from an open tab, and never blocks a pinch", () => {
    mockDisplayModes("browser");
    disposers.push(watchDisplayMode());
    expect(document.documentElement.dataset.displayMode).toBe("browser");

    // Installing from an open tab moves the live document into the installed
    // window without a reload — the media-query change is the only signal.
    mockDisplayModes("standalone");
    for (const listener of [...listeners]) listener();
    expect(document.documentElement.dataset.displayMode).toBe("standalone");

    const pinch = new Event("gesturestart", { bubbles: true, cancelable: true });
    document.dispatchEvent(pinch);
    expect(pinch.defaultPrevented).toBe(false);
  });
});
