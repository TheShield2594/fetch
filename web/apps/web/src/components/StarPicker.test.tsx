import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { StarPicker } from "./StarPicker";
import { first } from "../test/present";

describe("StarPicker", () => {
  it("offers ten half-star values across five stars", () => {
    render(<StarPicker value={null} onRate={vi.fn()} />);

    // Five stars, each split in half: the same ten values the API stores.
    expect(screen.getAllByRole("button")).toHaveLength(10);
    expect(screen.getByRole("button", { name: "Rate 0.5 out of 5" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Rate 2.5 out of 5" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Rate 5 out of 5" })).toBeInTheDocument();
  });

  it("reports the stored 1-10 value, not the star count", async () => {
    const onRate = vi.fn();
    render(<StarPicker value={null} onRate={onRate} />);

    await userEvent.click(screen.getByRole("button", { name: "Rate 3.5 out of 5" }));

    expect(onRate).toHaveBeenCalledWith(7);
  });

  it("shows the saved rating and offers it back for clearing", () => {
    render(<StarPicker value={9} onRate={vi.fn()} />);

    const current = screen.getByRole("button", {
      name: "Your rating: 4.5 out of 5. Activate to remove it",
    });
    expect(current).toHaveAttribute("aria-pressed", "true");
    expect(screen.getByText("4.5/5")).toBeInTheDocument();
  });

  it("previews a rating below the one already saved", async () => {
    // Hovering under the committed rating has to empty the stars above the
    // pointer, or nothing shows what the click would do.
    render(<StarPicker value={9} onRate={vi.fn()} />);

    await userEvent.hover(screen.getByRole("button", { name: "Rate 2 out of 5" }));

    expect(screen.getByText("2/5")).toBeInTheDocument();
  });

  it("keeps one tab stop per picker, with the arrow keys moving between values", async () => {
    // A seasons list holds a picker per season and per episode; ten tab stops
    // apiece would bury everything below them.
    render(<StarPicker value={9} onRate={vi.fn()} />);

    const tabbable = screen
      .getAllByRole("button")
      .filter((button) => button.getAttribute("tabindex") !== "-1");
    expect(tabbable).toHaveLength(1);
    const onlyTabbable = first(tabbable, "tabbable star");
    expect(onlyTabbable).toHaveAccessibleName("Your rating: 4.5 out of 5. Activate to remove it");

    onlyTabbable.focus();
    await userEvent.keyboard("{ArrowRight}");
    expect(screen.getByRole("button", { name: "Rate 5 out of 5" })).toHaveFocus();
    await userEvent.keyboard("{ArrowLeft}{ArrowLeft}");
    expect(screen.getByRole("button", { name: "Rate 4 out of 5" })).toHaveFocus();
  });

  it("names what is being rated when given a subject", () => {
    render(<StarPicker value={null} onRate={vi.fn()} subject="Season 3" />);

    expect(screen.getByRole("button", { name: "Rate Season 3 4 out of 5" })).toBeInTheDocument();
  });

  it("does not fire while disabled", async () => {
    const onRate = vi.fn();
    render(<StarPicker value={null} onRate={onRate} disabled />);

    await userEvent.click(screen.getByRole("button", { name: "Rate 4 out of 5" }));

    expect(onRate).not.toHaveBeenCalled();
  });
});

// #1205: under a finger, one 48x44 target per star.
describe("StarPicker on a touch screen", () => {
  const coarsePointer = () =>
    vi.stubGlobal("matchMedia", (query: string) => ({
      matches: query === "(pointer: coarse)",
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
      dispatchEvent: () => false,
    }));

  afterEach(() => vi.unstubAllGlobals());

  it("draws one button per star, filling the 48x44 cell", () => {
    coarsePointer();
    render(<StarPicker value={null} onRate={vi.fn()} />);

    const buttons = screen.getAllByRole("button");
    expect(buttons).toHaveLength(5);
    expect(screen.getByRole("button", { name: "Rate 4 out of 5" })).toHaveClass("inset-0");
    const cell = first(buttons, "star").parentElement!;
    expect(cell).toHaveClass("w-12");
    expect(cell.className).toContain("h-11");
  });

  it("cycles a star through full, half and cleared", async () => {
    coarsePointer();
    const onRate = vi.fn();
    const { rerender } = render(<StarPicker value={null} onRate={onRate} />);

    await userEvent.click(screen.getByRole("button", { name: "Rate 4 out of 5" }));
    expect(onRate).toHaveBeenLastCalledWith(8);

    rerender(<StarPicker value={8} onRate={onRate} />);
    const full = screen.getByRole("button", { name: "Your rating: 4 out of 5. Activate for 3.5" });
    expect(full).toHaveAttribute("aria-pressed", "true");
    await userEvent.click(full);
    expect(onRate).toHaveBeenLastCalledWith(7);

    rerender(<StarPicker value={7} onRate={onRate} />);
    await userEvent.click(screen.getByRole("button", { name: "Your rating: 3.5 out of 5. Activate to remove it" }));
    expect(onRate).toHaveBeenLastCalledWith(7);
  });

  it("keeps one tab stop, on the star holding the rating, with the arrows moving between stars", async () => {
    coarsePointer();
    render(<StarPicker value={5} onRate={vi.fn()} />);

    const holding = screen.getByRole("button", { name: "Your rating: 2.5 out of 5. Activate to remove it" });
    expect(holding).toHaveAttribute("tabindex", "0");
    expect(screen.getAllByRole("button").filter((b) => b.getAttribute("tabindex") === "0")).toHaveLength(1);
    holding.focus();
    await userEvent.keyboard("{ArrowRight}");
    expect(screen.getByRole("button", { name: "Rate 4 out of 5" })).toHaveFocus();
  });

  it("leaves the small picker in halves", () => {
    coarsePointer();
    render(<StarPicker value={null} onRate={vi.fn()} size="sm" />);
    expect(screen.getAllByRole("button")).toHaveLength(10);
  });
});
