import { render } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { CardFocusRing } from "./CardFocusRing";

function page() {
  return render(
    <>
      <CardFocusRing />
      <button type="button" className="card-hit">One</button>
      <button type="button" className="card-hit">Two</button>
      <button type="button">Not a card</button>
    </>,
  );
}

const ring = () => document.querySelector<HTMLElement>(".card-focus-ring")!;

describe("CardFocusRing", () => {
  it("switches the cards' own rings off while it runs", () => {
    const { unmount } = page();
    expect(document.documentElement.dataset.cardRing).toBe("travel");
    unmount();
    expect(document.documentElement.dataset.cardRing).toBeUndefined();
  });

  it("follows keyboard focus from card to card, and steps aside for anything else", async () => {
    page();
    const user = userEvent.setup();

    await user.tab();
    expect(ring().dataset.shown).toBe("true");
    await user.tab();
    expect(ring().dataset.shown).toBe("true");
    await user.tab();
    expect(ring().dataset.shown).toBe("false");
  });
});
