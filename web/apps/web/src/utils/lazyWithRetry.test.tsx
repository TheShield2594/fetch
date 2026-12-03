import { Suspense } from "react";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ErrorBoundary } from "../components/ErrorBoundary";
import { ChunkLoadError, lazyWithRetry, reloadForChunkOnce } from "./lazyWithRetry";

const realLocation = window.location;
const reload = vi.fn();

beforeEach(() => {
  // React and the boundary both log a caught error; that is not signal here.
  vi.spyOn(console, "error").mockImplementation(() => {});
  Object.defineProperty(window, "location", { configurable: true, value: { ...realLocation, reload } });
  window.sessionStorage.clear();
});

afterEach(() => {
  vi.restoreAllMocks();
  reload.mockReset();
  Object.defineProperty(window, "location", { configurable: true, value: realLocation });
});

function Page({ label }: { label: string }) {
  return <p>{label}</p>;
}

/** A loader that fails `failures` times, as a dropped connection or a missing chunk does, then works. */
const flakyLoader = (failures: number) => {
  let calls = 0;
  const load = vi.fn(async () => {
    calls += 1;
    if (calls <= failures) throw new TypeError("Failed to fetch dynamically imported module: /assets/Page-abc.js");
    return { default: Page };
  });
  return load;
};

const renderPage = (Lazy: typeof Page) =>
  render(
    <ErrorBoundary variant="page">
      <Suspense fallback={<p>Loading…</p>}>
        <Lazy label="the page" />
      </Suspense>
    </ErrorBoundary>
  );

describe("lazyWithRetry (#1060)", () => {
  it("brings a page back on Try again after its chunk failed once", async () => {
    const user = userEvent.setup();
    const load = flakyLoader(1);
    const Lazy = lazyWithRetry(load);
    renderPage(Lazy);

    expect(await screen.findByRole("alert")).toHaveTextContent("This page failed to load");
    // Failing doesn't start another import on its own: that would be a loop.
    expect(load).toHaveBeenCalledTimes(1);

    await user.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByText("the page")).toBeInTheDocument();
    expect(load).toHaveBeenCalledTimes(2);
    expect(reload).not.toHaveBeenCalled();
  });

  it("reloads the page once when the chunk is still missing after Try again", async () => {
    const user = userEvent.setup();
    const load = flakyLoader(Infinity);
    renderPage(lazyWithRetry(load));

    await screen.findByRole("alert");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    await screen.findByRole("alert");
    expect(reload).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it("doesn't reload again right after a reload for the same reason, and keeps retrying", async () => {
    const user = userEvent.setup();
    window.sessionStorage.setItem("fetch:chunk-reload-at", String(Date.now()));
    const load = flakyLoader(Infinity);
    renderPage(lazyWithRetry(load));

    await screen.findByRole("alert");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    await screen.findByRole("alert");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    await screen.findByRole("alert");

    expect(reload).not.toHaveBeenCalled();
    expect(load).toHaveBeenCalledTimes(3);
  });

  it("leaves a page that threw while rendering to a plain retry, without reloading", async () => {
    const user = userEvent.setup();
    let throws = true;
    function Throws() {
      if (throws) throw new Error("render blew up");
      return <p>recovered</p>;
    }
    render(
      <ErrorBoundary variant="page">
        <Throws />
      </ErrorBoundary>
    );
    await user.click(screen.getByRole("button", { name: "Try again" }));
    throws = false;
    await user.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByText("recovered")).toBeInTheDocument();
    expect(reload).not.toHaveBeenCalled();
  });

  it("tags a failed import as a chunk error, keeping the original as its cause", async () => {
    const cause = new TypeError("Failed to fetch dynamically imported module");
    const Lazy = lazyWithRetry<typeof Page>(() => Promise.reject(cause));
    const caught: unknown[] = [];
    vi.spyOn(console, "error").mockImplementation((...args: unknown[]) => caught.push(...args));
    renderPage(Lazy);
    await screen.findByRole("alert");

    const error = caught.find((value) => value instanceof ChunkLoadError) as ChunkLoadError | undefined;
    expect(error?.cause).toBe(cause);
  });
});

describe("reloadForChunkOnce", () => {
  it("reloads, then refuses within the guard window, then reloads again after it", () => {
    expect(reloadForChunkOnce(1_000_000)).toBe(true);
    expect(reloadForChunkOnce(1_030_000)).toBe(false);
    expect(reloadForChunkOnce(1_061_000)).toBe(true);
    expect(reload).toHaveBeenCalledTimes(2);
  });
});
