import { act, renderHook } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Device } from "../api";
import { usePolledDevices } from "./usePolledDevices";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { getDevices: vi.fn() } };
});

const { api } = await import("../api");
const getDevices = vi.mocked(api.getDevices);

const device = (lastSyncAt: string): Device => ({
  id: "d1",
  name: "Living room",
  createdAt: "2026-12-01T10:00:00Z",
  lastSeenAt: null,
  appVersion: null,
  flavor: null,
  lastSyncAt,
  lastSyncOk: true,
  lastSyncError: null,
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

afterEach(() => {
  getDevices.mockReset();
});

describe("usePolledDevices", () => {
  it("keeps a reload's answer when an older poll answers after it", async () => {
    const poll = deferred<{ devices: Device[] }>();
    const reload = deferred<{ devices: Device[] }>();
    getDevices.mockReturnValueOnce(poll.promise).mockReturnValueOnce(reload.promise);

    const { result } = renderHook(() => usePolledDevices(true, 60_000));
    expect(getDevices).toHaveBeenCalledTimes(1);

    let reloaded!: Promise<void>;
    act(() => {
      reloaded = result.current.reload();
    });
    await act(async () => {
      reload.resolve({ devices: [device("2026-12-07T10:05:00Z")] });
      await reloaded;
    });
    expect(result.current.devices?.[0]?.lastSyncAt).toBe("2026-12-07T10:05:00Z");

    // The poll started first and answers last, with the older list: ignored.
    await act(async () => {
      poll.resolve({ devices: [device("2026-12-07T10:00:00Z")] });
      await poll.promise;
    });
    expect(result.current.devices?.[0]?.lastSyncAt).toBe("2026-12-07T10:05:00Z");
  });
});
