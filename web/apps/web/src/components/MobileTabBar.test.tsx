import { render, screen, waitFor, waitForElementToBeRemoved, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { useEffect, useRef } from "react";
import { MemoryRouter, useLocation, useNavigate } from "react-router";
import { focusWhenUncovered } from "../hooks/useFocusTrap";
import { MORE_NAV_ITEMS, MobileTabBar, PRIMARY_NAV_ITEMS } from "./MobileTabBar";
import { first, present } from "../test/present";

// Closing the sheet plays its exit animation before it leaves the DOM. jsdom
// never fires animationend on its own, so these tests ride useExitAnimation's
// fallback timer — the same one that covers a real browser dropping the
// animation.
const dismissSheet = () => waitForElementToBeRemoved(() => screen.queryByRole("dialog"));
// The sheet is its own chunk, fetched on the first approach to More.
const openedSheet = () => screen.findByRole("dialog", { name: "More destinations" });

const renderBar = (pathname = "/") =>
  render(
    <MemoryRouter initialEntries={[pathname]}>
      <MobileTabBar pathname={pathname} />
    </MemoryRouter>
  );

const tabBar = () => screen.getByRole("navigation", { name: "Mobile navigation" });

describe("MobileTabBar", () => {
  it("shows five labelled slots — Shelf, Discover, Search, Lists and More", () => {
    renderBar();
    const bar = tabBar();
    expect(within(bar).getAllByRole("link").map((link) => link.textContent)).toEqual([
      "Shelf",
      "Discover",
      "Search",
      "Lists",
    ]);
    expect(within(bar).getByRole("button", { name: /more/i })).toBeInTheDocument();
  });

  it("marks Search as a tab like the others", () => {
    renderBar("/search");
    const search = within(tabBar()).getByRole("link", { name: "Search" });
    expect(search).toHaveAttribute("href", "/search");
    expect(search).toHaveAttribute("aria-current", "page");
  });

  it("presses each tab under a finger (#1096)", () => {
    renderBar();
    for (const tab of within(tabBar()).getAllByRole("link")) expect(tab.className).toContain("active:scale-95");
  });

  describe("a tap on the tab you are on", () => {
    const scrollTo = vi.fn();
    const at = (scrollY: number) => {
      vi.stubGlobal("scrollY", scrollY);
      vi.stubGlobal("scrollTo", scrollTo);
      const Where = () => <span data-testid="where">{useLocation().pathname + useLocation().search}</span>;
      render(
        <MemoryRouter initialEntries={["/lists?list=l1"]}>
          <MobileTabBar pathname="/lists" />
          <Where />
        </MemoryRouter>
      );
    };
    afterEach(() => {
      scrollTo.mockClear();
      vi.unstubAllGlobals();
    });

    it("goes back to the top of a scrolled page, and nowhere else", async () => {
      at(700);
      await userEvent.click(within(tabBar()).getByRole("link", { name: "Lists" }));
      expect(scrollTo).toHaveBeenCalledWith({ top: 0, behavior: "smooth" });
      expect(screen.getByTestId("where")).toHaveTextContent("/lists?list=l1");
    });

    it("opens the tab's own root from the top", async () => {
      at(0);
      await userEvent.click(within(tabBar()).getByRole("link", { name: "Lists" }));
      expect(scrollTo).not.toHaveBeenCalled();
      expect(screen.getByTestId("where").textContent).toBe("/lists");
    });

    it("leaves the other tabs navigating from a scrolled page", async () => {
      at(700);
      await userEvent.click(within(tabBar()).getByRole("link", { name: "Discover" }));
      expect(scrollTo).not.toHaveBeenCalled();
      expect(screen.getByTestId("where")).toHaveTextContent("/discover");
    });
  });

  it("still navigates on a tab where the browser has no view transitions (#1096)", async () => {
    const Where = () => <span data-testid="where">{useLocation().pathname}</span>;
    render(
      <MemoryRouter initialEntries={["/"]}>
        <MobileTabBar pathname="/" />
        <Where />
      </MemoryRouter>
    );
    await userEvent.click(within(tabBar()).getByRole("link", { name: "Discover" }));
    expect(screen.getByTestId("where")).toHaveTextContent("/discover");
  });

  it("keeps the labels apart: every tab pads its own slot", () => {
    renderBar();
    for (const tab of within(tabBar()).getAllByRole("link")) expect(tab.className).toContain("px-1");
  });

  it("keeps every destination reachable — the four that moved are behind More", async () => {
    renderBar();
    expect(within(tabBar()).queryByRole("link", { name: /settings/i })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: /more/i }));
    await openedSheet();

    const sheet = screen.getByRole("dialog", { name: "More destinations" });
    for (const item of MORE_NAV_ITEMS) {
      expect(within(sheet).getByRole("link", { name: item.label })).toHaveAttribute("href", item.to);
    }
  });

  it("lets a tab label shrink rather than push the bar past the viewport", () => {
    renderBar();
    const labelled = [
      ...within(tabBar()).getAllByRole("link"),
      within(tabBar()).getByRole("button", { name: /more/i }),
    ];
    expect(labelled).toHaveLength(PRIMARY_NAV_ITEMS.length + 1);
    for (const tab of labelled) {
      expect(tab.className).toContain("min-w-0");
      expect(tab.querySelector("span.truncate")).not.toBeNull();
    }
  });

  it("marks the current primary tab", () => {
    renderBar("/lists/abc");
    expect(within(tabBar()).getByRole("link", { name: /lists/i })).toHaveAttribute("aria-current", "page");
    expect(within(tabBar()).getByRole("link", { name: /shelf/i })).not.toHaveAttribute("aria-current");
  });

  // No marker under the selected tab. There isn't one on the platform: the
  // accent tint on the icon and the label is the selection, and a rule sliding
  // between five slots was a second answer to a question the colour had
  // already answered.
  it("says which tab is current with the accent, not with a marker under it", () => {
    renderBar("/discover");
    const bar = tabBar();
    expect(bar.querySelectorAll('span[aria-hidden="true"]')).toHaveLength(0);
    expect(within(bar).getByRole("link", { name: /discover/i })).toHaveClass("text-accent-text");
    expect(within(bar).getByRole("link", { name: /shelf/i })).toHaveClass("text-ink-dim");
  });

  it("matches the Shelf only on the exact root path", () => {
    renderBar("/search");
    expect(within(tabBar()).getByRole("link", { name: /shelf/i })).not.toHaveAttribute("aria-current");
  });

  it("highlights More while a route behind it is open, and marks that route inside", async () => {
    renderBar("/settings");
    const moreTab = within(tabBar()).getByRole("button", { name: /more/i });
    expect(moreTab).toHaveClass("text-accent-text");

    await userEvent.click(moreTab);
    await openedSheet();

    const sheet = screen.getByRole("dialog", { name: "More destinations" });
    expect(within(sheet).getByRole("link", { name: "Settings" })).toHaveAttribute("aria-current", "page");
  });

  it("opens the sheet with focus on its first item and reports its state to assistive tech", async () => {
    renderBar();
    const moreTab = within(tabBar()).getByRole("button", { name: /more/i });
    expect(moreTab).toHaveAttribute("aria-expanded", "false");

    await userEvent.click(moreTab);
    await openedSheet();

    expect(moreTab).toHaveAttribute("aria-expanded", "true");
    const sheet = screen.getByRole("dialog", { name: "More destinations" });
    expect(within(sheet).getByRole("link", { name: first(MORE_NAV_ITEMS, "More destination").label })).toHaveFocus();
  });

  it("closes on Escape and returns focus to the More tab", async () => {
    renderBar();
    const moreTab = within(tabBar()).getByRole("button", { name: /more/i });
    await userEvent.click(moreTab);
    await openedSheet();

    await userEvent.keyboard("{Escape}");

    await dismissSheet();
    expect(moreTab).toHaveFocus();
  });

  it("closes when the backdrop is tapped", async () => {
    renderBar();
    await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
    await openedSheet();

    await userEvent.click(screen.getByRole("button", { name: "Close menu" }));

    await dismissSheet();
  });

  // The shell's move of focus into the new page on a route change, as App does it.
  function Shell() {
    const { pathname } = useLocation();
    const mainRef = useRef<HTMLElement>(null);
    const previous = useRef(pathname);
    useEffect(() => {
      if (previous.current === pathname) return;
      previous.current = pathname;
      if (mainRef.current) focusWhenUncovered(mainRef.current);
    }, [pathname]);
    return (
      <>
        <main ref={mainRef} tabIndex={-1} aria-label="Main content" />
        <MobileTabBar pathname={pathname} />
      </>
    );
  }

  it("puts focus on the new page, not back on More, after following a row (#1061)", async () => {
    render(
      <MemoryRouter initialEntries={["/"]}>
        <Shell />
      </MemoryRouter>
    );
    await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
    await openedSheet();
    await userEvent.click(screen.getByRole("link", { name: "Settings" }));
    await dismissSheet();

    expect(screen.getByRole("main", { name: "Main content" })).toHaveFocus();
  });

  it("closes when a destination behind More is chosen", async () => {
    renderBar();
    await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
    await openedSheet();

    await userEvent.click(screen.getByRole("link", { name: "Settings" }));

    await dismissSheet();
  });

  // #1075: Back closes the sheet rather than leaving the page under it.
  describe("history", () => {
    function Harness() {
      const { pathname, search } = useLocation();
      const navigate = useNavigate();
      return (
        <>
          <output data-testid="where">{pathname + search}</output>
          <button type="button" onClick={() => void navigate(-1)}>Browser back</button>
          <MobileTabBar pathname={pathname} />
        </>
      );
    }
    const renderWithHistory = () =>
      render(
        <MemoryRouter initialEntries={["/", "/lists"]} initialIndex={1}>
          <Harness />
        </MemoryRouter>
      );
    const where = () => screen.getByTestId("where").textContent;
    const browserBack = () => userEvent.click(screen.getByRole("button", { name: "Browser back", hidden: true }));

    it("closes on Back and stays on the page", async () => {
      renderWithHistory();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();
      expect(screen.getByRole("dialog", { name: "More destinations" })).toBeInTheDocument();

      await browserBack();

      await dismissSheet();
      expect(where()).toBe("/lists");
    });

    it("leaves no entry behind when closed with Escape", async () => {
      renderWithHistory();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();
      await userEvent.keyboard("{Escape}");
      await dismissSheet();

      await browserBack();

      expect(where()).toBe("/");
    });

    it("takes the sheet's place with the page a row goes to, so Back skips the sheet", async () => {
      renderWithHistory();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();
      await userEvent.click(screen.getByRole("link", { name: "Stats" }));
      await dismissSheet();
      expect(where()).toBe("/stats");

      await browserBack();

      expect(where()).toBe("/lists");
      expect(screen.queryByRole("dialog")).not.toBeInTheDocument();
    });
  });

  // The sheet declared aria-modal="true" while trapping nothing, alone among the
  // app's overlays. Tab walked straight out into the page the attribute had just
  // declared inert, and on touch that page scrolled behind it.
  describe("modality", () => {
    it("keeps Tab inside the sheet instead of walking out into the bar behind it", async () => {
      renderBar();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();
      const sheet = screen.getByRole("dialog", { name: "More destinations" });
      const links = within(sheet).getAllByRole("link");

      // From the last item, Tab wraps to the first rather than reaching the nav.
      present(links.at(-1), "last More link").focus();
      await userEvent.tab();

      expect(sheet.contains(document.activeElement)).toBe(true);
    });

    it("takes the page out of the accessibility tree while it is open", async () => {
      renderBar();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();

      expect(tabBar()).toHaveAttribute("inert");
    });

    it("hands the page back when it closes", async () => {
      renderBar();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();

      await userEvent.keyboard("{Escape}");
      await dismissSheet();

      expect(tabBar()).not.toHaveAttribute("inert");
    });

    it("locks background scroll, which is what the page did behind it on touch", async () => {
      renderBar();
      await userEvent.click(within(tabBar()).getByRole("button", { name: /more/i }));
      await openedSheet();

      expect(document.body.style.position).toBe("fixed");

      await userEvent.keyboard("{Escape}");
      await dismissSheet();

      // The sheet unmounts from useExitAnimation's fallback timer, outside act,
      // so React drops the dialog from the DOM at commit but runs the lock's
      // effect cleanup a scheduler tick later. Wait for the release itself
      // rather than assuming it landed with the DOM removal.
      await waitFor(() => expect(document.body.style.position).toBe(""));
    });
  });
});
