import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { prefersReducedMotion } from "../utils/viewTransition";
import { applyMotionChoice, useReducedMotion } from "./useMotionPreference";

const REDUCE = "(prefers-reduced-motion: reduce)";
const html = document.documentElement;

// The device's reduced-motion setting, flippable, with working change listeners.
function mockDevice(reduce: boolean) {
  const state = { reduce };
  const listeners = new Set<() => void>();
  vi.stubGlobal("matchMedia", (query: string) => ({
    get matches() {
      return query === REDUCE && state.reduce;
    },
    media: query,
    addEventListener: (_type: string, fn: () => void) => {
      if (query === REDUCE) listeners.add(fn);
    },
    removeEventListener: (_type: string, fn: () => void) => {
      listeners.delete(fn);
    },
  }));
  return (next: boolean) => {
    state.reduce = next;
    for (const fn of listeners) fn();
  };
}

afterEach(() => {
  vi.unstubAllGlobals();
  html.removeAttribute("data-motion");
});

describe("prefersReducedMotion (#1327)", () => {
  it.each([true, false])("is true for On whatever the device says (device reduces: %s)", (device) => {
    mockDevice(device);
    applyMotionChoice("reduce");
    expect(prefersReducedMotion()).toBe(true);
  });

  it.each([true, false])("is false for Off whatever the device says (device reduces: %s)", (device) => {
    mockDevice(device);
    applyMotionChoice("full");
    expect(prefersReducedMotion()).toBe(false);
  });

  it.each([true, false])("follows the device for Match system (device reduces: %s)", (device) => {
    mockDevice(device);
    applyMotionChoice("system");
    expect(html).not.toHaveAttribute("data-motion");
    expect(prefersReducedMotion()).toBe(device);
  });

  it("is false where there is no matchMedia at all", () => {
    vi.stubGlobal("matchMedia", undefined);
    expect(prefersReducedMotion()).toBe(false);
  });
});

describe("useReducedMotion (#1327)", () => {
  it("re-renders when the choice changes", () => {
    mockDevice(false);
    const { result } = renderHook(() => useReducedMotion());
    expect(result.current).toBe(false);

    act(() => applyMotionChoice("reduce"));
    expect(result.current).toBe(true);

    act(() => applyMotionChoice("full"));
    expect(result.current).toBe(false);
  });

  it("follows the device as it changes under Match system, and ignores it under Off", () => {
    const setDevice = mockDevice(false);
    const { result } = renderHook(() => useReducedMotion());

    act(() => setDevice(true));
    expect(result.current).toBe(true);

    act(() => applyMotionChoice("full"));
    expect(result.current).toBe(false);
    act(() => setDevice(true));
    expect(result.current).toBe(false);
  });
});
