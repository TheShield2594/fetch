import { describe, expect, it } from "vitest";
import { toDeviceSyncView, toDeviceView } from "./device-view.js";

const seen = new Date("2026-05-01T10:00:00.000Z");

describe("toDeviceView", () => {
  it("gives dates as ISO strings and a never-seen device a null", () => {
    expect(toDeviceView({ id: "d1", name: "Living room", createdAt: seen, lastSeenAt: null })).toEqual({
      id: "d1",
      name: "Living room",
      createdAt: "2026-05-01T10:00:00.000Z",
      lastSeenAt: null,
    });
  });
});

describe("toDeviceSyncView", () => {
  it("is the one shape /devices and /sync/overview list a device in", () => {
    expect(
      toDeviceSyncView({
        id: "d1",
        name: "Living room",
        lastSeenAt: seen,
        appVersion: "0.1.0",
        flavor: "tv",
        lastSyncAt: seen,
        lastSyncOk: false,
        lastSyncError: "Timed out",
      })
    ).toEqual({
      id: "d1",
      name: "Living room",
      lastSeenAt: "2026-05-01T10:00:00.000Z",
      appVersion: "0.1.0",
      flavor: "tv",
      lastSyncAt: "2026-05-01T10:00:00.000Z",
      lastSyncOk: false,
      lastSyncError: "Timed out",
      appTooOld: true,
    });
  });
});
