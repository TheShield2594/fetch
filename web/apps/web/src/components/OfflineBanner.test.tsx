import { act, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { OfflineBanner } from "./OfflineBanner";

const setOnLine = (value: boolean) => vi.spyOn(navigator, "onLine", "get").mockReturnValue(value);

// jsdom reports an insecure context by default, which is the LAN-IP case rather
// than the https one most of these cases are about.
const setSecureContext = (value: boolean) =>
  Object.defineProperty(window, "isSecureContext", { value, configurable: true });

const fire = (event: "online" | "offline") =>
  act(() => {
    window.dispatchEvent(new Event(event));
  });

afterEach(() => {
  vi.restoreAllMocks();
  setSecureContext(false);
});

describe("OfflineBanner", () => {
  it("says nothing while the device has a connection", () => {
    setOnLine(true);
    render(<OfflineBanner />);

    // The region holds only the closed reveal wrapper: no words to read out.
    expect(screen.getByRole("status")).toHaveTextContent(/^$/);
  });

  // The region outlives the message deliberately. A live region announces what
  // is inserted *into* it, so one that arrives already holding its text — which
  // is what returning null while online produced — announces nothing at all, and
  // the banner explaining that the screen may be stale was silent for exactly
  // the people who cannot see that it appeared.
  it("keeps its live region mounted while online, so the message is an insertion into it", () => {
    setOnLine(true);
    render(<OfflineBanner />);

    expect(screen.getByRole("status")).toBeInTheDocument();
    expect(screen.queryByText(/Offline/)).not.toBeInTheDocument();
  });

  it("explains that the data on screen is cached once the connection drops", () => {
    setSecureContext(true);
    setOnLine(true);
    render(<OfflineBanner />);

    setOnLine(false);
    fire("offline");

    expect(screen.getByRole("status")).toHaveTextContent(/Offline.*showing saved data/);
  });

  it("doesn't promise saved data on an origin that was never allowed a cache", () => {
    // The README's LAN quickstart lands on `http://192.168.x.x:7002`, where the
    // browser refuses to register a service worker at all — so there is no
    // stale-while-revalidate layer and nothing was ever stored to fall back on.
    setSecureContext(false);
    setOnLine(false);
    render(<OfflineBanner />);

    const banner = screen.getByRole("status");
    expect(banner).toHaveTextContent(/nothing is saved for offline use/i);
    expect(banner).not.toHaveTextContent(/showing saved data/i);
  });

  it("clears itself when the connection comes back", () => {
    setOnLine(false);
    render(<OfflineBanner />);
    expect(screen.getByRole("status")).toHaveTextContent(/Offline/);

    setOnLine(true);
    fire("online");

    // The message goes; the region it was announced from stays, ready for the
    // next drop.
    expect(screen.getByRole("status")).toHaveTextContent(/^$/);
  });

  it("renders offline straight away when the app loads without a connection", () => {
    setOnLine(false);
    render(<OfflineBanner />);

    expect(screen.getByRole("status")).toHaveTextContent(/Offline/);
  });

  // #1080: the banner opens by its height rather than pushing the page down
  // in one frame, so the reveal wrapper flips open with the connection.
  it("opens its reveal wrapper when the connection drops, and closes it when it returns", () => {
    setOnLine(true);
    const { container } = render(<OfflineBanner />);
    const reveal = container.querySelector(".banner-reveal");
    expect(reveal).toHaveAttribute("data-open", "false");

    setOnLine(false);
    fire("offline");
    expect(reveal).toHaveAttribute("data-open", "true");
    // It changed after the first paint, so it slides rather than appearing.
    expect(reveal).not.toHaveAttribute("data-instant");

    setOnLine(true);
    fire("online");
    expect(reveal).toHaveAttribute("data-open", "false");
  });

  it("is drawn open, without a slide, when the app loads offline", () => {
    setOnLine(false);
    const { container } = render(<OfflineBanner />);
    const reveal = container.querySelector(".banner-reveal");
    expect(reveal).toHaveAttribute("data-open", "true");
    expect(reveal).toHaveAttribute("data-instant", "true");
  });

  // The sticky that holds the notice under the app bar lives on the region,
  // which is the part that never unmounts — so the offset is present even
  // while the region is empty, and it reads the bar's own height rather than
  // a number of its own (#1058). jsdom cannot compute sticky layout, so the
  // assertion is on the class the layout comes from.
  it("carries the sticky on the live region itself, at the bar's own height", () => {
    setOnLine(true);
    render(<OfflineBanner />);

    expect(screen.getByRole("status")).toHaveClass("sticky", "top-[var(--header-h)]", "z-sticky");
  });
});
