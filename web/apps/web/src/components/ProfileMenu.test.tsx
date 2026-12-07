import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { MemoryRouter, useLocation, useNavigate } from "react-router";
import { ProfileContext } from "../hooks/useProfile";
import { ThemeContext } from "../hooks/useTheme";
import { ProfileMenu } from "./ProfileMenu";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { ...actual.api, logout: vi.fn().mockResolvedValue(undefined) } };
});

function renderMenu(
  openSwitcher = vi.fn(),
  chooseTheme = vi.fn(),
  hasPin = false,
  kids = false,
  { path = "/", variant = "header" }: { path?: string; variant?: "header" | "rail" } = {}
) {
  render(
    <MemoryRouter initialEntries={[path]}>
      <ProfileContext.Provider
        value={{
          profile: {
            id: "p1",
            name: "Sam",
            hasPin,
            avatarColorHex: "#22c55e",
            ...(kids ? { parental: { isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE" as const, allowUnrated: false } } : {}),
          },
          setProfile: vi.fn(),
          patchProfile: vi.fn(),
          setProfileLoadFailed: vi.fn(),
          switcherOpen: false,
          openSwitcher,
          closeSwitcher: vi.fn(),
        }}
      >
        <ThemeContext.Provider value={{ theme: "fetch", chooseTheme }}>
          <ProfileMenu variant={variant} />
        </ThemeContext.Provider>
      </ProfileContext.Provider>
    </MemoryRouter>
  );
  return { openSwitcher, chooseTheme };
}

describe("ProfileMenu", () => {
  it("opens on the avatar with the profile's own options, focused on the first", async () => {
    const user = userEvent.setup();
    renderMenu();
    await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));

    const menu = await screen.findByRole("dialog", { name: "Profile" });
    // The profile itself leads, and is the way to its own page.
    await waitFor(() => expect(screen.getByRole("link", { name: /Sam/ })).toHaveFocus());
    expect(screen.getByRole("link", { name: /Sam/ })).toHaveAttribute("href", "/profile");
    expect(menu).toHaveTextContent("Sam");
    expect(screen.getByRole("button", { name: "Switch profile" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Manage profiles" })).toHaveAttribute("href", "/settings?section=profile");
    expect(screen.getByRole("link", { name: "Appearance" })).toHaveAttribute("href", "/settings?section=appearance");
    expect(screen.getByRole("button", { name: "Sign out" })).toBeInTheDocument();
  });

  it("opens from the keyboard into the menu, and moves with the arrow keys", async () => {
    const user = userEvent.setup();
    renderMenu();
    screen.getByRole("button", { name: "Profile menu, Sam" }).focus();
    await user.keyboard("{Enter}");
    await waitFor(() => expect(screen.getByRole("link", { name: /Sam/ })).toHaveFocus());
    await user.keyboard("{ArrowDown}");
    expect(document.activeElement).not.toBe(screen.getByRole("link", { name: /Sam/ }));
    await user.keyboard("{End}");
    expect(screen.getByRole("button", { name: "Sign out" })).toHaveFocus();
    await user.keyboard("{ArrowDown}");
    expect(screen.getByRole("link", { name: /Sam/ })).toHaveFocus();
  });

  it("locks a PIN profile without signing out, and offers nothing to lock without a PIN", async () => {
    const user = userEvent.setup();
    const locked = vi.fn();
    window.addEventListener("fetch:profile-locked", locked);
    renderMenu(vi.fn(), vi.fn(), true);
    await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
    await user.click(await screen.findByRole("button", { name: "Lock Sam" }));

    expect(locked).toHaveBeenCalledOnce();
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());
    window.removeEventListener("fetch:profile-locked", locked);
  });

  it("has no lock for a profile without a PIN", async () => {
    const user = userEvent.setup();
    renderMenu();
    await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
    expect(screen.queryByRole("button", { name: /^Lock/ })).not.toBeInTheDocument();
  });

  it("switches profile from the menu, closing it", async () => {
    const user = userEvent.setup();
    const { openSwitcher } = renderMenu();
    await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
    await user.click(screen.getByRole("button", { name: "Switch profile" }));

    expect(openSwitcher).toHaveBeenCalled();
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());
  });

  it("picks a theme without closing, and closes on Escape back to the avatar", async () => {
    const user = userEvent.setup();
    const { chooseTheme } = renderMenu();
    const trigger = screen.getByRole("button", { name: "Profile menu, Sam" });
    await user.click(trigger);
    await user.click(screen.getByRole("radio", { name: "Midnight Cinema" }));
    expect(chooseTheme).toHaveBeenCalledWith("midnight");
    expect(screen.getByRole("dialog", { name: "Profile" })).toBeInTheDocument();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());
    expect(trigger).toHaveFocus();
  });

  // #1095: it leaves as the other overlays do, and is modal while open.
  it("plays its exit before it goes, then hands focus back to the avatar", async () => {
    const user = userEvent.setup();
    renderMenu();
    const trigger = screen.getByRole("button", { name: "Profile menu, Sam" });
    await user.click(trigger);
    const menu = await screen.findByRole("dialog", { name: "Profile" });
    expect(menu).toHaveAttribute("aria-modal", "true");
    expect(menu).toHaveAccessibleDescription("Use the arrow keys to move between items.");

    await user.keyboard("{Escape}");
    // Still there, on its way out.
    expect(menu).toHaveClass("overlay-exit");

    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());
    await waitFor(() => expect(trigger).toHaveFocus());
  });

  it("is modal while open: the page behind it is inert, and given back after", async () => {
    // jsdom lays nothing out, so the Tab cycle itself (useFocusTrap) can't be
    // driven here; the trap's other half, the inert background, can.
    const user = userEvent.setup();
    renderMenu();
    const trigger = screen.getByRole("button", { name: "Profile menu, Sam" });
    await user.click(trigger);
    await waitFor(() => expect(screen.getByRole("link", { name: /Sam/ })).toHaveFocus());
    expect(trigger.closest("[inert]")).not.toBeNull();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());
    expect(trigger.closest("[inert]")).toBeNull();
  });

  // #539: a kids profile is kept out of Settings, and says what it is.
  it("offers a kids profile no way into Settings, and marks it as one", async () => {
    const user = userEvent.setup();
    renderMenu(vi.fn(), vi.fn(), false, true);
    await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));

    expect(screen.getByRole("dialog", { name: "Profile" })).toHaveTextContent("Kids");
    expect(screen.queryByRole("link", { name: "Manage profiles" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Appearance" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Switch profile" })).toBeInTheDocument();
  });

  describe("sign out (#1214)", () => {
    it("asks in place before signing out, focused on Cancel", async () => {
      const { api } = await import("../api");
      const unauthorized = vi.fn();
      window.addEventListener("fetch:unauthorized", unauthorized);
      const user = userEvent.setup();
      renderMenu();
      await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));

      await user.click(await screen.findByRole("button", { name: "Sign out" }));
      expect(api.logout).not.toHaveBeenCalled();
      const question = screen.getByRole("group", { name: "Sign out?" });
      await waitFor(() => expect(within(question).getByRole("button", { name: "Cancel" })).toHaveFocus());

      // The arrow keys reach both buttons, as they do every row.
      await user.keyboard("{ArrowUp}");
      expect(within(question).getByRole("button", { name: "Sign out" })).toHaveFocus();
      await user.keyboard("{Enter}");

      await waitFor(() => expect(unauthorized).toHaveBeenCalled());
      expect(api.logout).toHaveBeenCalled();
      window.removeEventListener("fetch:unauthorized", unauthorized);
    });

    it("backs out of the question on Esc, keeping the menu open, and back to the row", async () => {
      const { api } = await import("../api");
      vi.mocked(api.logout).mockClear();
      const user = userEvent.setup();
      renderMenu();
      await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
      await user.click(await screen.findByRole("button", { name: "Sign out" }));

      await user.keyboard("{Escape}");

      expect(screen.queryByRole("group", { name: "Sign out?" })).not.toBeInTheDocument();
      expect(screen.getByRole("dialog", { name: "Profile" })).toBeInTheDocument();
      await waitFor(() => expect(screen.getByRole("button", { name: "Sign out" })).toHaveFocus());
      expect(api.logout).not.toHaveBeenCalled();
    });
  });

  // #1071: nothing in the rail or the tab bar said you were on /profile.
  describe.each(["header", "rail"] as const)("in the %s", (variant) => {
    it("is the current page on /profile", () => {
      renderMenu(vi.fn(), vi.fn(), false, false, { path: "/profile", variant });
      expect(screen.getByRole("button", { name: "Profile menu, Sam" })).toHaveAttribute("aria-current", "page");
    });

    it("is not current anywhere else", () => {
      renderMenu(vi.fn(), vi.fn(), false, false, { path: "/stats", variant });
      expect(screen.getByRole("button", { name: "Profile menu, Sam" })).not.toHaveAttribute("aria-current");
    });
  });

  // #1075: Back closes the menu rather than leaving the page under it.
  describe("history", () => {
    function Harness() {
      const { pathname } = useLocation();
      const navigate = useNavigate();
      return (
        <>
          <output data-testid="where">{pathname}</output>
          <button type="button" onClick={() => void navigate(-1)}>Browser back</button>
          <ProfileMenu variant="rail" />
        </>
      );
    }
    const renderWithHistory = () =>
      render(
        <MemoryRouter initialEntries={["/", "/stats"]} initialIndex={1}>
          <ProfileContext.Provider
            value={{
              profile: { id: "p1", name: "Sam", hasPin: false, avatarColorHex: "#22c55e" },
              setProfile: vi.fn(),
              patchProfile: vi.fn(),
              setProfileLoadFailed: vi.fn(),
              switcherOpen: false,
              openSwitcher: vi.fn(),
              closeSwitcher: vi.fn(),
            }}
          >
            <ThemeContext.Provider value={{ theme: "fetch", chooseTheme: vi.fn() }}>
              <Harness />
            </ThemeContext.Provider>
          </ProfileContext.Provider>
        </MemoryRouter>
      );
    const where = () => screen.getByTestId("where").textContent;
    const browserBack = () => userEvent.click(screen.getByRole("button", { name: "Browser back", hidden: true }));
    const menuGone = () => waitFor(() => expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument());

    it("closes on Back and stays on the page", async () => {
      const user = userEvent.setup();
      renderWithHistory();
      await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
      await screen.findByRole("dialog", { name: "Profile" });

      await browserBack();

      await menuGone();
      expect(where()).toBe("/stats");
    });

    it("leaves no entry behind when closed with Escape", async () => {
      const user = userEvent.setup();
      renderWithHistory();
      await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
      await screen.findByRole("dialog", { name: "Profile" });
      await user.keyboard("{Escape}");
      await menuGone();

      await browserBack();

      expect(where()).toBe("/");
    });

    it("takes the menu's place with the page a link goes to", async () => {
      const user = userEvent.setup();
      renderWithHistory();
      await user.click(screen.getByRole("button", { name: "Profile menu, Sam" }));
      await user.click(await screen.findByRole("link", { name: /Sam/ }));
      await menuGone();
      expect(where()).toBe("/profile");

      await browserBack();

      expect(where()).toBe("/stats");
      expect(screen.queryByRole("dialog", { name: "Profile" })).not.toBeInTheDocument();
    });
  });
});
