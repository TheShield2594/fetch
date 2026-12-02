import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { api } from "../../api";
import { afterEach, describe, expect, it, vi } from "vitest";
import { StarRating } from "./RatingsSection";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getRating: vi.fn(async () => ({ rating: { rating: 8 } })),
      setRating: vi.fn(async (_id: string, _type: string, rating: number) => ({ rating: { rating } })),
      deleteRating: vi.fn(async () => undefined),
    },
  };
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

describe("StarRating's feedback", () => {
  it("says what it saved, with an Undo that puts the old rating back", async () => {
    pointer(false);
    const onToast = vi.fn();
    render(<StarRating imdbId="tt1" type="movie" subject="Arrival" onToast={onToast} />);
    await userEvent.click(await screen.findByRole("button", { name: /Rate 3 out of 5/ }));
    expect(onToast).toHaveBeenCalledWith("Rated Arrival 3 out of 5", "success", expect.objectContaining({ action: expect.anything() }));
    onToast.mock.calls[0]![2].action.onAction();
    await vi.waitFor(() => expect(api.setRating).toHaveBeenLastCalledWith("tt1", "movie", 8, expect.anything()));
  });
});
