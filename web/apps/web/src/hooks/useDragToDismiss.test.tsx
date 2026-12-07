import { act, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useRef } from "react";
import { useDragToDismiss } from "./useDragToDismiss";

function Sheet({ onDismiss, canStart, enabled }: { onDismiss: () => void; canStart?: () => boolean; enabled?: boolean }) {
  const ref = useRef<HTMLDivElement>(null);
  useDragToDismiss(ref, onDismiss, { ...(enabled === undefined ? {} : { enabled }), ...(canStart ? { canStart } : {}) });
  return (
    <div ref={ref} data-testid="sheet">
      <button type="button">Row</button>
    </div>
  );
}

let now = 0;

/** jsdom has no PointerEvent: a MouseEvent carrying the pointer's fields. */
function pointer(target: Element, type: string, clientY: number, { pointerType = "touch", clientX = 0 } = {}) {
  const event = new MouseEvent(type, { bubbles: true, cancelable: true, clientX, clientY });
  Object.assign(event, { pointerType, pointerId: 1, isPrimary: true });
  act(() => {
    target.dispatchEvent(event);
  });
}

/** A drag from y=0 to `to`, `ms` long, in ten even steps. */
function drag(target: Element, to: number, { ms = 1000, pointerType = "touch", clientX = 0 } = {}) {
  pointer(target, "pointerdown", 0, { pointerType });
  for (let step = 1; step <= 10; step++) {
    now += ms / 10;
    pointer(target, "pointermove", (to * step) / 10, { pointerType, clientX: (clientX * step) / 10 });
  }
  pointer(target, "pointerup", to, { pointerType, clientX });
}

const sheet = () => screen.getByTestId("sheet");

beforeEach(() => {
  now = 0;
  vi.spyOn(performance, "now").mockImplementation(() => now);
  // 400px tall: a quarter is 100px.
  vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockReturnValue({ height: 400 } as DOMRect);
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe("useDragToDismiss", () => {
  it("dismisses a slow drag past a quarter of the height", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    drag(sheet(), 150);

    expect(onDismiss).toHaveBeenCalledTimes(1);
  });

  it("follows the finger while dragging", () => {
    render(<Sheet onDismiss={vi.fn()} />);

    pointer(sheet(), "pointerdown", 0);
    pointer(sheet(), "pointermove", 40);

    expect(sheet().style.transform).toBe("translateY(40px)");
  });

  it("springs back from a short, slow drag", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    drag(sheet(), 60);

    expect(onDismiss).not.toHaveBeenCalled();
    expect(sheet().style.transform).toBe("");
  });

  it("dismisses a short flick", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    // 60px in 50ms: 1.2px/ms.
    drag(sheet(), 60, { ms: 50 });

    expect(onDismiss).toHaveBeenCalledTimes(1);
  });

  it("leaves a mouse alone", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    drag(sheet(), 300, { pointerType: "mouse" });

    expect(onDismiss).not.toHaveBeenCalled();
    expect(sheet().style.transform).toBe("");
  });

  it("leaves the gesture alone when canStart says no", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} canStart={() => false} />);

    drag(sheet(), 300);

    expect(onDismiss).not.toHaveBeenCalled();
    expect(sheet().style.transform).toBe("");
  });

  it("does nothing while disabled", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} enabled={false} />);

    drag(sheet(), 300);

    expect(onDismiss).not.toHaveBeenCalled();
  });

  it("ignores a drag that goes up or mostly across", () => {
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    drag(sheet(), -300);
    drag(sheet(), 150, { clientX: 400 });

    expect(onDismiss).not.toHaveBeenCalled();
  });

  it("swallows the click the lifted finger would send", () => {
    const clicked = vi.fn();
    render(<Sheet onDismiss={vi.fn()} />);
    const row = screen.getByRole("button", { name: "Row" });
    row.addEventListener("click", clicked);

    drag(row, 150);
    act(() => row.click());

    expect(clicked).not.toHaveBeenCalled();
  });

  it("under reduced motion stays put, but a long enough drag still dismisses", () => {
    vi.spyOn(window, "matchMedia").mockImplementation((query: string) => ({ matches: query.includes("reduce"), media: query }) as MediaQueryList);
    const onDismiss = vi.fn();
    render(<Sheet onDismiss={onDismiss} />);

    pointer(sheet(), "pointerdown", 0);
    pointer(sheet(), "pointermove", 40);
    expect(sheet().style.transform).toBe("");
    for (let y = 60; y <= 150; y += 30) {
      now += 200;
      pointer(sheet(), "pointermove", y);
    }
    pointer(sheet(), "pointerup", 150);

    expect(onDismiss).toHaveBeenCalledTimes(1);
  });
});
