import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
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
    render(<NowWatchingHero checkin={{ ...checkin, ...overrides }} onCheckout={vi.fn().mockResolvedValue(undefined)} />);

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

  // #1107: one press, one request, and the buttons say it's working.
  it("holds both buttons while a check-out is in flight, and frees them when it ends", async () => {
    let finish!: () => void;
    const onCheckout = vi.fn(() => new Promise<void>((resolve) => (finish = resolve)));
    const user = userEvent.setup();
    render(<NowWatchingHero checkin={checkin} onCheckout={onCheckout} />);

    await user.click(screen.getByRole("button", { name: "Finished" }));
    expect(screen.getByRole("button", { name: "Logging…" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Check out without logging" })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Check out without logging" }));
    expect(onCheckout).toHaveBeenCalledTimes(1);

    finish();
    await waitFor(() => expect(screen.getByRole("button", { name: "Finished" })).toBeEnabled());
  });
});
