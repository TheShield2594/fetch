import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { PushSettings } from "./PushSettings";

const pushApi = vi.hoisted(() => ({ pushSubscribe: vi.fn(), pushStatus: vi.fn(), pushTest: vi.fn() }));
vi.mock("../../api", () => ({ api: pushApi }));

// jsdom has neither, which is also the state a browser reports on an insecure
// origin — so the two cases are told apart by `isSecureContext` alone.
const setSecureContext = (value: boolean) =>
  Object.defineProperty(window, "isSecureContext", { value, configurable: true });

const setUserAgent = (value: string) =>
  Object.defineProperty(navigator, "userAgent", { value, configurable: true });

const IPHONE_UA =
  "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1";

/** Everything `isPushSupported()` looks for, plus a stubbed permission state. */
function installPushApis(permission: NotificationPermission, subscription: PushSubscription | null = null) {
  Object.defineProperty(navigator, "serviceWorker", {
    configurable: true,
    value: { ready: Promise.resolve({ pushManager: { getSubscription: async () => subscription } }) },
  });
  vi.stubGlobal("PushManager", class {});
  vi.stubGlobal("Notification", { permission, requestPermission: vi.fn() });
}

afterEach(() => {
  setSecureContext(false);
  setUserAgent("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) jsdom/27");
  Reflect.deleteProperty(navigator, "serviceWorker");
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe("PushSettings when push is unavailable", () => {
  it("names the origin, not the browser, on a plain-http install", () => {
    // `http://192.168.x.x:7002` — the address the README's LAN quickstart hands
    // out. `navigator.serviceWorker` is undefined there however current the
    // browser is, and the old copy sent people off to try a different one.
    setSecureContext(false);

    render(<PushSettings />);

    expect(screen.getByText(/https:\/\//)).toBeInTheDocument();
    expect(screen.getByText(/nothing to do with your browser/i)).toBeInTheDocument();
    expect(screen.queryByText(/aren't supported in this browser/i)).not.toBeInTheDocument();
  });

  it("sends an iPhone in a Safari tab to Add to Home Screen", () => {
    // Web Push exists on iOS 16.4+, but only for home-screen apps: in a tab the
    // APIs are simply absent, so the old copy told the one person whose browser
    // *does* support push that their browser doesn't.
    setSecureContext(true);
    setUserAgent(IPHONE_UA);

    render(<PushSettings />);

    expect(screen.getByText(/Add to Home Screen/)).toBeInTheDocument();
    expect(screen.queryByText(/aren't supported in this browser/i)).not.toBeInTheDocument();
  });

  it("blames the origin ahead of the platform on a plain-http iPhone", () => {
    // Adding to the Home Screen wouldn't help: over http there's no service
    // worker there either.
    setSecureContext(false);
    setUserAgent(IPHONE_UA);

    render(<PushSettings />);

    expect(screen.getByText(/nothing to do with your browser/i)).toBeInTheDocument();
    expect(screen.queryByText(/Add to Home Screen/)).not.toBeInTheDocument();
  });

  it("does not send an installed iOS app to Add to Home Screen", () => {
    setSecureContext(true);
    setUserAgent(IPHONE_UA);
    Object.defineProperty(navigator, "standalone", { value: true, configurable: true });

    try {
      render(<PushSettings />);

      expect(screen.queryByText(/Add to Home Screen/)).not.toBeInTheDocument();
      expect(screen.getByText(/aren't supported in this browser/i)).toBeInTheDocument();
    } finally {
      Reflect.deleteProperty(navigator, "standalone");
    }
  });

  it("still blames the browser when the origin is fine and the APIs are missing", () => {
    setSecureContext(true);

    render(<PushSettings />);

    expect(screen.getByText(/aren't supported in this browser/i)).toBeInTheDocument();
  });
});

describe("PushSettings when notifications are blocked", () => {
  it("explains the block instead of offering a button that can't ask", async () => {
    // `Notification.requestPermission()` resolves instantly, with no browser UI,
    // once permission is denied — so the button looked like it did nothing.
    setSecureContext(true);
    installPushApis("denied");

    render(<PushSettings />);

    expect(await screen.findByText(/blocking notifications for this site/i)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Enable Notifications/i })).not.toBeInTheDocument();
    expect(screen.getByText("Blocked")).toBeInTheDocument();
  });

  it("offers the button as usual when permission has not been asked for yet", async () => {
    setSecureContext(true);
    installPushApis("default");

    render(<PushSettings />);

    expect(await screen.findByRole("button", { name: /Enable Notifications/i })).toBeInTheDocument();
    expect(screen.queryByText(/blocking notifications for this site/i)).not.toBeInTheDocument();
  });
});

describe("PushSettings and the profile this browser's alerts go to (#1152)", () => {
  const ENDPOINT = "https://fcm.googleapis.com/fcm/send/abc";
  const subscription = {
    endpoint: ENDPOINT,
    toJSON: () => ({ endpoint: ENDPOINT, keys: { p256dh: "p", auth: "a" } }),
  } as unknown as PushSubscription;

  it("asks whose they are on opening, and moves nothing", async () => {
    setSecureContext(true);
    installPushApis("granted", subscription);
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: false, profileName: "Sam" });

    render(<PushSettings />);

    expect(await screen.findByText(/This browser's alerts go to Sam\./)).toBeInTheDocument();
    expect(screen.getByText("Another profile")).toBeInTheDocument();
    expect(pushApi.pushStatus).toHaveBeenCalledWith(ENDPOINT);
    expect(pushApi.pushSubscribe).not.toHaveBeenCalled();
  });

  it("moves them here only when asked to", async () => {
    setSecureContext(true);
    installPushApis("granted", subscription);
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: false, profileName: "Sam" });
    pushApi.pushSubscribe.mockResolvedValue({ subscribed: true });

    render(<PushSettings />);
    await userEvent.click(await screen.findByRole("button", { name: /Send them to this profile instead/ }));

    expect(pushApi.pushSubscribe).toHaveBeenCalledWith({ endpoint: ENDPOINT, keys: { p256dh: "p", auth: "a" } });
    expect(await screen.findByText("Enabled")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Disable Notifications/ })).toBeInTheDocument();
  });

  it("shows them as on when they already go to this profile", async () => {
    setSecureContext(true);
    installPushApis("granted", subscription);
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: true, profileName: "Alex" });

    render(<PushSettings />);

    expect(await screen.findByText("Enabled")).toBeInTheDocument();
    expect(pushApi.pushSubscribe).not.toHaveBeenCalled();
  });
});

describe("PushSettings test notification", () => {
  const ENDPOINT = "https://fcm.googleapis.com/fcm/send/abc";
  const makeSubscription = () =>
    ({
      endpoint: ENDPOINT,
      unsubscribe: vi.fn().mockResolvedValue(true),
      toJSON: () => ({ endpoint: ENDPOINT, keys: { p256dh: "p", auth: "a" } }),
    }) as unknown as PushSubscription;

  it("offers no test while this browser's alerts go to another profile", async () => {
    setSecureContext(true);
    installPushApis("granted", makeSubscription());
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: false, profileName: "Sam" });

    render(<PushSettings />);

    expect(await screen.findByText("Another profile")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Send a test notification/ })).not.toBeInTheDocument();
  });

  it("sends a test to this browser's endpoint and says so", async () => {
    setSecureContext(true);
    installPushApis("granted", makeSubscription());
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: true, profileName: "Alex" });
    pushApi.pushTest.mockResolvedValue({ sent: true });

    render(<PushSettings />);
    await userEvent.click(await screen.findByRole("button", { name: /Send a test notification/ }));

    expect(pushApi.pushTest).toHaveBeenCalledWith(ENDPOINT);
    expect(await screen.findByText(/Sent\. It should appear/)).toBeInTheDocument();
  });

  it("tells you to turn push on again when the subscription had expired", async () => {
    setSecureContext(true);
    const subscription = makeSubscription();
    installPushApis("granted", subscription);
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: true, profileName: "Alex" });
    pushApi.pushTest.mockResolvedValue({ sent: false, expired: true });

    render(<PushSettings />);
    await userEvent.click(await screen.findByRole("button", { name: /Send a test notification/ }));

    expect(await screen.findByText(/Turn notifications on again/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /Enable Notifications/ })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /Send a test notification/ })).not.toBeInTheDocument();
    expect(subscription.unsubscribe).toHaveBeenCalled();
  });

  it("shows the error when the send fails", async () => {
    setSecureContext(true);
    installPushApis("granted", makeSubscription());
    pushApi.pushStatus.mockResolvedValue({ registered: true, thisProfile: true, profileName: "Alex" });
    pushApi.pushTest.mockRejectedValue(new Error("The push service didn't accept the notification."));

    render(<PushSettings />);
    await userEvent.click(await screen.findByRole("button", { name: /Send a test notification/ }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/push service didn't accept/);
  });
});
