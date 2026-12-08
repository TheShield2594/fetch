import { describe, expect, it } from "vitest";
import { deviceKind, deviceNoun, flavorLabel } from "./deviceKind";

describe("deviceKind (#1043)", () => {
  it("reads a device's kind from the build it reported", () => {
    expect(deviceKind({ flavor: "desktop" })).toBe("computer");
    expect(deviceKind({ flavor: "playstore" })).toBe("tv");
    expect(deviceKind({ flavor: "full" })).toBe("tv");
    expect(deviceKind({ flavor: null })).toBeNull();
    expect(deviceKind({})).toBeNull();
  });

  it("names the device and its flavour for people, never the raw desktop id", () => {
    expect(deviceNoun({ flavor: "desktop" })).toBe("computer");
    expect(deviceNoun({ flavor: "full" })).toBe("TV");
    expect(deviceNoun({ flavor: null })).toBe("device");
    expect(flavorLabel("desktop")).toBe("Desktop");
    expect(flavorLabel("playstore")).toBe("Play Store");
    expect(flavorLabel("nightly")).toBe("nightly");
  });
});
