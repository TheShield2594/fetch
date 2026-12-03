import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { useCheckoutBusy } from "./useCheckoutBusy";

// #1107: the buttons and a Retry from the failure toast share one guard.
describe("useCheckoutBusy", () => {
  it("runs one check-out at a time, and says which is in flight", async () => {
    const { result } = renderHook(() => useCheckoutBusy());
    let finish!: () => void;
    const first = vi.fn(() => new Promise<void>((resolve) => (finish = resolve)));
    const second = vi.fn(async () => {});

    let pending!: Promise<void>;
    act(() => {
      pending = result.current.guard(true, first);
    });
    expect(result.current.busy).toBe(true);
    await act(() => result.current.guard(false, second));
    expect(second).not.toHaveBeenCalled();

    await act(async () => {
      finish();
      await pending;
    });
    expect(result.current.busy).toBeNull();
    await act(() => result.current.guard(false, second));
    expect(second).toHaveBeenCalledTimes(1);
  });

  it("frees the guard when the check-out throws", async () => {
    const { result } = renderHook(() => useCheckoutBusy());
    await act(() => result.current.guard(true, () => Promise.reject(new Error("offline"))).catch(() => {}));
    expect(result.current.busy).toBeNull();
  });
});
