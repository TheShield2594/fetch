import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { ShortcutsSheet } from "./ShortcutsSheet";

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

  it("leaves ? alone while typing", async () => {
    const user = userEvent.setup();
    render(<><input aria-label="Search" /><ShortcutsSheet /></>);
    await user.type(screen.getByRole("textbox", { name: "Search" }), "?");
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(screen.getByRole("textbox", { name: "Search" })).toHaveValue("?");
  });
});
