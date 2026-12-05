import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter, Route, Routes, useLocation } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import type { Device } from "../api";
import { DEVICE_POLL_MS, deviceCheckIn, deviceKind } from "../hooks/usePolledDevices";
import { TvSetupPage, setupStepFrom } from "./TvSetupPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { getDevices: vi.fn(), confirmPairing: vi.fn() } };
});

// Each panel has its own suite; this one is about the steps around them.
vi.mock("../components/tv/TvAddonsSettings", () => ({ TvAddonsSettings: () => <p>tv addons body</p> }));
vi.mock("../components/settings/MediaServersSettings", () => ({ MediaServersSettings: () => <p>media servers body</p> }));
vi.mock("../components/tv/ProviderKeysSettings", () => ({ ProviderKeysSettings: () => <p>provider keys body</p> }));
vi.mock("../components/tv/TvSettingsForm", () => ({
  TvSettingsForm: ({ section }: { section?: string }) => <p>tv settings body: {section}</p>,
}));
vi.mock("../components/tv/HomeRowsPreview", () => ({ HomeRowsPreview: () => <p>home rows preview body</p> }));

const { api } = await import("../api");
const getDevices = vi.mocked(api.getDevices);

const device = (over: Partial<Device> = {}): Device => ({
  id: "d1",
  name: "Living room",
  createdAt: "2026-12-01T10:00:00Z",
  lastSeenAt: null,
  appVersion: null,
  flavor: null,
  lastSyncAt: null,
  lastSyncOk: null,
  lastSyncError: null,
  ...over,
});

function Where() {
  const location = useLocation();
  return <output aria-label="location">{location.pathname + location.search}</output>;
}

const renderAt = (url = "/tv/setup") =>
  render(
    <MemoryRouter initialEntries={[url]}>
      <ToastProvider>
        <Routes>
          <Route path="/tv/setup" element={<TvSetupPage />} />
          <Route path="/tv" element={<p>tv hub</p>} />
        </Routes>
        <Where />
      </ToastProvider>
    </MemoryRouter>
  );

const stepHeading = () => screen.getByRole("heading", { level: 2 });

describe("TvSetupPage", () => {
  beforeEach(() => {
    getDevices.mockReset();
    getDevices.mockResolvedValue({ devices: [] });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it("starts on Pair, with the four steps the device's own first run has", async () => {
    renderAt();

    expect(stepHeading()).toHaveTextContent("Pair your TV or computer");
    expect(screen.getByText("Step 1 of 4")).toBeInTheDocument();
    const steps = within(screen.getByRole("navigation", { name: "Setup steps" })).getAllByRole("link");
    expect(steps.map((link) => link.textContent)).toEqual(["Pair", "Sources", "Metadata", "Experience"]);
    expect(steps[0]).toHaveAttribute("aria-current", "step");
    expect(screen.getByLabelText("Code on the TV")).toBeInTheDocument();
    expect(await screen.findByText(/None yet/)).toBeInTheDocument();
  });

  it("opens the step its address names", () => {
    renderAt("/tv/setup?step=sources");

    expect(stepHeading()).toHaveTextContent("Sources");
    expect(screen.getByText("Step 2 of 4")).toBeInTheDocument();
    expect(screen.getByText("tv addons body")).toBeInTheDocument();
    expect(screen.getByText("media servers body")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Sources" })).toHaveAttribute("aria-current", "step");
    // Not on Pair, so nothing polls for devices.
    expect(getDevices).not.toHaveBeenCalled();
  });

  it("falls back to the first step for an address it doesn't know", () => {
    expect(setupStepFrom("nonsense")).toBe("pair");
    expect(setupStepFrom(null)).toBe("pair");
    expect(setupStepFrom("experience")).toBe("experience");
  });

  it("goes forward and back, keeping each step in the address and moving focus to its heading", async () => {
    const user = userEvent.setup();
    renderAt("/tv/setup?step=sources");

    await user.click(screen.getByRole("button", { name: /Next/ }));
    expect(stepHeading()).toHaveTextContent("Metadata and accounts");
    expect(stepHeading()).toHaveFocus();
    expect(screen.getByLabelText("location")).toHaveTextContent("/tv/setup?step=metadata");
    expect(screen.getByText("provider keys body")).toBeInTheDocument();
    // Says which sign-ins stay on the device.
    expect(screen.getByText("Trakt and Simkl")).toBeInTheDocument();
    expect(screen.getByText("Debrid services")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /^Sources/ })).toHaveTextContent("(done)");

    await user.click(screen.getByRole("button", { name: /Back/ }));
    expect(stepHeading()).toHaveTextContent("Sources");
    expect(stepHeading()).toHaveFocus();
    expect(screen.getByLabelText("location")).toHaveTextContent("/tv/setup?step=sources");
  });

  // #1041: the website's media servers are watched-state connections; the
  // device's own sign-in is a separate thing it does on itself.
  it("says on the Sources step that its media servers are the website's, and where the device's own live", () => {
    renderAt("/tv/setup?step=sources");

    expect(screen.getByText(/these are the website's connections/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Sign in on the device" })).toHaveAttribute(
      "href",
      "/tv/setup?step=metadata"
    );
  });

  it("lists media servers among the sign-ins kept on the device", () => {
    renderAt("/tv/setup?step=metadata");

    expect(screen.getByText("Media servers")).toBeInTheDocument();
    expect(screen.getByText("Settings → Sources → Media servers on the device")).toBeInTheDocument();
    expect(screen.getByText(/The device browses and plays from its own server sign-in/)).toBeInTheDocument();
  });

  it("skips a step, marking it skipped, and finishes on the TV page", async () => {
    const user = userEvent.setup();
    renderAt("/tv/setup?step=metadata");

    await user.click(screen.getByRole("button", { name: "Skip this step" }));
    expect(stepHeading()).toHaveTextContent("Experience and look");
    expect(screen.getByRole("link", { name: /Metadata/ })).toHaveTextContent("(skipped)");
    expect(screen.getByText("tv settings body: appearance")).toBeInTheDocument();
    expect(screen.getByText("home rows preview body")).toBeInTheDocument();
    // The last step has no next one: skipping or finishing leaves for the TV page.
    expect(screen.queryByRole("button", { name: "Skip this step" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /Finish/ }));
    expect(screen.getByText("tv hub")).toBeInTheDocument();
  });

  it("ticks a device once it has checked in and synced, with what kind it is", async () => {
    getDevices.mockResolvedValue({
      devices: [
        device({ id: "d1", name: "Living room", flavor: "full", appVersion: "1.9.7", lastSeenAt: new Date().toISOString(), lastSyncOk: true, lastSyncAt: new Date().toISOString() }),
        device({ id: "d2", name: "Study", flavor: "desktop", lastSeenAt: new Date().toISOString() }),
        device({ id: "d3", name: "Bedroom" }),
      ],
    });
    renderAt("/tv/setup?step=pair");

    const list = await screen.findByRole("list", { name: "Paired devices" });
    const [living, study, bedroom] = within(list).getAllByRole("listitem");
    expect(living).toHaveTextContent("Seen and synced");
    expect(living).toHaveTextContent("TV · App 1.9.7");
    expect(study).toHaveTextContent("Computer");
    expect(study).toHaveTextContent(/Seen .*syncing/);
    expect(study).not.toHaveTextContent("Seen and synced");
    expect(bedroom).toHaveTextContent("TV or computer");
    expect(bedroom).toHaveTextContent("Waiting for it to check in");
  });

  it("asks again every few seconds while on Pair, so the tick appears without a reload", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    getDevices
      .mockResolvedValueOnce({ devices: [device()] })
      .mockResolvedValue({ devices: [device({ flavor: "full", lastSeenAt: new Date().toISOString(), lastSyncOk: true })] });
    renderAt();

    expect(await screen.findByText(/Waiting for it to check in/)).toBeInTheDocument();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(DEVICE_POLL_MS);
    });
    await waitFor(() => expect(screen.getByText(/Seen and synced/)).toBeInTheDocument());
    expect(getDevices).toHaveBeenCalledTimes(2);
  });

  it("reads a device's kind and check-in from what it reported", () => {
    expect(deviceKind({ flavor: "desktop" })).toBe("computer");
    expect(deviceKind({ flavor: "playstore" })).toBe("tv");
    expect(deviceKind({ flavor: null })).toBeNull();
    expect(deviceCheckIn({ lastSeenAt: null, lastSyncOk: null })).toBe("waiting");
    expect(deviceCheckIn({ lastSeenAt: "2026-12-01T10:00:00Z", lastSyncOk: null })).toBe("seen");
    expect(deviceCheckIn({ lastSeenAt: "2026-12-01T10:00:00Z", lastSyncOk: true })).toBe("synced");
    expect(deviceCheckIn({ lastSeenAt: "2026-12-01T10:00:00Z", lastSyncOk: false })).toBe("failed");
  });
});
