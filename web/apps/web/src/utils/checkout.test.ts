import { describe, expect, it, vi } from "vitest";
import { ApiError } from "../api";
import { endCheckinOrToast } from "./checkout";

// #1107: a check-out that fails says so, with a Retry, instead of vanishing.
describe("endCheckinOrToast", () => {
  it("resolves ended and says nothing when the server ends the check-in", async () => {
    const showToast = vi.fn();
    expect(await endCheckinOrToast(async () => {}, true, "Dune", showToast, vi.fn())).toBe("ended");
    expect(showToast).not.toHaveBeenCalled();
  });

  it("toasts the failure with a Retry that runs it again, and resolves failed", async () => {
    const showToast = vi.fn();
    const retry = vi.fn();
    const result = await endCheckinOrToast(
      () => Promise.reject(new ApiError("Too many requests", 429)),
      true,
      "Dune",
      showToast,
      retry
    );

    expect(result).toBe("failed");
    expect(showToast).toHaveBeenCalledWith("Couldn't log Dune as watched: Too many requests", "error", {
      action: { label: "Retry", onAction: retry },
    });
  });

  it("names a plain check-out as one", async () => {
    const showToast = vi.fn();
    await endCheckinOrToast(() => Promise.reject(new Error("offline")), false, "Dune", showToast, vi.fn());
    expect(showToast.mock.calls[0]![0]).toBe("Couldn't check out of Dune: offline");
  });

  // The server refuses a check-out whose check-in has been replaced since.
  it("resolves gone, with no Retry, when the check-in changed elsewhere", async () => {
    const showToast = vi.fn();
    const result = await endCheckinOrToast(
      () => Promise.reject(new ApiError("That check-in has already ended or been replaced", 409, "checkin_changed")),
      true,
      "Dune",
      showToast,
      vi.fn()
    );

    expect(result).toBe("gone");
    expect(showToast).toHaveBeenCalledWith(expect.stringMatching(/no longer checked in to Dune/), "info");
  });
});
