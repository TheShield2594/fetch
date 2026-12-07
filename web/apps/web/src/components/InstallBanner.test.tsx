import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { InstallBanner } from "./InstallBanner";
import { resetInstallOffer } from "../hooks/useInstallOffer";

type ModeListener = () => void;
const listeners: ModeListener[] = [];

/** Stub matchMedia so that only the given display modes report a match. */
function mockDisplayModes(...modes: string[]) {
  vi.spyOn(window, "matchMedia").mockImplementation(
    (query: string) =>
      ({
        matches: modes.some((mode) => query === `(display-mode: ${mode})`),
        media: query,
        onchange: null,
        addListener() {},
        removeListener() {},
        addEventListener: (_type: string, listener: ModeListener) => listeners.push(listener),
        removeEventListener: (_type: string, listener: ModeListener) => {
          const index = listeners.indexOf(listener);
          if (index >= 0) listeners.splice(index, 1);
        },
        dispatchEvent: () => false,
      }) as unknown as MediaQueryList
  );
}

/** Chrome's install offer, with the two members the banner calls. */
function offerInstall() {
  const event = Object.assign(new Event("beforeinstallprompt", { cancelable: true }), {
    prompt: vi.fn().mockResolvedValue(undefined),
    userChoice: Promise.resolve({ outcome: "accepted", platform: "web" }),
  });
  act(() => {
    window.dispatchEvent(event);
  });
  return event;
}

const setSecureContext = (value: boolean) =>
  Object.defineProperty(window, "isSecureContext", { value, configurable: true });

const banner = () => screen.queryByRole("complementary", { name: "Install Fetch" });

afterEach(() => {
  listeners.length = 0;
  setSecureContext(false);
  localStorage.clear();
  resetInstallOffer();
  vi.restoreAllMocks();
});

describe("InstallBanner", () => {
  it("offers to install once the browser has an offer, and opens the browser's dialog", async () => {
    const user = userEvent.setup();
    mockDisplayModes("browser");
    setSecureContext(true);
    render(<InstallBanner />);
    expect(banner()).not.toBeInTheDocument();

    const event = offerInstall();
    await user.click(screen.getByRole("button", { name: "Install" }));

    expect(event.prompt).toHaveBeenCalled();
  });

  it("hears an offer that fired before it mounted", () => {
    mockDisplayModes("browser");
    setSecureContext(true);
    offerInstall();
    render(<InstallBanner />);
    expect(banner()).toBeInTheDocument();
  });

  it("goes away when an open tab becomes the installed app", async () => {
    mockDisplayModes("browser");
    setSecureContext(true);
    render(<InstallBanner />);
    offerInstall();
    expect(banner()).toBeInTheDocument();

    mockDisplayModes("standalone");
    act(() => {
      for (const listener of [...listeners]) listener();
    });

    // It collapses first, then leaves.
    await waitFor(() => expect(banner()).not.toBeInTheDocument());
  });

  it("never offers from inside the installed app", () => {
    mockDisplayModes("standalone");
    render(<InstallBanner />);
    offerInstall();
    expect(banner()).not.toBeInTheDocument();
  });

  it("says why on an insecure origin rather than rendering nothing", () => {
    mockDisplayModes("browser");
    setSecureContext(false);
    render(<InstallBanner />);
    expect(screen.getByText(/can’t be installed from this address/)).toBeInTheDocument();
    expect(screen.getByText(/https:\/\//)).toBeInTheDocument();
  });

  it("is asked once: dismissed, it stays gone", async () => {
    const user = userEvent.setup();
    mockDisplayModes("browser");
    setSecureContext(true);
    offerInstall();
    const first = render(<InstallBanner />);

    await user.click(screen.getByRole("button", { name: "Dismiss install offer" }));
    await waitFor(() => expect(banner()).not.toBeInTheDocument());

    first.unmount();
    render(<InstallBanner />);
    expect(banner()).not.toBeInTheDocument();
  });

  // #1080: Chrome's offer usually lands after the page has drawn, and the
  // banner arriving in flow pushed the page down ~60px in one frame.
  it("opens by its height when the offer arrives after the page has drawn", () => {
    mockDisplayModes("browser");
    setSecureContext(true);
    const { container } = render(<InstallBanner />);
    const reveal = container.querySelector(".banner-reveal");
    expect(reveal).toHaveAttribute("data-open", "false");

    offerInstall();
    expect(reveal).toHaveAttribute("data-open", "true");
    expect(reveal).not.toHaveAttribute("data-instant");
  });

  it("is drawn open, without a slide, when it can show on the first render", () => {
    mockDisplayModes("browser");
    setSecureContext(false);
    const { container } = render(<InstallBanner />);
    const reveal = container.querySelector(".banner-reveal");
    expect(reveal).toHaveAttribute("data-open", "true");
    expect(reveal).toHaveAttribute("data-instant", "true");
  });

  it("collapses before it leaves when dismissed, and can't be used on the way out", async () => {
    const user = userEvent.setup();
    mockDisplayModes("browser");
    setSecureContext(true);
    offerInstall();
    const { container } = render(<InstallBanner />);
    const reveal = container.querySelector(".banner-reveal");

    await user.click(screen.getByRole("button", { name: "Dismiss install offer" }));
    expect(reveal).toHaveAttribute("data-open", "false");
    expect(banner()?.parentElement).toHaveAttribute("inert");

    // The collapse ends on transitionend; the content goes with it.
    act(() => {
      reveal?.dispatchEvent(Object.assign(new Event("transitionend", { bubbles: true }), { propertyName: "grid-template-rows" }));
    });
    expect(banner()).not.toBeInTheDocument();
  });

  it("keeps quiet when the origin is secure and the browser hasn't offered", () => {
    mockDisplayModes("browser");
    setSecureContext(true);
    render(<InstallBanner />);
    expect(banner()).not.toBeInTheDocument();
  });
});
