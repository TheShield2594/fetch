import { useState } from "react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
import { ReorderControls, moveItem, useDragReorder } from "./reorder";

function List({ initial = ["One", "Two", "Three", "Four"] }: { initial?: string[] }) {
  const [items, setItems] = useState(initial);
  const move = (from: number, to: number) => setItems((current) => moveItem(current, from, to));
  const { rowProps, dragOverIndex } = useDragReorder(move);
  return (
    <ul aria-label="Rows">
      {items.map((item, index) => (
        <li key={item} {...rowProps(index)} data-over={dragOverIndex === index ? "" : undefined}>
          <ReorderControls index={index} count={items.length} label={item} onMove={move} />
          <span>{item}</span>
        </li>
      ))}
    </ul>
  );
}

const order = () => within(screen.getByRole("list", { name: "Rows" })).getAllByRole("listitem").map((li) => li.textContent);

afterEach(() => {
  vi.restoreAllMocks();
});

describe("reorder by touch, keyboard and Move to (#995)", () => {
  it("drags a row by its grip with a finger", () => {
    render(<List />);
    const rows = screen.getAllByRole("listitem");
    const elementFromPoint = vi.fn(() => rows[2] as Element);
    Object.defineProperty(document, "elementFromPoint", { value: elementFromPoint, configurable: true });
    const grip = screen.getByRole("button", { name: "Reorder One" });
    fireEvent.pointerDown(grip, { pointerId: 1, pointerType: "touch", button: 0, clientX: 5, clientY: 200 });
    fireEvent.pointerMove(grip, { pointerId: 1, pointerType: "touch", clientX: 5, clientY: 260 });
    expect(rows[2]?.hasAttribute("data-over")).toBe(true);
    fireEvent.pointerUp(grip, { pointerId: 1, pointerType: "touch", clientX: 5, clientY: 260 });
    expect(order()).toEqual(["Two", "Three", "One", "Four"]);
  });

  it("ignores a touch that starts outside the grip, and Escape cancels a drag", () => {
    render(<List />);
    const rows = screen.getAllByRole("listitem");
    Object.defineProperty(document, "elementFromPoint", { value: () => rows[3], configurable: true });
    fireEvent.pointerDown(screen.getByText("One"), { pointerId: 1, pointerType: "touch", button: 0 });
    fireEvent.pointerUp(screen.getByText("One"), { pointerId: 1, pointerType: "touch" });
    const grip = screen.getByRole("button", { name: "Reorder One" });
    fireEvent.pointerDown(grip, { pointerId: 2, pointerType: "touch", button: 0 });
    fireEvent.pointerMove(grip, { pointerId: 2, pointerType: "touch" });
    fireEvent.keyDown(window, { key: "Escape" });
    fireEvent.pointerUp(grip, { pointerId: 2, pointerType: "touch" });
    expect(order()).toEqual(["One", "Two", "Three", "Four"]);
  });

  it("picks a row up with Space, moves it with the arrows and End, and reads each step out", () => {
    render(<List />);
    const grip = screen.getByRole("button", { name: "Reorder Two" });
    fireEvent.keyDown(grip, { key: " " });
    expect(screen.getAllByRole("listitem")[1]?.hasAttribute("data-reorder-grabbed")).toBe(true);
    fireEvent.keyDown(grip, { key: "ArrowUp" });
    expect(order()).toEqual(["Two", "One", "Three", "Four"]);
    fireEvent.keyDown(grip, { key: "End" });
    expect(order()).toEqual(["One", "Three", "Four", "Two"]);
    expect(document.getElementById("reorder-announcer")?.textContent).toBe("Two, position 4 of 4.");
    fireEvent.keyDown(grip, { key: "Enter" });
    expect(document.getElementById("reorder-announcer")?.textContent).toMatch(/put down at position 4/);
  });

  it("puts a picked-up row back on Escape", () => {
    render(<List />);
    const grip = screen.getByRole("button", { name: "Reorder Three" });
    fireEvent.keyDown(grip, { key: "Enter" });
    fireEvent.keyDown(grip, { key: "Home" });
    expect(order()).toEqual(["Three", "One", "Two", "Four"]);
    fireEvent.keyDown(grip, { key: "Escape" });
    expect(order()).toEqual(["One", "Two", "Three", "Four"]);
  });

  it("moves a row to the top, the bottom or a numbered position", () => {
    render(<List />);
    fireEvent.click(screen.getByRole("button", { name: "Move Three to…" }));
    fireEvent.click(screen.getByRole("button", { name: "Move to top" }));
    expect(order()).toEqual(["Three", "One", "Two", "Four"]);
    fireEvent.click(screen.getByRole("button", { name: "Move Three to…" }));
    fireEvent.change(screen.getByLabelText("Position"), { target: { value: "3" } });
    fireEvent.click(screen.getByRole("button", { name: "Move" }));
    expect(order()).toEqual(["One", "Two", "Three", "Four"]);
    fireEvent.click(screen.getByRole("button", { name: "Move One to…" }));
    fireEvent.click(screen.getByRole("button", { name: "Move to bottom" }));
    expect(order()).toEqual(["Two", "Three", "Four", "One"]);
  });
});
