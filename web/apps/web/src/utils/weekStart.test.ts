import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import {
  WEEK_START_EVENT,
  WEEK_START_OPTIONS,
  firstDayOfWeek,
  localeFirstDay,
  setWeekStartOverride,
  subscribeWeekStart,
  useWeekStartOverride,
  weekStartOverride,
} from "./weekStart";

const REAL_LANGUAGE = Object.getOwnPropertyDescriptor(navigator, "language");

function mockNavigatorLanguage(language: string) {
  Object.defineProperty(navigator, "language", { value: language, configurable: true });
}

afterEach(() => {
  if (REAL_LANGUAGE) Object.defineProperty(navigator, "language", REAL_LANGUAGE);
});

describe("weekStartOverride", () => {
  it("defaults to the locale week", () => {
    expect(weekStartOverride()).toBe("locale");
  });

  it("round-trips an override through localStorage", () => {
    setWeekStartOverride("monday");
    expect(weekStartOverride()).toBe("monday");
    expect(window.localStorage.getItem("fetch_week_start")).toBe("monday");
  });

  it("falls back to the locale week when storage holds something unknown", () => {
    window.localStorage.setItem("fetch_week_start", "whenever");
    expect(weekStartOverride()).toBe("locale");
  });
});

describe("setWeekStartOverride", () => {
  it("raises the week-start event so a mounted calendar re-renders", () => {
    const listener = vi.fn();
    window.addEventListener(WEEK_START_EVENT, listener);
    setWeekStartOverride("saturday");
    window.removeEventListener(WEEK_START_EVENT, listener);
    expect(listener).toHaveBeenCalledOnce();
  });

  it("subscribeWeekStart unsubscribes on call", () => {
    const listener = vi.fn();
    const unsubscribe = subscribeWeekStart(listener);
    unsubscribe();
    setWeekStartOverride("monday");
    expect(listener).not.toHaveBeenCalled();
  });
});

describe("useWeekStartOverride", () => {
  it("applies a change without a remount", () => {
    const { result } = renderHook(() => useWeekStartOverride());
    expect(result.current).toBe("locale");
    act(() => setWeekStartOverride("saturday"));
    expect(result.current).toBe("saturday");
  });
});

describe("firstDayOfWeek", () => {
  it("resolves each explicit override to its Date.getDay() number", () => {
    expect(firstDayOfWeek("sunday")).toBe(0);
    expect(firstDayOfWeek("monday")).toBe(1);
    expect(firstDayOfWeek("saturday")).toBe(6);
  });

  it("follows the locale by default: en-US weeks start on Sunday", () => {
    mockNavigatorLanguage("en-US");
    expect(firstDayOfWeek("locale")).toBe(0);
  });

  it("follows the locale: fa-IR weeks start on Saturday", () => {
    mockNavigatorLanguage("fa-IR");
    expect(firstDayOfWeek("locale")).toBe(6);
  });

  it("falls back to Sunday when the locale's week info cannot be read", () => {
    const { Intl } = window;
    const localeSpy = vi.spyOn(Intl, "Locale").mockImplementation(
      () => ({}) as unknown as Intl.Locale,
    );
    try {
      expect(localeFirstDay()).toBe(0);
    } finally {
      localeSpy.mockRestore();
      window.Intl = Intl;
    }
  });
});

describe("WEEK_START_OPTIONS", () => {
  it("offers the locale week plus Sunday, Monday and Saturday (#1127)", () => {
    expect(WEEK_START_OPTIONS.map((option) => option.value)).toEqual([
      "locale",
      "sunday",
      "monday",
      "saturday",
    ]);
  });
});
