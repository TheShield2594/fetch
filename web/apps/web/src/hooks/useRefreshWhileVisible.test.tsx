import { renderHook } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useRefreshWhileVisible } from "./useRefreshWhileVisible";

const setVisibility = (state: DocumentVisibilityState) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => state });
};

const setOnline = (online: boolean) => {
  Object.defineProperty(navigator, "onLine", { configurable: true, get: () => online });
};

beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
  setVisibility("visible");
  setOnline(true);
});

describe("useRefreshWhileVisible", () => {
  it("asks on every interval while the page is shown, and stops once it is gone", () => {
    const refresh = vi.fn();
    const { unmount } = renderHook(() => useRefreshWhileVisible(refresh, 1_000));

    vi.advanceTimersByTime(999);
    expect(refresh).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(refresh).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(2_000);
    expect(refresh).toHaveBeenCalledTimes(3);

    unmount();
    vi.advanceTimersByTime(5_000);
    expect(refresh).toHaveBeenCalledTimes(3);
  });

  it("skips the intervals while hidden or offline", () => {
    const refresh = vi.fn();
    renderHook(() => useRefreshWhileVisible(refresh, 1_000));

    setVisibility("hidden");
    vi.advanceTimersByTime(3_000);
    setVisibility("visible");
    setOnline(false);
    vi.advanceTimersByTime(3_000);
    expect(refresh).not.toHaveBeenCalled();

    setOnline(true);
    vi.advanceTimersByTime(1_000);
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("calls the newest callback", () => {
    const first = vi.fn();
    const second = vi.fn();
    const { rerender } = renderHook(({ fn }) => useRefreshWhileVisible(fn, 1_000), { initialProps: { fn: first } });
    rerender({ fn: second });
    vi.advanceTimersByTime(1_000);
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledTimes(1);
  });
});
