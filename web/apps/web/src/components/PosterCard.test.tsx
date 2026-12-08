import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { PosterCard } from "./PosterCard";

const marks = () => document.querySelector("[data-card-marks]");

// #1211: the watched and in-list marks are status, not controls.
describe("PosterCard's watched and in-list marks", () => {
  it("draws them as one flat corner tag, not as button-sized discs", () => {
    render(<PosterCard poster={null} name="Solaris" onOpen={() => {}} watched inLists={["Watchlist"]} />);

    const tag = marks();
    expect(tag).not.toBeNull();
    expect(tag).toHaveAttribute("aria-hidden", "true");
    expect(tag?.querySelector("[title='Watched']")).not.toBeNull();
    expect(tag?.querySelector("[title='In Watchlist']")).not.toBeNull();
    for (const el of [tag!, ...Array.from(tag!.querySelectorAll("*"))]) {
      const cls = el.getAttribute("class") ?? "";
      expect(cls).not.toMatch(/\brounded-full\b/);
      expect(cls).not.toMatch(/\bh-7\b/);
    }
  });

  it("adds nothing interactive: the card's open button is still its only one", () => {
    render(<PosterCard poster={null} name="Solaris" onOpen={() => {}} watched inLists={["Watchlist"]} />);

    expect(screen.getAllByRole("button")).toHaveLength(1);
    expect(screen.getByRole("button", { name: "Open details for Solaris" })).toBeInTheDocument();
  });

  it("keeps saying what they mean to assistive tech in the caption", () => {
    render(<PosterCard poster={null} name="Solaris" watched inLists={["Watchlist", "Noir"]} />);

    expect(screen.getByText("Watched")).toHaveClass("sr-only");
    expect(screen.getByText("In Watchlist, Noir")).toHaveClass("sr-only");
  });

  it("draws no tag for a title neither watched nor listed", () => {
    render(<PosterCard poster={null} name="Solaris" />);

    expect(marks()).toBeNull();
  });
});
