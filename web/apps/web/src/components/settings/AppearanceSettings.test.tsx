import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ThemeContext } from "../../hooks/useTheme";
import { AppearanceSettings } from "./AppearanceSettings";
import { WEEK_START_OPTIONS } from "../../utils/weekStart";

describe("AppearanceSettings", () => {
  it("shows each theme as a swatch with a reason, and picks one", async () => {
    const user = userEvent.setup();
    const chooseTheme = vi.fn();
    render(
      <ThemeContext.Provider value={{ theme: "fetch", chooseTheme }}>
        <AppearanceSettings />
      </ThemeContext.Provider>
    );

    const radios = screen.getAllByRole("radio");
    expect(radios).toHaveLength(5);
    expect(screen.getByRole("radio", { name: "Fetch" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Midnight Cinema" })).toHaveAccessibleDescription("Deep navy and marquee gold");

    await user.click(screen.getByRole("radio", { name: "Matinee" }));
    expect(chooseTheme).toHaveBeenCalledWith("matinee");
    expect(screen.getByText(/Saved to this profile/)).toBeInTheDocument();
  });

  it("offers the week-start choice and saves it to this device (#1127)", async () => {
    const user = userEvent.setup();
    render(
      <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
        <AppearanceSettings />
      </ThemeContext.Provider>
    );

    // Labels are the select's own options, so screen-reader users hear what
    // the issue spells out: locale default, Sunday, Monday, Saturday.
    const select = screen.getByLabelText("Week starts on");
    expect(screen.getAllByRole("option").map((option) => option.textContent)).toEqual(
      WEEK_START_OPTIONS.map((option) => option.label),
    );
    expect(select).toHaveValue("locale");

    await user.selectOptions(select, "monday");
    expect(select).toHaveValue("monday");
    expect(window.localStorage.getItem("fetch_week_start")).toBe("monday");
    expect(screen.getByText(/Saved to this device/)).toBeInTheDocument();
  });
});
