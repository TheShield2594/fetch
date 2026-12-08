import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { act, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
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
    expect(radios).toHaveLength(6);
    expect(screen.getByRole("radio", { name: "Fetch" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Midnight Cinema" })).toHaveAccessibleDescription("Deep navy and marquee gold");

    await user.click(screen.getByRole("radio", { name: "Matinee" }));
    expect(chooseTheme).toHaveBeenCalledWith("matinee");
    expect(screen.getByText(/Saved to this profile/)).toBeInTheDocument();
  });

  it("offers Match system, and shows it as the choice once picked (#1078)", async () => {
    const user = userEvent.setup();
    const chooseTheme = vi.fn();
    const { rerender } = render(
      <ThemeContext.Provider value={{ theme: "fetch", chooseTheme }}>
        <AppearanceSettings />
      </ThemeContext.Provider>
    );

    const system = screen.getByRole("radio", { name: "Match system" });
    expect(system).toHaveAccessibleDescription("Light or Fetch, following your device");
    await user.click(system);
    expect(chooseTheme).toHaveBeenCalledWith("system");

    rerender(
      <ThemeContext.Provider value={{ theme: "system", chooseTheme }}>
        <AppearanceSettings />
      </ThemeContext.Provider>
    );
    expect(screen.getByRole("radio", { name: "Match system" })).toBeChecked();
    expect(screen.getByRole("radio", { name: "Light" })).not.toBeChecked();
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
    expect(within(select).getAllByRole("option").map((option) => option.textContent)).toEqual(
      WEEK_START_OPTIONS.map((option) => option.label),
    );
    expect(select).toHaveValue("locale");

    await user.selectOptions(select, "monday");
    expect(select).toHaveValue("monday");
    expect(window.localStorage.getItem("fetch_week_start")).toBe("monday");
    expect(screen.getByText(/Saved to this device/)).toBeInTheDocument();
  });

  describe("Higher contrast (#1326)", () => {
    const html = document.documentElement;
    const MORE = "(prefers-contrast: more)";

    // A matchMedia the test can flip, with working change listeners.
    function mockMedia(matches: boolean) {
      const state = { matches };
      const listeners = new Set<() => void>();
      vi.stubGlobal("matchMedia", (query: string) => ({
        get matches() {
          return query === MORE && state.matches;
        },
        media: query,
        onchange: null,
        addListener() {},
        removeListener() {},
        addEventListener: (_type: string, fn: () => void) => {
          if (query === MORE) listeners.add(fn);
        },
        removeEventListener: (_type: string, fn: () => void) => {
          listeners.delete(fn);
        },
        dispatchEvent: () => false,
      }));
      return (next: boolean) => {
        state.matches = next;
        for (const fn of listeners) fn();
      };
    }

    const renderAppearance = () =>
      render(
        <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
          <AppearanceSettings />
        </ThemeContext.Provider>
      );

    afterEach(() => {
      vi.unstubAllGlobals();
      vi.restoreAllMocks();
      html.removeAttribute("data-contrast");
      delete (window as Window & { __fetchContrast?: string }).__fetchContrast;
    });

    it("is off by default, and On sets data-contrast and saves it to this browser", async () => {
      const user = userEvent.setup();
      renderAppearance();

      const select = screen.getByLabelText("Higher contrast");
      expect(within(select).getAllByRole("option").map((option) => option.textContent)).toEqual([
        "Off",
        "On",
        "Match system",
      ]);
      expect(select).toHaveValue("off");
      expect(html).not.toHaveAttribute("data-contrast");
      expect(screen.getByText(/Saved in this browser/)).toBeInTheDocument();

      await user.selectOptions(select, "on");
      expect(window.localStorage.getItem("fetch:contrast")).toBe("on");
      expect(html).toHaveAttribute("data-contrast", "more");

      await user.selectOptions(select, "off");
      expect(window.localStorage.getItem("fetch:contrast")).toBe("off");
      expect(html).not.toHaveAttribute("data-contrast");
    });

    it("keeps a saved choice", () => {
      window.localStorage.setItem("fetch:contrast", "on");
      renderAppearance();
      expect(screen.getByLabelText("Higher contrast")).toHaveValue("on");
      expect(html).toHaveAttribute("data-contrast", "more");
    });

    it("keeps an unsaved choice for the rest of the visit when Appearance is opened again", async () => {
      vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
        throw new Error("QuotaExceededError");
      });
      const user = userEvent.setup();
      const first = renderAppearance();
      await user.selectOptions(screen.getByLabelText("Higher contrast"), "on");
      expect(html).toHaveAttribute("data-contrast", "more");
      first.unmount();

      renderAppearance();
      expect(screen.getByLabelText("Higher contrast")).toHaveValue("on");
      expect(html).toHaveAttribute("data-contrast", "more");
    });

    it("Match system follows the device's contrast setting as it changes", async () => {
      const setDevice = mockMedia(false);
      const user = userEvent.setup();
      renderAppearance();

      await user.selectOptions(screen.getByLabelText("Higher contrast"), "system");
      expect(window.localStorage.getItem("fetch:contrast")).toBe("system");
      expect(html).not.toHaveAttribute("data-contrast");

      act(() => setDevice(true));
      expect(html).toHaveAttribute("data-contrast", "more");
      act(() => setDevice(false));
      expect(html).not.toHaveAttribute("data-contrast");
    });
  });

  describe("Reduce motion (#1327)", () => {
    const html = document.documentElement;

    const renderAppearance = () =>
      render(
        <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
          <AppearanceSettings />
        </ThemeContext.Provider>
      );

    afterEach(() => {
      vi.restoreAllMocks();
      html.removeAttribute("data-motion");
      window.localStorage.removeItem("fetch:motion");
    });

    it("matches the system by default; On and Off set data-motion and save it to this browser", async () => {
      const user = userEvent.setup();
      renderAppearance();

      const select = screen.getByLabelText("Reduce motion");
      expect(within(select).getAllByRole("option").map((option) => option.textContent)).toEqual([
        "Match system",
        "On",
        "Off",
      ]);
      expect(select).toHaveValue("system");
      expect(html).not.toHaveAttribute("data-motion");
      expect(screen.getByText(/even if your device asks for less motion\. Applies to this browser/)).toBeInTheDocument();

      await user.selectOptions(select, "reduce");
      expect(window.localStorage.getItem("fetch:motion")).toBe("reduce");
      expect(html).toHaveAttribute("data-motion", "reduce");

      await user.selectOptions(select, "full");
      expect(window.localStorage.getItem("fetch:motion")).toBe("full");
      expect(html).toHaveAttribute("data-motion", "full");

      await user.selectOptions(select, "system");
      expect(window.localStorage.getItem("fetch:motion")).toBe("system");
      expect(html).not.toHaveAttribute("data-motion");
    });

    it("shows the choice the page loaded with", () => {
      // What public/theme-init.js leaves behind from a saved On.
      html.setAttribute("data-motion", "reduce");
      renderAppearance();
      expect(screen.getByLabelText("Reduce motion")).toHaveValue("reduce");
    });

    it("still applies for this visit when the browser won't save it", async () => {
      vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
        throw new Error("QuotaExceededError");
      });
      const user = userEvent.setup();
      const first = renderAppearance();
      await user.selectOptions(screen.getByLabelText("Reduce motion"), "full");
      expect(html).toHaveAttribute("data-motion", "full");
      first.unmount();

      renderAppearance();
      expect(screen.getByLabelText("Reduce motion")).toHaveValue("full");
    });
  });

  describe("Text size (#1328)", () => {
    const html = document.documentElement;
    const source = readFileSync(resolve(__dirname, "../../../public/theme-init.js"), "utf8");

    const renderAppearance = () =>
      render(
        <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
          <AppearanceSettings />
        </ThemeContext.Provider>
      );

    afterEach(() => {
      html.removeAttribute("data-text-size");
      html.removeAttribute("data-theme");
      html.removeAttribute("data-contrast");
      window.localStorage.removeItem("fetch:text-size");
    });

    it("is Default to start with; Large sets data-text-size and saves it to this browser", async () => {
      const user = userEvent.setup();
      renderAppearance();

      const group = screen.getByRole("group", { name: "Text size" });
      const buttons = within(group).getAllByRole("button");
      expect(buttons.map((button) => button.textContent)).toEqual(["Default", "Large", "Larger"]);
      expect(within(group).getByRole("button", { name: "Default" })).toHaveAttribute("aria-pressed", "true");
      expect(html).not.toHaveAttribute("data-text-size");
      expect(screen.getByText(/quick brown fox/)).toBeInTheDocument();

      await user.click(within(group).getByRole("button", { name: "Large" }));
      expect(window.localStorage.getItem("fetch:text-size")).toBe("large");
      expect(html).toHaveAttribute("data-text-size", "large");
      expect(within(group).getByRole("button", { name: "Large" })).toHaveAttribute("aria-pressed", "true");

      await user.click(within(group).getByRole("button", { name: "Default" }));
      expect(window.localStorage.getItem("fetch:text-size")).toBe("default");
      expect(html).not.toHaveAttribute("data-text-size");
    });

    it("reads a saved size back on reload, before the app mounts", async () => {
      const user = userEvent.setup();
      const first = renderAppearance();
      await user.click(within(screen.getByRole("group", { name: "Text size" })).getByRole("button", { name: "Larger" }));
      first.unmount();

      // A reload: a fresh document, then the pre-paint script, then the app.
      html.removeAttribute("data-text-size");
      new Function(source)();
      expect(html).toHaveAttribute("data-text-size", "larger");

      renderAppearance();
      expect(within(screen.getByRole("group", { name: "Text size" })).getByRole("button", { name: "Larger" })).toHaveAttribute(
        "aria-pressed",
        "true"
      );
    });

    it("ignores a stored size it doesn't know", () => {
      window.localStorage.setItem("fetch:text-size", "huge");
      new Function(source)();
      expect(html).not.toHaveAttribute("data-text-size");
    });
  });
});
