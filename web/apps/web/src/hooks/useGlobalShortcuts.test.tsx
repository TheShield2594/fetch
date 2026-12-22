import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, useLocation } from "react-router";
import { useGlobalShortcuts } from "./useGlobalShortcuts";
import { GO_TO_WINDOW_MS } from "../utils/globalShortcuts";
import { setSingleKeyShortcuts } from "../utils/shortcut";
import { useEscapeKey } from "./useEscapeKey";

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="path">{location.pathname}</p>;
}

function Harness({ openPalette }: { openPalette: () => void }) {
  useGlobalShortcuts({ openPalette });
  return null;
}

/** Any overlay on the modal layer stack. */
function OpenDialog() {
  useEscapeKey(() => {}, true);
  return <div role="dialog" aria-label="Open dialog" />;
}

/** Renders, then waits for the handler's chunk, which the hook fetches on mount. */
async function renderShortcuts({ path = "/", dialog = false } = {}) {
  const openPalette = vi.fn();
  render(
    <MemoryRouter initialEntries={[path]}>
      <Harness openPalette={openPalette} />
      <LocationProbe />
      <input aria-label="Some field" />
      {path === "/search" && <input aria-label="Search films and shows" data-search-input="" defaultValue="dune" />}
      {dialog && <OpenDialog />}
    </MemoryRouter>
  );
  await act(async () => {
    await import("../utils/globalShortcuts");
  });
  return { openPalette, user: userEvent.setup() };
}

const path = () => screen.getByTestId("path").textContent;

afterEach(() => {
  setSingleKeyShortcuts(true);
  vi.useRealTimers();
});

describe("useGlobalShortcuts", () => {
  it("opens the palette on / away from the Search page", async () => {
    const { openPalette, user } = await renderShortcuts();

    await user.keyboard("/");

    expect(openPalette).toHaveBeenCalledTimes(1);
  });

  it("puts the cursor in the Search page's own field on /search, without typing the /", async () => {
    const { openPalette, user } = await renderShortcuts({ path: "/search" });
    const field = screen.getByRole("textbox", { name: "Search films and shows" });

    await user.keyboard("/");

    expect(field).toHaveFocus();
    expect(field).toHaveValue("dune");
    expect((field as HTMLInputElement).selectionStart).toBe(0);
    expect((field as HTMLInputElement).selectionEnd).toBe(4);
    expect(openPalette).not.toHaveBeenCalled();
  });

  it("goes to Discover on g then d, and to Lists on g then l", async () => {
    const { user } = await renderShortcuts();

    await user.keyboard("gd");
    expect(path()).toBe("/discover");

    await user.keyboard("gl");
    expect(path()).toBe("/lists");
  });

  it("does nothing for g then an unmapped key", async () => {
    const { user } = await renderShortcuts({ path: "/stats" });

    await user.keyboard("gx");
    // And the letter after that is no longer waiting on a g.
    await user.keyboard("d");

    expect(path()).toBe("/stats");
  });

  it("forgets the g after 1.5 seconds", async () => {
    await renderShortcuts({ path: "/stats" });
    vi.useFakeTimers();
    const press = (key: string) =>
      act(() => {
        window.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true }));
      });

    press("g");
    vi.advanceTimersByTime(GO_TO_WINDOW_MS + 100);
    press("d");

    expect(path()).toBe("/stats");
  });

  it("keeps the letter from a focused card's own keys", async () => {
    const { user } = await renderShortcuts();
    const cardKeys = vi.fn();
    document.addEventListener("keydown", cardKeys);

    await user.keyboard("gt");

    expect(path()).toBe("/stats");
    // The g reaches the page as usual; the letter it was waiting for doesn't.
    expect(cardKeys.mock.calls.map(([e]) => (e as KeyboardEvent).key)).toEqual(["g"]);
    document.removeEventListener("keydown", cardKeys);
  });

  it("leaves every key alone while typing in a field", async () => {
    const { openPalette, user } = await renderShortcuts();
    const field = screen.getByRole("textbox", { name: "Some field" });

    await user.type(field, "/gd");

    expect(field).toHaveValue("/gd");
    expect(openPalette).not.toHaveBeenCalled();
    expect(path()).toBe("/");
  });

  it("leaves every key alone while a dialog is open", async () => {
    const { openPalette, user } = await renderShortcuts({ dialog: true });

    await user.keyboard("/gd");

    expect(openPalette).not.toHaveBeenCalled();
    expect(path()).toBe("/");
  });

  it("ignores a modifier", async () => {
    const { openPalette, user } = await renderShortcuts();

    await user.keyboard("{Control>}/{/Control}");
    await user.keyboard("g{Alt>}d{/Alt}");

    expect(openPalette).not.toHaveBeenCalled();
    expect(path()).toBe("/");
  });

  // WCAG 2.1.4
  it("does nothing once single-key shortcuts are turned off", async () => {
    setSingleKeyShortcuts(false);
    const { openPalette, user } = await renderShortcuts();

    await user.keyboard("/gd");

    expect(openPalette).not.toHaveBeenCalled();
    expect(path()).toBe("/");
  });
});
