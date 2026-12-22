import { act, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { usePullToRefresh, type RefreshHandler } from "../hooks/usePullToRefresh";
import { useScrollLock } from "../hooks/useScrollLock";
import { PullToRefresh } from "./PullToRefresh";

function Page({ refresh, enabled }: { refresh: RefreshHandler; enabled?: boolean }) {
  usePullToRefresh(refresh, enabled);
  return <p>Page body</p>;
}
const Lock = () => {
  useScrollLock();
  return null;
};

const show = (refresh: RefreshHandler, { enabled = true, locked = false } = {}) =>
  render(
    <>
      <header>Header</header>
      <main id="main-content">
        <Page refresh={refresh} enabled={enabled} />
      </main>
      {locked && <Lock />}
      <PullToRefresh />
    </>
  );

/** One finger from (100, 100), by the given travel, then lifted. */
const drag = (dx: number, dy: number, target: Element = screen.getByText("Page body")) => {
  const touch = (x: number, y: number) => ({ touches: [{ clientX: x, clientY: y }] });
  fireEvent.touchStart(target, touch(100, 100));
  fireEvent.touchMove(target, touch(100 + dx / 2, 100 + dy / 2));
  fireEvent.touchMove(target, touch(100 + dx, 100 + dy));
  fireEvent.touchEnd(target, { touches: [] });
};

describe("PullToRefresh", () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("asks the page again, and says so until the answer is in", async () => {
    let answer = () => {};
    const refresh = vi.fn(() => new Promise<void>((done) => (answer = done)));
    show(refresh);
    drag(0, 200);
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("status")).toHaveTextContent("Refreshing");

    // A second pull while the first is out is not a second request.
    drag(0, 200);
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(refresh).toHaveBeenCalledTimes(1);

    answer();
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByRole("status")).toBeEmptyDOMElement();
  });

  it("puts the disc away when a second finger lands mid-pull", () => {
    const refresh = vi.fn();
    show(refresh);
    const body = screen.getByText("Page body");
    const finger = { clientX: 100, clientY: 100 };
    fireEvent.touchStart(body, { touches: [finger] });
    fireEvent.touchMove(body, { touches: [{ clientX: 100, clientY: 300 }] });
    expect(screen.getByTestId("pull-to-refresh").style.opacity).toBe("1");
    fireEvent.touchStart(body, { touches: [finger, finger] });
    expect(screen.getByTestId("pull-to-refresh").style.opacity).toBe("0");
    fireEvent.touchEnd(body, { touches: [] });
    expect(refresh).not.toHaveBeenCalled();
  });

  it("ends when the page's load fails", async () => {
    show(() => Promise.reject(new Error("offline")));
    drag(0, 200);
    await act(() => vi.advanceTimersByTimeAsync(700));
    expect(screen.getByRole("status")).toBeEmptyDOMElement();
  });

  it.each([
    ["a short pull", 0, 80],
    ["a swipe along a row", 200, 150],
    ["a push up", 0, -200],
  ])("leaves %s alone", async (_name, dx, dy) => {
    const refresh = vi.fn();
    show(refresh);
    drag(dx, dy);
    await act(() => vi.advanceTimersByTimeAsync(700));
    expect(refresh).not.toHaveBeenCalled();
  });

  it("does nothing away from the top, under an overlay, outside the page or where the page withdrew it", async () => {
    const refresh = vi.fn();
    vi.stubGlobal("scrollY", 40);
    const scrolled = show(refresh);
    drag(0, 200);
    scrolled.unmount();
    vi.stubGlobal("scrollY", 0);

    const locked = show(refresh, { locked: true });
    drag(0, 200);
    locked.unmount();

    const withdrawn = show(refresh, { enabled: false });
    drag(0, 200);
    withdrawn.unmount();

    show(refresh);
    drag(0, 200, screen.getByText("Header"));
    await act(() => vi.advanceTimersByTimeAsync(700));
    expect(refresh).not.toHaveBeenCalled();
  });

  it("leaves a drag alone while the page is pinched in, where it pans", async () => {
    vi.stubGlobal("visualViewport", { scale: 2 });
    const refresh = vi.fn();
    show(refresh);
    drag(0, 200);
    await act(() => vi.advanceTimersByTimeAsync(700));
    expect(refresh).not.toHaveBeenCalled();
  });
});
