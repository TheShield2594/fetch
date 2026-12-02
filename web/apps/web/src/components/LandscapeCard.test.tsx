import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { LandscapeCard } from "./LandscapeCard";
import { installCardShortcuts } from "../utils/cardShortcuts";
import { ToastProvider } from "../hooks/useToast";

vi.mock("./media-detail/RatingsSection", () => ({ StarRating: () => null }));

/** A touch screen, or not, as far as `(pointer: coarse)` is concerned. */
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

function renderCard() {
  const dismiss = vi.fn();
  const mark = vi.fn();
  render(
    <ToastProvider>
    <LandscapeCard
      art={null}
      artIsBackdrop={false}
      title="Severance"
      onOpen={() => {}}
      openLabel="Open details for Severance"
      action={{ icon: "check", label: "Mark S2:E5 of Severance watched", onClick: mark }}
      dismiss={{ label: "Remove Severance from Up next", onClick: dismiss }}
      sheetTitle={{ imdbId: "tt11280740", type: "series", name: "Severance" }}
    />
    </ToastProvider>,
  );
  return { dismiss, mark };
}

describe("LandscapeCard's Remove", () => {
  it("is a × on the card where there is a mouse", () => {
    pointer(false);
    renderCard();

    expect(screen.getByRole("button", { name: "Remove Severance from Up next" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "More for Severance" })).not.toBeInTheDocument();
  });

  // A thumb's width from the ✓ is the wrong place for the one action nobody
  // should hit by accident.
  it("moves into the card's ⋯ sheet on a touch screen", async () => {
    pointer(true);
    const { dismiss } = renderCard();

    expect(screen.queryByRole("button", { name: "Remove Severance from Up next" })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "More for Severance" }));

    const sheet = await screen.findByRole("dialog", { name: "Severance" });
    await userEvent.click(within(sheet).getByRole("button", { name: "Remove from Up next" }));
    expect(dismiss).toHaveBeenCalledTimes(1);
  });
});

describe("LandscapeCard's keys", () => {
  // The ⌘K palette lists M on a focused card; on Up next it is the card's ✓.
  it("marks the card watched with M", async () => {
    pointer(false);
    const uninstall = installCardShortcuts();
    const { mark } = renderCard();

    screen.getByRole("button", { name: "Open details for Severance" }).focus();
    await userEvent.keyboard("m");

    expect(mark).toHaveBeenCalledTimes(1);
    uninstall();
  });
});
