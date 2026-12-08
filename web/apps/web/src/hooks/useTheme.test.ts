import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DEFAULT_THEME, THEMES, appliedTheme, resolveInitialTheme, toTheme, useTheme } from "./useTheme";

describe("resolveInitialTheme", () => {
  it("starts a new visitor on the Fetch theme", () => {
    expect(DEFAULT_THEME).toBe("fetch");
    expect(resolveInitialTheme(null, false)).toBe("fetch");
  });

  it("moves a light or dark the app saved itself to Fetch", () => {
    expect(resolveInitialTheme("light", false)).toBe("fetch");
    expect(resolveInitialTheme("dark", false)).toBe("fetch");
  });

  it("keeps a light someone picked", () => {
    expect(resolveInitialTheme("light", true)).toBe("light");
  });

  it("keeps themes that were only ever picked by hand", () => {
    expect(resolveInitialTheme("glass", false)).toBe("glass");
    expect(resolveInitialTheme("midnight", false)).toBe("midnight");
    expect(resolveInitialTheme("matinee", false)).toBe("matinee");
    expect(resolveInitialTheme("fetch", false)).toBe("fetch");
  });

  it("carries a retired theme to the one it became", () => {
    expect(resolveInitialTheme("letterboxd", false)).toBe("matinee");
    expect(resolveInitialTheme("dark", true)).toBe("fetch");
    expect(toTheme("letterboxd")).toBe("matinee");
  });

  it("ignores an unknown stored value", () => {
    expect(resolveInitialTheme("sepia", true)).toBe("fetch");
    expect(toTheme("sepia")).toBeNull();
    expect(toTheme(null)).toBeNull();
  });

  it("lists Fetch first, and names no theme after another product", () => {
    expect(THEMES[0]?.id).toBe("fetch");
    for (const theme of THEMES) expect(theme.label).not.toMatch(/letterboxd/i);
  });
});

/**
 * A matchMedia whose answers the test controls, with working change
 * listeners, so "Match system" can be watched following the device.
 */
function mockMedia(initial: Record<string, boolean>) {
  const state = { ...initial };
  const listeners = new Map<string, Set<() => void>>();
  vi.stubGlobal("matchMedia", (query: string) => ({
    get matches() {
      return state[query] ?? false;
    },
    media: query,
    onchange: null,
    addListener() {},
    removeListener() {},
    addEventListener: (_type: string, fn: () => void) => {
      const set = listeners.get(query) ?? new Set();
      set.add(fn);
      listeners.set(query, set);
    },
    removeEventListener: (_type: string, fn: () => void) => {
      listeners.get(query)?.delete(fn);
    },
    dispatchEvent: () => false,
  }));
  return {
    set(query: string, matches: boolean) {
      state[query] = matches;
      for (const fn of listeners.get(query) ?? []) fn();
    },
    listening: (query: string) => listeners.get(query)?.size ?? 0,
  };
}

const LIGHT = "(prefers-color-scheme: light)";
const html = document.documentElement;

describe("Match system (#1078)", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    html.removeAttribute("data-theme");
  });

  it("accepts system as a stored or synced choice", () => {
    expect(toTheme("system")).toBe("system");
    expect(resolveInitialTheme("system", true)).toBe("system");
    // Only a pick ever saves it, so it is never mistaken for an auto-saved one.
    expect(resolveInitialTheme("system", false)).toBe("system");
  });

  it("paints Light on a light device and Fetch on a dark one", () => {
    expect(appliedTheme("system", true)).toBe("light");
    expect(appliedTheme("system", false)).toBe("fetch");
    expect(appliedTheme("glass", true)).toBe("glass");
  });

  it("follows the device as its setting changes, and stops once another theme is picked", () => {
    const media = mockMedia({ [LIGHT]: true });
    window.localStorage.setItem("fetch:theme", "system");
    const { result } = renderHook(() => useTheme());

    expect(result.current.theme).toBe("system");
    expect(html.getAttribute("data-theme")).toBe("light");
    expect(html.style.colorScheme).toBe("light");

    act(() => media.set(LIGHT, false));
    expect(html.getAttribute("data-theme")).toBe("fetch");
    expect(html.style.colorScheme).toBe("dark");

    act(() => result.current.setTheme("midnight"));
    expect(window.localStorage.getItem("fetch:theme")).toBe("midnight");
    expect(media.listening(LIGHT)).toBe(0);
    act(() => media.set(LIGHT, true));
    expect(html.getAttribute("data-theme")).toBe("midnight");
  });

  it("starts a first visit on Fetch even on a light device, and saves system as the choice", () => {
    mockMedia({ [LIGHT]: true });
    const { result } = renderHook(() => useTheme());
    expect(result.current.theme).toBe("fetch");
    expect(html.getAttribute("data-theme")).toBe("fetch");

    act(() => result.current.setTheme("system"));
    expect(window.localStorage.getItem("fetch:theme")).toBe("system");
    expect(html.getAttribute("data-theme")).toBe("light");
  });
});

describe("public/theme-init.js", () => {
  const source = readFileSync(resolve(__dirname, "../../public/theme-init.js"), "utf8");
  // Runs the pre-paint script as the page does, inline and synchronous.
  const run = () => new Function(source)() as void;

  afterEach(() => {
    vi.unstubAllGlobals();
    html.removeAttribute("data-theme");
  });

  it("paints a first visit in Fetch, even on a light device", () => {
    mockMedia({ [LIGHT]: true });
    run();
    expect(html.getAttribute("data-theme")).toBe("fetch");
  });

  it("paints Match system from the device, before React mounts", () => {
    const media = mockMedia({ [LIGHT]: true });
    window.localStorage.setItem("fetch:theme", "system");
    run();
    expect(html.getAttribute("data-theme")).toBe("light");

    media.set(LIGHT, false);
    run();
    expect(html.getAttribute("data-theme")).toBe("fetch");
  });
});
