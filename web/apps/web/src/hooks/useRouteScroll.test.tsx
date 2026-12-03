import { act, render } from "@testing-library/react";
import { BrowserRouter, MemoryRouter, useNavigate, type NavigateFunction } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useRouteScroll } from "./useRouteScroll";
import { useScrollLock } from "./useScrollLock";

// jsdom doesn't scroll: a window whose offset is whatever was last asked for.
let scrollY = 0;
const scrollTo = vi.fn((_x: number, y: number) => {
  scrollY = y;
});

const scrollBy = async (y: number) => {
  scrollY = y;
  window.dispatchEvent(new Event("scroll"));
  // The offset is recorded on the next frame.
  await act(() => new Promise((resolve) => requestAnimationFrame(() => resolve(undefined))));
};

let navigate: NavigateFunction;
function Harness({ locked = false }: { locked?: boolean }) {
  navigate = useNavigate();
  useRouteScroll();
  return locked ? <Lock /> : null;
}
function Lock() {
  useScrollLock();
  return null;
}

beforeEach(() => {
  scrollY = 0;
  scrollTo.mockClear();
  Object.defineProperty(window, "scrollY", { configurable: true, get: () => scrollY });
  window.scrollTo = scrollTo as unknown as typeof window.scrollTo;
});

afterEach(() => {
  window.scrollTo = () => {};
});

describe("useRouteScroll", () => {
  it("opens a new page at the top", async () => {
    render(
      <MemoryRouter initialEntries={["/shelf"]}>
        <Harness />
      </MemoryRouter>
    );
    await scrollBy(800);

    act(() => void navigate("/calendar"));

    expect(scrollY).toBe(0);
  });

  it("returns to where the page was left on Back", async () => {
    render(
      <MemoryRouter initialEntries={["/shelf"]}>
        <Harness />
      </MemoryRouter>
    );
    await scrollBy(800);
    act(() => void navigate("/calendar"));
    await scrollBy(120);

    act(() => void navigate(-1));

    expect(scrollY).toBe(800);
  });

  it("returns a search-only entry to the offset it kept, even without scrolling there again", async () => {
    render(
      <MemoryRouter initialEntries={["/search?q=a"]}>
        <Harness />
      </MemoryRouter>
    );
    await scrollBy(400);
    act(() => void navigate("/search?q=ab"));
    act(() => void navigate("/calendar"));

    act(() => void navigate(-1));

    expect(scrollY).toBe(400);
  });

  it("keeps the offset when only the search params change", async () => {
    render(
      <MemoryRouter initialEntries={["/search?q=a"]}>
        <Harness />
      </MemoryRouter>
    );
    await scrollBy(400);

    act(() => void navigate("/search?q=ab", { replace: true }));

    expect(scrollY).toBe(400);
  });

  it("doesn't put a page that a locked sheet navigated to at the old page's offset", async () => {
    // The lock compares the browser's own path, so this one runs on the real history.
    window.history.replaceState(null, "", "/shelf");
    const { rerender } = render(
      <BrowserRouter>
        <Harness />
      </BrowserRouter>
    );
    await scrollBy(900);
    // The More sheet opens (locking the page), and a row in it is picked.
    rerender(
      <BrowserRouter>
        <Harness locked />
      </BrowserRouter>
    );
    act(() => void navigate("/calendar"));
    // The sheet closes.
    rerender(
      <BrowserRouter>
        <Harness />
      </BrowserRouter>
    );

    expect(scrollY).toBe(0);
    expect(scrollTo).not.toHaveBeenLastCalledWith(0, 900);
  });

  it("still puts the page back when a sheet closes without navigating", async () => {
    window.history.replaceState(null, "", "/shelf");
    const { rerender } = render(
      <BrowserRouter>
        <Harness locked />
      </BrowserRouter>
    );
    rerender(
      <BrowserRouter>
        <Harness />
      </BrowserRouter>
    );

    expect(scrollTo).toHaveBeenLastCalledWith(0, expect.any(Number));
  });
});
