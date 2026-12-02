import { render } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { DotSpinner } from "./DotSpinner";

describe("DotSpinner", () => {
  // Decorative: whatever is busy says so in words.
  it("is a 3×3 patch of dots, hidden from screen readers, at the size asked", () => {
    const { container } = render(<DotSpinner size={14} />);
    const svg = container.querySelector("svg")!;
    expect(svg).toHaveAttribute("aria-hidden", "true");
    expect(svg).toHaveAttribute("width", "14");
    expect(svg.querySelectorAll("circle")).toHaveLength(9);
  });
});
