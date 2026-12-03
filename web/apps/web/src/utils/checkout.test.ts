import { describe, expect, it, vi } from "vitest";
import { ApiError, type CheckIn } from "../api";
import { endCheckinOrToast } from "./checkout";

// #1107: a check-out that fails says so, with a Retry, instead of vanishing.
describe("endCheckinOrToast", () => {
  it("resolves true and says nothing when the server ends the check-in", async () => {
    const showToast = vi.fn();
    expect(await endCheckinOrToast(async () => {}, true, "Dune", showToast, vi.fn())).toBe(true);
    expect(showToast).not.toHaveBeenCalled();
  });

  it("toasts the failure with a Retry that runs it again, and resolves false", async () => {
    const showToast = vi.fn();
    const retry = vi.fn();
    const ended = await endCheckinOrToast(
      () => Promise.reject(new ApiError("Too many requests", 429)),
      true,
      "Dune",
      showToast,
      retry
    );

    expect(ended).toBe(false);
    expect(showToast).toHaveBeenCalledWith("Couldn't log Dune as watched: Too many requests", "error", {
      action: { label: "Retry", onAction: retry },
    });
  });

  it("names a plain check-out as one", async () => {
    const showToast = vi.fn();
    await endCheckinOrToast(() => Promise.reject(new Error("offline")), false, "Dune", showToast, vi.fn());
    expect(showToast.mock.calls[0]![0]).toBe("Couldn't check out of Dune: offline");
  });

  // A Retry that outlives the check-in it was for ends nothing else.
  it("retries only while the same check-in is still open", async () => {
    const showToast = vi.fn();
    const retry = vi.fn();
    const original = { type: "movie", imdbId: "tt1", name: "Dune", startedAt: "2026-12-03T10:00:00Z" } as CheckIn;
    const current = vi.fn<() => Promise<CheckIn | null>>();
    await endCheckinOrToast(() => Promise.reject(new Error("offline")), true, "Dune", showToast, retry, {
      checkin: original,
      current,
    });
    const onAction = showToast.mock.calls[0]![2].action.onAction as () => void;

    current.mockResolvedValueOnce({ ...original, imdbId: "tt2", name: "Arrival" });
    onAction();
    await vi.waitFor(() => expect(showToast).toHaveBeenCalledTimes(2));
    expect(retry).not.toHaveBeenCalled();
    expect(showToast.mock.calls[1]![0]).toMatch(/no longer checked in to Dune/);

    current.mockResolvedValueOnce({ ...original });
    onAction();
    await vi.waitFor(() => expect(retry).toHaveBeenCalledTimes(1));
  });
});
