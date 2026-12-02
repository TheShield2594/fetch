import { render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { StarRating } from "./RatingsSection";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getRating: vi.fn(async () => ({ rating: { rating: 8 } })) } };
});

function pointer(coarse: boolean) {
  vi.stubGlobal("matchMedia", (query: string) => ({
    matches: query === "(pointer: coarse)" ? coarse : false,
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  }));
}

afterEach(() => vi.unstubAllGlobals());

describe("StarRating's hint", () => {
  it("says tap on a touch screen", async () => {
    pointer(true);
    render(<StarRating imdbId="tt1" type="movie" />);
    expect(await screen.findByText("Tap your current rating again to remove it.")).toBeInTheDocument();
  });

  it("says click where there is a mouse", async () => {
    pointer(false);
    render(<StarRating imdbId="tt1" type="movie" />);
    expect(await screen.findByText("Click your current rating again to remove it.")).toBeInTheDocument();
  });
});
