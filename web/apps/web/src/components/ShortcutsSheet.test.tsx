import { act, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it } from "vitest";
import { openShortcutsSheet, ShortcutsSheet } from "./ShortcutsSheet";
import { setSingleKeyShortcuts } from "../utils/shortcut";

afterEach(() => setSingleKeyShortcuts(true));

describe("ShortcutsSheet", () => {
  it("opens on ? and closes on Escape", async () => {
    const user = userEvent.setup();
    render(<ShortcutsSheet />);
    expect(screen.queryByRole("dialog")).toBeNull();
    await user.keyboard("?");
    expect(await screen.findByRole("dialog", { name: "Keyboard shortcuts" })).toBeInTheDocument();
    expect(screen.getByText("Mark watched")).toBeInTheDocument();
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  // #1074: "/" and the go-to keys are listed with the rest.
  it("lists / and the G sequences", async () => {
    const user = userEvent.setup();
    render(<ShortcutsSheet />);
    await user.keyboard("?");
    const sheet = await screen.findByRole("dialog", { name: "Keyboard shortcuts" });

    expect(within(sheet).getByText("/")).toBeInTheDocument();
    expect(within(sheet).getByRole("heading", { name: "Go to (G, then a letter)" })).toBeInTheDocument();
    expect(within(sheet).getByText("G L")).toBeInTheDocument();
    expect(within(sheet).getByText("Lists")).toBeInTheDocument();
  });

  // #1294: the palette has no phone button, so a phone user is pointed elsewhere.
  it("says the palette is keyboard only, and where to search on a phone", async () => {
    const user = userEvent.setup();
    render(<ShortcutsSheet />);
    await user.keyboard("?");
    const sheet = await screen.findByRole("dialog", { name: "Keyboard shortcuts" });

    expect(within(sheet).getByText(/K is keyboard only\. On a phone, use the Search tab\./)).toBeInTheDocument();
  });

  it("leaves ? alone while typing", async () => {
    const user = userEvent.setup();
    render(<><input aria-label="Search" /><ShortcutsSheet /></>);
    await user.type(screen.getByRole("textbox", { name: "Search" }), "?");
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(screen.getByRole("textbox", { name: "Search" })).toHaveValue("?");
  });

  // WCAG 2.1.4: single-key shortcuts can be turned off, and back on.
  it("stops answering ? when switched off, and still opens from the menu", async () => {
    const user = userEvent.setup();
    render(<ShortcutsSheet />);
    await user.keyboard("?");
    await user.click(await screen.findByRole("switch", { name: "Single-key shortcuts" }));
    await user.keyboard("{Escape}");
    await user.keyboard("?");
    expect(screen.queryByRole("dialog")).toBeNull();

    act(() => openShortcutsSheet());
    expect(await screen.findByRole("switch", { name: "Single-key shortcuts" })).not.toBeChecked();
  });
});
