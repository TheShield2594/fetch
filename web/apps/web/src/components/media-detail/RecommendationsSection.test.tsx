import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { TrendingMeta } from "../../api";
import { RecommendationsSection } from "./RecommendationsSection";

const rec = (id: string, name: string): TrendingMeta =>
  ({ id, type: "movie", name, year: 2001 });

// #1091: the same arrows every rail has, not a hand-rolled pair.
describe("RecommendationsSection", () => {
  it("scrolls with the shared ScrollArrows, hidden on touch", () => {
    render(<RecommendationsSection items={[rec("tt1", "Stalker"), rec("tt2", "Mirror")]} loading={false} onSelect={vi.fn()} />);

    const left = screen.getByRole("button", { name: "Scroll recommendations left", hidden: true });
    const right = screen.getByRole("button", { name: "Scroll recommendations right", hidden: true });
    // ScrollArrows' md size and its touch rule.
    expect(left).toHaveClass("h-8", "w-8", "tap-target");
    expect(right.parentElement).toHaveClass("[@media(pointer:coarse)]:hidden");
  });
});
