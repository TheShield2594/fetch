/**
 * The periodic update check, and its lifetime.
 *
 * The browser only looks for a new service worker when the page navigates, and
 * an installed PWA left resident for weeks may never navigate — so without this
 * interval a household can sit on a stale build indefinitely and the "new
 * version available" prompt never fires.
 *
 * The interval's *lifetime* needs its own care, because `onRegisteredSW` is
 * called when registration resolves, which can be after this component has gone
 * away: an interval armed then is one nothing is left to clear.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, fireEvent, render, screen } from "@testing-library/react";
import { lastRegisterSWOptions, resetRegisterSWStub } from "../test/pwa-register-stub";
import { UpdatePrompt } from "./UpdatePrompt";

vi.mock("../api", () => ({ tellServiceWorkerWhereTheApiIs: vi.fn(async () => {}) }));

const HOUR_MS = 60 * 60 * 1000;

/** Drives the callback vite-plugin-pwa would call once a worker registered. */
const reportRegistered = (registration?: { update: () => Promise<void> }) =>
  lastRegisterSWOptions()?.onRegisteredSW?.(
    "/sw.js",
    registration as unknown as ServiceWorkerRegistration | undefined
  );

beforeEach(() => {
  vi.useFakeTimers();
  resetRegisterSWStub();
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe("the periodic update check", () => {
  it("asks the registration for an update every hour", () => {
    const update = vi.fn(async () => {});
    render(<UpdatePrompt />);

    reportRegistered({ update });
    expect(update).not.toHaveBeenCalled();

    vi.advanceTimersByTime(HOUR_MS);
    expect(update).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(HOUR_MS * 2);
    expect(update).toHaveBeenCalledTimes(3);
  });

  it("does not ask while the device has no connection", () => {
    // A check with no network is a fetch that can only fail, and a failed one
    // puts a console error in front of a self-hoster whose install is fine.
    const update = vi.fn(async () => {});
    vi.spyOn(navigator, "onLine", "get").mockReturnValue(false);
    render(<UpdatePrompt />);

    reportRegistered({ update });
    vi.advanceTimersByTime(HOUR_MS * 3);

    expect(update).not.toHaveBeenCalled();
  });

  it("stops checking once the component is gone", () => {
    const update = vi.fn(async () => {});
    const { unmount } = render(<UpdatePrompt />);
    reportRegistered({ update });

    unmount();
    vi.advanceTimersByTime(HOUR_MS * 3);

    expect(update).not.toHaveBeenCalled();
  });

  it("never arms an interval for a registration that resolved after unmount", () => {
    // `registerSW` resolves on its own schedule, so this callback can arrive
    // after the effect's cleanup has already run — at which point `clearInterval`
    // has nothing to clear and the interval it arms outlives everything that
    // could stop it. A StrictMode double-mount is the reliable way to see it.
    const update = vi.fn(async () => {});
    const { unmount } = render(<UpdatePrompt />);

    unmount();
    reportRegistered({ update });
    vi.advanceTimersByTime(HOUR_MS * 3);

    expect(update).not.toHaveBeenCalled();
  });

  it("survives a registration that reports no registration object at all", () => {
    render(<UpdatePrompt />);

    expect(() => reportRegistered(undefined)).not.toThrow();
    expect(() => vi.advanceTimersByTime(HOUR_MS)).not.toThrow();
  });
});

/**
 * The height it publishes for the toast stack (#1062).
 *
 * On a phone the prompt and the toast stack sit in the same bottom band, and
 * the prompt (z-110) covers a fresh toast along with the Undo button in it.
 * The prompt publishes its measured height as `--update-prompt-h`, and the
 * stack's phone offset reads it with a 0px default, so the two stack instead
 * of overlapping.
 *
 * jsdom has no layout engine, so a stand-in observer drives the measurement
 * directly: a real one delivers an initial entry on observe and another
 * every time the element's size changes, which is what the refire stands in
 * for.
 */
describe("the toast-stack offset it publishes", () => {
  const instances: { refire: () => void }[] = [];

  class FiringResizeObserver {
    private readonly callback: ResizeObserverCallback;

    constructor(callback: ResizeObserverCallback) {
      this.callback = callback;
      instances.push(this);
    }

    refire() {
      this.callback([], this as unknown as ResizeObserver);
    }

    observe() {
      this.refire();
    }

    unobserve() {}

    disconnect() {}
  }

  /** Raises the prompt as vite-plugin-pwa would once a worker is ready. */
  const raiseUpdate = () => {
    lastRegisterSWOptions()?.onNeedRefresh?.();
  };

  const property = () => document.documentElement.style.getPropertyValue("--update-prompt-h");

  beforeEach(() => {
    instances.length = 0;
    vi.stubGlobal("ResizeObserver", FiringResizeObserver);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("publishes its measured height while the prompt is showing", () => {
    render(<UpdatePrompt />);

    // The observe itself publishes: jsdom reports a zero-height box, so what
    // lands is the 12px gap on its own — a real viewport would add the card
    // to it. The point being checked is that the property is driven by
    // measurement, not a constant.
    act(() => {
      raiseUpdate();
    });
    expect(property()).toBe("12px");

    // The card wraps its row on a narrow viewport; a real observer re-reports
    // at the height it settles to, and the property follows it, gap included.
    const card = screen.getByRole("status");
    vi.spyOn(card, "getBoundingClientRect").mockReturnValue({ height: 44 } as DOMRect);
    act(() => {
      instances.at(-1)?.refire();
    });
    expect(property()).toBe("56px");
  });

  it("clears the property once the prompt is dismissed", () => {
    render(<UpdatePrompt />);

    act(() => {
      raiseUpdate();
    });
    expect(property()).toBe("12px");

    // Dismiss starts the exit; jsdom runs no animations, so the close is
    // driven by the hook's own fallback (`useExitAnimation` arms a 500ms
    // backstop for exactly this case). The card going down takes the
    // property with it — an update raised again later re-publishes.
    fireEvent.click(screen.getByRole("button", { name: "Dismiss update notification" }));
    act(() => {
      vi.advanceTimersByTime(500);
    });

    expect(screen.queryByRole("status")).not.toBeInTheDocument();
    expect(property()).toBe("");
  });
});
