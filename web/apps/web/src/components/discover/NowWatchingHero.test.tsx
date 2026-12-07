import { act, fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { CheckIn } from "../../api";
import { NowWatchingHero } from "./NowWatchingHero";

/*
 * DiscoverPage only ever renders this component from an active check-in, and
 * its page tests mock `getCheckin` with `checkin: null` — so neither branch of
 * NowWatchingHero is exercised there. A regression that always rendered the
 * flat panel would pass those tests. These cover the two branches directly.
 */

const checkin: CheckIn = {
  type: "episode",
  imdbId: "tt0903747",
  name: "Breaking Bad",
  poster: "https://image.tmdb.org/t/p/w500/p.jpg",
  season: 2,
  episode: 5,
  startedAt: "2026-09-21T00:00:00Z",
};

/** The decorative full-bleed backdrop, not the poster in the card's corner. */
const backdropOf = (container: HTMLElement) =>
  container.querySelector("img.poster-image-backdrop");
// The bottom-up cinematic scrim (see HERO_SCRIM), painted only over a backdrop.
const scrimOf = (container: HTMLElement) =>
  container.querySelector('div[style*="linear-gradient(to top"]');

describe("NowWatchingHero", () => {
  const renderHero = (overrides: Partial<CheckIn> = {}) =>
    render(<NowWatchingHero checkin={{ ...checkin, ...overrides }} onCheckout={vi.fn()} />);

  it("wears the cinematic treatment when there is a backdrop to wear it over", () => {
    const { container } = renderHero({ background: "https://image.tmdb.org/t/p/w500/bd.jpg" });

    expect(backdropOf(container)).toHaveAttribute("src", "https://image.tmdb.org/t/p/w500/bd.jpg");
    expect(scrimOf(container)).toBeInTheDocument();
  });

  it("is a flat panel when there is no backdrop, rather than a scrim over nothing", () => {
    const { container } = renderHero({ background: undefined });

    expect(backdropOf(container)).toBeNull();
    expect(scrimOf(container)).toBeNull();
  });

  // #1107: the buttons say a check-out is working, and take no second press.
  it("shows the check-out in flight and holds both buttons", () => {
    render(<NowWatchingHero checkin={checkin} onCheckout={vi.fn()} busy={true} />);

    expect(screen.getByRole("button", { name: "Logging…" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Check out without logging" })).toBeDisabled();
  });

  // #1110: the hero opens its title, and says how far in you are.
  it("opens the title from the card, and not from the check-out buttons", () => {
    const onOpen = vi.fn();
    const onCheckout = vi.fn();
    render(<NowWatchingHero checkin={checkin} onCheckout={onCheckout} onOpen={onOpen} />);

    fireEvent.click(screen.getByRole("button", { name: "Finished" }));
    fireEvent.click(screen.getByRole("button", { name: "Check out without logging" }));
    expect(onCheckout).toHaveBeenCalledTimes(2);
    expect(onOpen).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole("button", { name: "Open details for Breaking Bad" }));
    expect(onOpen).toHaveBeenCalledTimes(1);
  });

  it("shows how far in and the minutes left when the check-in has a runtime", () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date("2026-09-21T00:15:00Z"));
    try {
      const { container } = renderHero({ startedAt: "2026-09-21T00:00:00Z", expiresAt: "2026-09-21T01:00:00Z" });

      expect(screen.getByText("45 min left")).toBeInTheDocument();
      // A quarter of the hour gone; the words carry it for a screen reader.
      expect(container.querySelector('[aria-hidden="true"] > div[style*="width: 25%"]')).not.toBeNull();
    } finally {
      vi.useRealTimers();
    }
  });

  // Discover can stay open through the whole episode; the hero keeps time.
  it("moves the progress on as time passes, without a re-render from above", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date("2026-09-21T00:15:00Z"));
    try {
      const { container } = renderHero({ startedAt: "2026-09-21T00:00:00Z", expiresAt: "2026-09-21T01:00:00Z" });
      expect(screen.getByText("45 min left")).toBeInTheDocument();

      act(() => vi.advanceTimersByTime(15 * 60_000));

      expect(screen.getByText("30 min left")).toBeInTheDocument();
      expect(container.querySelector('[aria-hidden="true"] > div[style*="width: 50%"]')).not.toBeNull();
    } finally {
      vi.useRealTimers();
    }
  });

  it("runs no clock when the check-in has no runtime", () => {
    vi.useFakeTimers();
    try {
      renderHero({ expiresAt: undefined });
      expect(vi.getTimerCount()).toBe(0);
    } finally {
      vi.useRealTimers();
    }
  });

  it("stops its clock when it goes away", () => {
    vi.useFakeTimers();
    try {
      const { unmount } = renderHero({ startedAt: "2026-09-21T00:00:00Z", expiresAt: "2026-09-21T01:00:00Z" });
      expect(vi.getTimerCount()).toBe(1);
      unmount();
      expect(vi.getTimerCount()).toBe(0);
    } finally {
      vi.useRealTimers();
    }
  });

  it("draws no progress when the check-in has no runtime", () => {
    renderHero({ expiresAt: undefined });

    expect(screen.queryByText(/min left/)).toBeNull();
  });
});
