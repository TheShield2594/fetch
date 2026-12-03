import { renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { useRefreshOnReturn } from "./useRefreshOnReturn";

const setVisibility = (state: DocumentVisibilityState) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => state });
  document.dispatchEvent(new Event("visibilitychange"));
};

afterEach(() => {
  setVisibility("visible");
});

describe("useRefreshOnReturn", () => {
  it("asks when the page is shown again and when the connection comes back, not when it is hidden", () => {
    const refresh = vi.fn();
    const { unmount } = renderHook(() => useRefreshOnReturn(refresh));

    setVisibility("hidden");
    expect(refresh).not.toHaveBeenCalled();
    setVisibility("visible");
    expect(refresh).toHaveBeenCalledTimes(1);
    window.dispatchEvent(new Event("online"));
    expect(refresh).toHaveBeenCalledTimes(2);

    unmount();
    setVisibility("visible");
    window.dispatchEvent(new Event("online"));
    expect(refresh).toHaveBeenCalledTimes(2);
  });

  it("calls the newest callback", () => {
    const first = vi.fn();
    const second = vi.fn();
    const { rerender } = renderHook(({ fn }) => useRefreshOnReturn(fn), { initialProps: { fn: first } });
    rerender({ fn: second });
    setVisibility("visible");
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledTimes(1);
  });
});
