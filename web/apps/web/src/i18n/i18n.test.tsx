import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { useTranslation } from "react-i18next";
import en from "./en.json";
import { browserLanguage, i18n, preferredLanguage, setUiLanguageOverride, UI_LANGUAGE_KEY, uiLanguageOverride } from ".";
import { AppearanceSettings } from "../components/settings/AppearanceSettings";
import { NAV_DESTINATIONS } from "../components/navDestinations";
import { ThemeContext } from "../hooks/useTheme";

/** The files #1175 moved over; the ESLint guard covers the same list. */
const SHELL_FILES = [
  "App.tsx",
  "components/Sidebar.tsx",
  "components/sidebar-data.ts",
  "components/MobileTabBar.tsx",
  "components/ProfileMenu.tsx",
  "components/ProfileMenuPanel.tsx",
  "components/PhoneSettingsButton.tsx",
  "components/navDestinations.ts",
];

const src = (file: string) => readFileSync(resolve(__dirname, "..", file), "utf8");

/** A dotted key's value in the catalogue, or undefined. */
function lookup(key: string): unknown {
  return key.split(".").reduce<unknown>((node, part) => (node && typeof node === "object" ? (node as Record<string, unknown>)[part] : undefined), en);
}

function Probe() {
  const { t } = useTranslation();
  return <p>{t("shell.mobileTabBar.more")}</p>;
}

describe("the shell catalogue (#1175)", () => {
  it("has every key the shell files ask for", () => {
    const keys = SHELL_FILES.flatMap((file) => [...src(file).matchAll(/["'`](shell\.[A-Za-z0-9_.]+)["'`]/g)].map((m) => m[1]!));
    // The scan finds something in every file, so a moved file isn't silently skipped.
    for (const file of SHELL_FILES) expect(src(file), file).toMatch(/["'`]shell\./);
    const missing = [...new Set(keys)].filter((key) => typeof lookup(key) !== "string");
    expect(missing).toEqual([]);
    expect(keys.length).toBeGreaterThan(40);
  });

  it("names every destination in the catalogue, in the same English", () => {
    for (const item of NAV_DESTINATIONS) expect(i18n.t(item.labelKey)).toBe(item.label);
  });

  it("resolves keys written with the namespace in front", () => {
    expect(i18n.t("shell.sidebar.manageHeading")).toBe("TV & settings");
    expect(i18n.t("shell.profileMenuPanel.lock", { name: "Ann" })).toBe("Lock Ann");
  });
});

describe("the UI language (#1175)", () => {
  beforeAll(() => {
    // A second language for the plumbing to choose, since only English ships.
    i18n.addResourceBundle("de", "shell", { mobileTabBar: { more: "Mehr" } });
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    window.localStorage.removeItem(UI_LANGUAGE_KEY);
    await i18n.changeLanguage("en");
  });

  it("follows the browser's first preferred language when nothing is picked", () => {
    vi.spyOn(navigator, "languages", "get").mockReturnValue(["fr-CA", "en"]);
    expect(uiLanguageOverride()).toBeNull();
    expect(browserLanguage()).toBe("fr-CA");
    expect(preferredLanguage()).toBe("fr-CA");
  });

  it("resolves a language that doesn't ship to English, and says so on <html lang>", async () => {
    vi.spyOn(navigator, "languages", "get").mockReturnValue(["fr-CA"]);
    await setUiLanguageOverride(null);
    expect(i18n.language).toBe("fr-CA");
    expect(i18n.t("shell.mobileTabBar.more")).toBe("More");
    expect(document.documentElement.lang).toBe("en");
  });

  it("keeps the override in this browser, switches without a reload, and moves <html lang> with it", async () => {
    render(<Probe />);
    expect(screen.getByText("More")).toBeInTheDocument();

    await setUiLanguageOverride("de");
    expect(window.localStorage.getItem(UI_LANGUAGE_KEY)).toBe("de");
    expect(await screen.findByText("Mehr")).toBeInTheDocument();
    expect(document.documentElement.lang).toBe("de");
    // What the next page load starts from.
    expect(preferredLanguage()).toBe("de");

    await setUiLanguageOverride(null);
    expect(window.localStorage.getItem(UI_LANGUAGE_KEY)).toBeNull();
    expect(await screen.findByText("More")).toBeInTheDocument();
  });
});

describe("Appearance → Language (#1175)", () => {
  afterEach(async () => {
    window.localStorage.removeItem(UI_LANGUAGE_KEY);
    await i18n.changeLanguage("en");
  });

  const renderAppearance = () =>
    render(
      <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
        <AppearanceSettings />
      </ThemeContext.Provider>
    );

  it("matches the browser by default, and stores a pick per browser", async () => {
    const user = userEvent.setup();
    renderAppearance();
    const select = screen.getByLabelText("Language");
    expect(select).toHaveValue("browser");
    expect(screen.getByRole("option", { name: "Match browser" })).toBeInTheDocument();
    expect(screen.getByRole("option", { name: "English" })).toBeInTheDocument();

    await user.selectOptions(select, "en");
    expect(window.localStorage.getItem(UI_LANGUAGE_KEY)).toBe("en");
    expect(document.documentElement.lang).toBe("en");

    await user.selectOptions(select, "browser");
    expect(window.localStorage.getItem(UI_LANGUAGE_KEY)).toBeNull();
  });

  it("shows a stored pick on the way back in", () => {
    window.localStorage.setItem(UI_LANGUAGE_KEY, "en");
    renderAppearance();
    expect(screen.getByLabelText("Language")).toHaveValue("en");
  });
});
