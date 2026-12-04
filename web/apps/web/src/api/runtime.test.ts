import { beforeEach, describe, expect, it, vi } from "vitest";
import { runtimeConfig } from "./runtime";

/**
 * #1064: a browser with site storage blocked (privacy mode, or cookies turned
 * off) throws on every `localStorage` call instead of quietly storing nothing,
 * and `getProfileId` runs in App's first render — one unguarded access is the
 * whole app in the error boundary, on a device the app otherwise works on.
 * Every access in the module goes through guarded helpers; these checks pin
 * that: each entry point stays callable, and a blocked read degrades to
 * "absent" rather than throwing.
 *
 * Spied on the prototype — every `localStorage` in the page goes through it —
 * and throwing a `DOMException` the way a real browser does, not a plain
 * `Error`.
 */
describe("runtimeConfig with site storage blocked", () => {
  const denied = () => {
    throw new DOMException("Access is denied for this document.", "SecurityError");
  };

  beforeEach(() => {
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(denied);
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(denied);
    vi.spyOn(Storage.prototype, "removeItem").mockImplementation(denied);
  });

  it("reads a profile id as absent instead of taking the app down", () => {
    expect(runtimeConfig.getProfileId()).toBe("");
  });

  it("sets a profile id without throwing, and the write simply doesn't stick", () => {
    expect(() => runtimeConfig.setProfileId("profile-1")).not.toThrow();
    expect(runtimeConfig.getProfileId()).toBe("");
  });

  it("clears a profile id without throwing", () => {
    expect(() => runtimeConfig.setProfileId("")).not.toThrow();
  });

  it("sets a session id without throwing", () => {
    expect(() => runtimeConfig.setSessionId("session-1")).not.toThrow();
  });
});
