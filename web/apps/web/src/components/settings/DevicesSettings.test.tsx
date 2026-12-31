import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ToastProvider } from "../../hooks/useToast";
import { DEVICE_POLL_MS } from "../../hooks/usePolledDevices";
import type { Device } from "../../api";
import { DevicesSettings, formatPairingCodeInput } from "./DevicesSettings";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getDevices: vi.fn(),
      confirmPairing: vi.fn(),
      revokeDevice: vi.fn(),
      renameDevice: vi.fn(),
      revokeAllDevices: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../../api");
const getDevices = vi.mocked(api.getDevices);
const confirmPairing = vi.mocked(api.confirmPairing);
const revokeDevice = vi.mocked(api.revokeDevice);
const renameDevice = vi.mocked(api.renameDevice);
const revokeAllDevices = vi.mocked(api.revokeAllDevices);

const LIVING_ROOM = { id: "d1", name: "Living room", createdAt: "2026-10-01T00:00:00Z", lastSeenAt: null };

const renderDevices = async () => {
  render(
    <ToastProvider>
      <DevicesSettings />
    </ToastProvider>
  );
  await waitFor(() => expect(screen.queryByText("Loading devices…")).not.toBeInTheDocument());
};

beforeEach(() => {
  vi.clearAllMocks();
  getDevices.mockResolvedValue({ devices: [LIVING_ROOM] });
});

afterEach(() => {
  vi.useRealTimers();
});

describe("formatPairingCodeInput", () => {
  it.each([
    ["abcd", "ABCD"],
    ["abcde", "ABCD-E"],
    ["ab cd-ef gh", "ABCD-EFGH"],
    ["ABCD-EFGH-JK", "ABCD-EFGH-JK"],
    ["abcd efgh jkmn pq", "ABCD-EFGH-JKMN"],
  ])("formats %j as %j", (input, expected) => {
    expect(formatPairingCodeInput(input)).toBe(expected);
  });
});

describe("DevicesSettings", () => {
  it("lists signed-in TVs", async () => {
    await renderDevices();
    const list = screen.getByRole("list", { name: "Signed-in devices" });
    expect(within(list).getByText("Living room")).toBeInTheDocument();
    expect(within(list).getByText(/Not seen since pairing/)).toBeInTheDocument();
  });

  it("offers a retry when the list can't be read, and recovers (#1161)", async () => {
    const user = userEvent.setup();
    getDevices
      .mockRejectedValueOnce(new Error("Network request failed"))
      .mockResolvedValue({ devices: [LIVING_ROOM] });
    render(
      <ToastProvider>
        <DevicesSettings />
      </ToastProvider>
    );

    expect(await screen.findByText("Network request failed")).toBeInTheDocument();
    // The pairing form stays reachable when the list can't be read.
    expect(screen.getByLabelText("Code on the device")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    const list = await screen.findByRole("list", { name: "Signed-in devices" });
    expect(within(list).getByText("Living room")).toBeInTheDocument();
    expect(getDevices).toHaveBeenCalledTimes(2);
  });

  it("renames a TV in place", async () => {
    renameDevice.mockResolvedValue({ device: { ...LIVING_ROOM, name: "Den" } });
    await renderDevices();

    await userEvent.click(screen.getByRole("button", { name: "Rename Living room" }));
    const field = screen.getByLabelText("New name for Living room");
    expect(field).toHaveFocus();
    await userEvent.clear(field);
    await userEvent.type(field, "  Den {Enter}");

    expect(renameDevice).toHaveBeenCalledWith("d1", "Den");
    const list = screen.getByRole("list", { name: "Signed-in devices" });
    expect(await within(list).findByText("Den")).toBeInTheDocument();
    expect(screen.queryByLabelText("New name for Living room")).not.toBeInTheDocument();
  });

  it("keeps the name being typed when a rename fails, and cancels back to the old one", async () => {
    renameDevice.mockRejectedValue(new ApiError("Device not found", 404));
    await renderDevices();

    await userEvent.click(screen.getByRole("button", { name: "Rename Living room" }));
    const field = screen.getByLabelText("New name for Living room");
    await userEvent.clear(field);
    await userEvent.type(field, "Den{Enter}");

    expect(await screen.findByText("Device not found")).toHaveAttribute("role", "alert");
    expect(field).toHaveValue("Den");

    await userEvent.click(screen.getByRole("button", { name: "Cancel renaming" }));
    expect(screen.getByText("Living room")).toBeInTheDocument();
  });

  it("confirms a code typed loosely, then refreshes the list", async () => {
    const user = userEvent.setup();
    confirmPairing.mockResolvedValue({ deviceName: "Bedroom" });
    await renderDevices();

    await user.type(screen.getByLabelText("Code on the device"), "abcdefgh");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.type(screen.getByLabelText(/^Name/i), "Bedroom");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    await waitFor(() => expect(confirmPairing).toHaveBeenCalledWith({ code: "ABCD-EFGH", name: "Bedroom", currentPassword: "my-password" }));
    await waitFor(() => expect(getDevices).toHaveBeenCalledTimes(2));
  });

  // #1044: the pairing is watched settling in. The row gets the live tick in
  // place of "Not seen since pairing", the asking stops once the TV has synced
  // (or the watch's time limit passes), and the row settles back after that.
  it("ticks the new TV through its first minutes, then stops asking", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime });
    confirmPairing.mockResolvedValue({ deviceName: "Bedroom" });
    const bedroom = (over: Partial<Device> = {}): Device => ({
      ...LIVING_ROOM,
      id: "d2",
      name: "Bedroom",
      createdAt: "2026-12-05T00:00:00Z",
      ...over,
    });
    // The mount ask, then the pairing's own ask; the TV checks in on the next
    // one and finishes syncing on the one after.
    getDevices
      .mockResolvedValueOnce({ devices: [LIVING_ROOM] })
      .mockResolvedValueOnce({ devices: [LIVING_ROOM, bedroom()] })
      .mockResolvedValueOnce({
        devices: [LIVING_ROOM, bedroom({ lastSeenAt: new Date().toISOString(), lastSyncOk: null })],
      })
      .mockResolvedValue({
        devices: [
          LIVING_ROOM,
          bedroom({ lastSeenAt: new Date().toISOString(), lastSyncAt: new Date().toISOString(), lastSyncOk: true }),
        ],
      });

    await renderDevices();
    await user.type(screen.getByLabelText("Code on the device"), "abcdefgh");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.type(screen.getByLabelText(/^Name/i), "Bedroom");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    // The pairing's own ask brought the new row in, watching for its tick.
    const row = (await screen.findByText("Bedroom")).closest("li") as HTMLElement;
    expect(within(row).getByText(/Waiting for it to check in/)).toBeInTheDocument();
    expect(within(row).queryByText(/Not seen since pairing/)).not.toBeInTheDocument();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(DEVICE_POLL_MS);
    });
    expect(within(row).getByText(/Seen .*syncing/)).toBeInTheDocument();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(DEVICE_POLL_MS);
    });
    await waitFor(() => expect(within(row).getByText(/Seen and synced/)).toBeInTheDocument());

    // The answer arrived: time passing makes no further asks, and the tick stays.
    expect(getDevices).toHaveBeenCalledTimes(4);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(DEVICE_POLL_MS * 2);
    });
    expect(getDevices).toHaveBeenCalledTimes(4);
    expect(within(row).getByText(/Seen and synced/)).toBeInTheDocument();

    // Past the watch's time limit the row settles back to the usual line.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5 * 60 * 1000);
    });
    expect(within(row).queryByText(/Seen and synced/)).not.toBeInTheDocument();
    expect(within(row).getByText(/Last seen/)).toBeInTheDocument();
  });

  it("says when a code is wrong or expired", async () => {
    const user = userEvent.setup();
    confirmPairing.mockRejectedValue(new ApiError("nope", 404));
    await renderDevices();

    await user.type(screen.getByLabelText("Code on the device"), "ABCDEFGH");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    expect(await screen.findByText(/wrong or has expired/)).toBeInTheDocument();
  });

  it("asks for the last four characters when a code is short of them, and takes them", async () => {
    const user = userEvent.setup();
    confirmPairing.mockRejectedValueOnce(new ApiError("Type all 12 characters the TV or computer shows.", 422, "pairing_check_needed"));
    confirmPairing.mockResolvedValue({ deviceName: "Bedroom", acceptAddress: "https://fetch.example/api" });
    await renderDevices();
    const field = screen.getByLabelText("Code on the device");

    await user.type(field, "ABCDEFGH");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    expect(await screen.findByText(/four more characters/)).toHaveAttribute("role", "alert");
    expect(field).toHaveFocus();
    expect(field).toHaveValue("ABCD-EFGH");
    await user.type(field, "jkmn");
    // Typed on, so it is no old device: the way around isn't offered any more.
    expect(screen.queryByRole("button", { name: "It shows only these eight" })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Sign in device" }));

    await waitFor(() => expect(confirmPairing).toHaveBeenLastCalledWith({ code: "ABCD-EFGH-JKMN", name: undefined, currentPassword: "my-password" }));
    // Not signed in yet: the device asks first, and the page says what it should show.
    expect(await screen.findByText("One more step on Bedroom")).toBeInTheDocument();
    expect(screen.getByText("https://fetch.example/api")).toBeInTheDocument();
  });

  it("lets a device from before the last four in only when told it shows no more", async () => {
    const user = userEvent.setup();
    confirmPairing.mockRejectedValueOnce(new ApiError("Type all 12 characters the TV or computer shows.", 422, "pairing_check_needed"));
    confirmPairing.mockResolvedValue({ deviceName: "Old TV" });
    await renderDevices();

    await user.type(screen.getByLabelText("Code on the device"), "ABCDEFGH");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: "Sign in device" }));
    await user.click(await screen.findByRole("button", { name: "It shows only these eight" }));

    await waitFor(() => expect(confirmPairing).toHaveBeenLastCalledWith({ code: "ABCD-EFGH", name: undefined, currentPassword: "my-password", shortCode: true }));
    expect(screen.queryByText(/One more step/)).not.toBeInTheDocument();
  });

  it("asks for the account's password, and says so at that field when it's missing or wrong", async () => {
    const user = userEvent.setup();
    confirmPairing.mockRejectedValueOnce(new ApiError("Incorrect password", 401, "password_incorrect"));
    confirmPairing.mockResolvedValue({ deviceName: "Bedroom" });
    await renderDevices();
    const password = screen.getByLabelText("Your password");
    const code = screen.getByLabelText("Code on the device");

    await user.type(code, "ABCDEFGH{Enter}");
    expect(screen.getByText("Type your password.")).toHaveAttribute("role", "alert");
    expect(password).toHaveFocus();
    expect(password).toHaveAccessibleDescription("Type your password.");
    expect(code).not.toHaveAttribute("aria-invalid");
    expect(confirmPairing).not.toHaveBeenCalled();

    await user.type(password, "guess{Enter}");
    expect(await screen.findByText("That password is incorrect.")).toHaveAttribute("role", "alert");
    // The code is still good, so it stays.
    expect(code).toHaveValue("ABCD-EFGH");

    await user.clear(password);
    await user.type(password, "my-password{Enter}");
    await waitFor(() => expect(code).toHaveValue(""));
    expect(password).toHaveValue("");
  });

  it("won't submit half a code, and says why", async () => {
    const user = userEvent.setup();
    await renderDevices();
    await user.type(screen.getByLabelText("Code on the device"), "ABC{Enter}");
    expect(screen.getByText("The code has 12 characters (8 on some devices); this has 3.")).toHaveAttribute("role", "alert");
    expect(screen.getByLabelText("Code on the device")).toHaveAttribute("aria-invalid", "true");
    expect(confirmPairing).not.toHaveBeenCalled();
  });

  it("revokes a TV after confirming", async () => {
    const user = userEvent.setup();
    revokeDevice.mockResolvedValue(undefined as never);
    await renderDevices();

    await user.click(screen.getByRole("button", { name: "Revoke Living room" }));
    expect(revokeDevice).not.toHaveBeenCalled();
    await user.click(screen.getByRole("button", { name: "Sign out" }));

    await waitFor(() => expect(revokeDevice).toHaveBeenCalledWith("d1"));
    await waitFor(() => expect(screen.queryByRole("list", { name: "Signed-in devices" })).not.toBeInTheDocument());
  });

  // #1050: the row shows everything the old Synced data screen showed — build
  // with flavour, the sync error on its own line, and the too-old warning.
  it("shows each TV's build, its last sync, who is on it, and flags one too old to sync", async () => {
    getDevices.mockResolvedValue({
      minTvApp: "1.9.0",
      devices: [
        {
          ...LIVING_ROOM,
          appVersion: "1.4.0",
          flavor: "playstore",
          appTooOld: true,
          lastSyncAt: new Date(Date.now() - 5 * 60_000).toISOString(),
          lastSyncOk: false,
          lastSyncError: "Timed out",
          currentProfile: { id: "p2", name: "Kids" },
          profiles: [
            { id: "p1", name: "Alex", slot: 1 },
            { id: "p2", name: "Kids", slot: 2 },
          ],
        },
        { id: "d2", name: "Bedroom", createdAt: "2026-10-01T00:00:00Z", lastSeenAt: null, lastSyncOk: null },
      ],
    });
    await renderDevices();

    expect(screen.getByText("Last sync failed 5m ago")).toBeInTheDocument();
    expect(screen.getByText("Timed out")).toBeInTheDocument();
    expect(screen.getByText("v1.4.0 · Play Store · Using Kids · Profiles: Alex, Kids")).toBeInTheDocument();
    expect(
      screen.getByText("Update Fetch on this TV to 1.9.0 or newer: this server no longer syncs with its version.")
    ).toBeInTheDocument();
    expect(screen.getByText("Hasn't synced yet")).toBeInTheDocument();
  });

  // #1043: the desktop app is a computer, not a TV.
  it("shows a desktop as a computer, with its flavour said for people and its own update line", async () => {
    getDevices.mockResolvedValue({
      devices: [{ ...LIVING_ROOM, name: "Study", appVersion: "2.0.0", flavor: "desktop", appTooOld: true }],
      minTvApp: "2.1.0",
    });
    await renderDevices();
    expect(screen.getByText("v2.0.0 · Desktop")).toBeInTheDocument();
    expect(screen.queryByText(/· desktop/)).not.toBeInTheDocument();
    expect(screen.getByText(/Update Fetch on this computer to 2\.1\.0 or newer/)).toBeInTheDocument();
    const row = screen.getByText("Study").closest("li")!;
    expect(row.querySelector("svg.lucide-monitor")).not.toBeNull();
    expect(row.querySelector("svg.lucide-tv")).toBeNull();
  });

  it("gives the TV and the desktop app's pairing menus", async () => {
    getDevices.mockResolvedValue({ devices: [] });
    await renderDevices();
    expect(screen.getByText("Settings → Account → Fetch website")).toBeInTheDocument();
    expect(screen.getByText("Settings › Account")).toBeInTheDocument();
    expect(screen.getByText("Pair with a Fetch website")).toBeInTheDocument();
  });

  it("signs out every TV after confirming", async () => {
    const user = userEvent.setup();
    getDevices.mockResolvedValue({ devices: [LIVING_ROOM, { ...LIVING_ROOM, id: "d2", name: "Bedroom" }] });
    revokeAllDevices.mockResolvedValue({ count: 2 });
    await renderDevices();

    await user.click(screen.getByRole("button", { name: "Sign out all devices" }));
    expect(revokeAllDevices).not.toHaveBeenCalled();
    expect(screen.getByRole("alertdialog", { name: "Sign out all devices?" })).toBeInTheDocument();
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Sign out all devices" }));

    await waitFor(() => expect(revokeAllDevices).toHaveBeenCalled());
    await waitFor(() => expect(screen.queryByRole("list", { name: "Signed-in devices" })).not.toBeInTheDocument());
  });
});
