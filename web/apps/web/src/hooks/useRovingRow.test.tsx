import { render, screen } from "@testing-library/react";
import { useRef } from "react";
import { describe, expect, it } from "vitest";
import { useRovingRow } from "./useRovingRow";

function Row() {
  const ref = useRef<HTMLDivElement>(null);
  useRovingRow(ref);
  return (
    <div ref={ref}>
      {["A", "B"].map((name) => (
        <div key={name}>
          <button type="button" className="card-hit">{name}</button>
          <button type="button">Mark {name}</button>
        </div>
      ))}
    </div>
  );
}

describe("useRovingRow", () => {
  it("leaves one Tab stop in the row, and moves it with focus", () => {
    render(<Row />);
    expect(screen.getByText("A")).toHaveAttribute("tabindex", "0");
    expect(screen.getByText("B")).toHaveAttribute("tabindex", "-1");
    expect(screen.getByText("Mark A")).toHaveAttribute("tabindex", "-1");

    screen.getByText("B").focus();
    expect(screen.getByText("B")).toHaveAttribute("tabindex", "0");
    expect(screen.getByText("A")).toHaveAttribute("tabindex", "-1");
  });
});
