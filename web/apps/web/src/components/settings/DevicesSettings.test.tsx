import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ToastProvider } from "../../hooks/useToast";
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

describe("formatPairingCodeInput", () => {
  it.each([
    ["abcd", "ABCD"],
    ["abcde", "ABCD-E"],
    ["ab cd-ef gh", "ABCD-EFGH"],
    ["ABCD-EFGH-IJ", "ABCD-EFGH"],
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
    expect(screen.getByLabelText("Code on the TV")).toBeInTheDocument();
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

    await user.type(screen.getByLabelText("Code on the TV"), "abcdefgh");
    await user.type(screen.getByLabelText(/^Name/i), "Bedroom");
    await user.click(screen.getByRole("button", { name: "Sign in TV" }));

    await waitFor(() => expect(confirmPairing).toHaveBeenCalledWith("ABCD-EFGH", "Bedroom"));
    await waitFor(() => expect(getDevices).toHaveBeenCalledTimes(2));
  });

  it("says when a code is wrong or expired", async () => {
    const user = userEvent.setup();
    confirmPairing.mockRejectedValue(new ApiError("nope", 404));
    await renderDevices();

    await user.type(screen.getByLabelText("Code on the TV"), "ABCDEFGH");
    await user.click(screen.getByRole("button", { name: "Sign in TV" }));

    expect(await screen.findByText(/wrong or has expired/)).toBeInTheDocument();
  });

  it("won't submit half a code, and says why", async () => {
    const user = userEvent.setup();
    await renderDevices();
    await user.type(screen.getByLabelText("Code on the TV"), "ABC{Enter}");
    expect(screen.getByText("The code has 8 characters; this has 3.")).toHaveAttribute("role", "alert");
    expect(screen.getByLabelText("Code on the TV")).toHaveAttribute("aria-invalid", "true");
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

  it("shows each TV's build, its last sync and who is on it", async () => {
    getDevices.mockResolvedValue({
      devices: [
        {
          ...LIVING_ROOM,
          appVersion: "1.4.0",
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

    expect(screen.getByText("Last sync failed 5m ago: Timed out")).toBeInTheDocument();
    expect(screen.getByText("App 1.4.0 · Using Kids · Profiles: Alex, Kids")).toBeInTheDocument();
    expect(screen.getByText("Hasn't synced yet")).toBeInTheDocument();
  });

  it("signs out every TV after confirming", async () => {
    const user = userEvent.setup();
    getDevices.mockResolvedValue({ devices: [LIVING_ROOM, { ...LIVING_ROOM, id: "d2", name: "Bedroom" }] });
    revokeAllDevices.mockResolvedValue({ count: 2 });
    await renderDevices();

    await user.click(screen.getByRole("button", { name: "Sign out all TVs" }));
    expect(revokeAllDevices).not.toHaveBeenCalled();
    expect(screen.getByRole("alertdialog", { name: "Sign out all TVs?" })).toBeInTheDocument();
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Sign out all TVs" }));

    await waitFor(() => expect(revokeAllDevices).toHaveBeenCalled());
    await waitFor(() => expect(screen.queryByRole("list", { name: "Signed-in devices" })).not.toBeInTheDocument());
  });
});
