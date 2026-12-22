import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { resetPageSettledForTests, trackLoad, whenPageSettled } from "./pageSettled";

beforeEach(() => {
  resetPageSettledForTests();
  vi.useFakeTimers();
});

afterEach(() => {
  resetPageSettledForTests();
  vi.useRealTimers();
  document.body.replaceChildren();
});

function deferred() {
  let resolve!: () => void;
  let reject!: (reason: Error) => void;
  const promise = new Promise<void>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe("whenPageSettled", () => {
  it("runs once nothing has been out for a moment", () => {
    const run = vi.fn();
    whenPageSettled(run);
    vi.advanceTimersByTime(299);
    expect(run).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(run).toHaveBeenCalledTimes(1);
  });

  // The kids gate's order: an answer, then the page's chunk, then its requests.
  it("waits for each load that follows from the one before, failed or not", async () => {
    const run = vi.fn();
    whenPageSettled(run);
    const profile = deferred();
    const chunk = deferred();
    const page = deferred();
    void trackLoad(profile.promise);
    await vi.advanceTimersByTimeAsync(2000);
    profile.resolve();
    await vi.advanceTimersByTimeAsync(100);
    void trackLoad(chunk.promise);
    await vi.advanceTimersByTimeAsync(2000);
    chunk.resolve();
    await vi.advanceTimersByTimeAsync(100);
    trackLoad(page.promise).catch(() => {});
    await vi.advanceTimersByTimeAsync(2000);
    expect(run).not.toHaveBeenCalled();

    page.reject(new Error("no"));
    await vi.advanceTimersByTimeAsync(300);
    expect(run).toHaveBeenCalledTimes(1);
  });

  it("waits for above-the-fold artwork", () => {
    const run = vi.fn();
    const img = document.createElement("img");
    img.setAttribute("fetchpriority", "high");
    let complete = false;
    Object.defineProperty(img, "complete", { get: () => complete });
    document.body.append(img);

    whenPageSettled(run);
    vi.advanceTimersByTime(1000);
    expect(run).not.toHaveBeenCalled();
    complete = true;
    vi.advanceTimersByTime(300);
    expect(run).toHaveBeenCalledTimes(1);
  });

  it.each(["pointerdown", "keydown"])("stops waiting on a %s", (type) => {
    const run = vi.fn();
    whenPageSettled(run);
    window.dispatchEvent(new Event(type));
    expect(run).toHaveBeenCalledTimes(1);
  });

  it("gives up waiting after ten seconds", () => {
    const run = vi.fn();
    whenPageSettled(run);
    void trackLoad(new Promise(() => {}));
    vi.advanceTimersByTime(9999);
    expect(run).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(run).toHaveBeenCalledTimes(1);
  });
});
