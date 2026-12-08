import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { askOrLogNow, shouldAskWatchDate } from "./watchDatePrompt";
import { setAskWatchDate, useAskWatchDate } from "./watchDatePreference";

afterEach(() => {
  localStorage.clear();
});

describe("the watch-date prompt preference (#1213)", () => {
  it("asks by default", () => {
    expect(shouldAskWatchDate()).toBe(true);
    const ask = vi.fn();
    const logNow = vi.fn();
    askOrLogNow(ask, logNow);
    expect(ask).toHaveBeenCalledOnce();
    expect(logNow).not.toHaveBeenCalled();
  });

  it("logs just now instead once skipped", () => {
    setAskWatchDate(false);
    const ask = vi.fn();
    const logNow = vi.fn();
    askOrLogNow(ask, logNow);
    expect(ask).not.toHaveBeenCalled();
    expect(logNow).toHaveBeenCalledWith({ watchedAt: expect.stringMatching(/^\d{4}-\d{2}-\d{2}T/) });
  });

  it("keeps the Settings switch in step", () => {
    const { result } = renderHook(() => useAskWatchDate());
    expect(result.current[0]).toBe(true);

    act(() => result.current[1](false));
    expect(result.current[0]).toBe(false);
    expect(localStorage.getItem("fetch:skipWatchDate")).toBe("1");

    act(() => result.current[1](true));
    expect(result.current[0]).toBe(true);
    expect(localStorage.getItem("fetch:skipWatchDate")).toBeNull();
  });
});
