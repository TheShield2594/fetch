import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import { DotNumber } from "./DotNumber";

describe("DotNumber", () => {
  it("keeps the figure as real text and hides the dots from assistive technology", () => {
    const { container } = render(<DotNumber value="1,204" />);
    expect(screen.getByText("1,204")).toHaveClass("sr-only");
    const svg = container.querySelector("svg");
    expect(svg).toHaveAttribute("aria-hidden", "true");
    expect(svg?.querySelectorAll("circle").length).toBeGreaterThan(0);
  });

  it("sets a value it has no glyph for as plain text rather than dropping a character", () => {
    const { container } = render(<DotNumber value="4½" />);
    expect(container.querySelector("svg")).toBeNull();
    expect(screen.getByText("4½")).not.toHaveClass("sr-only");
  });

  it("leaves a figure a neighbour already says out of the accessibility tree", () => {
    const { container } = render(<DotNumber value="4/8" spoken={false} />);
    expect(container.firstElementChild).toHaveAttribute("aria-hidden", "true");
    expect(container.textContent).toBe("4/8");
  });
});
