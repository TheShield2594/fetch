import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { InvitesSettings } from "./InvitesSettings";
import { newPasswordProblem } from "../PasswordField";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      createInvite: vi.fn(),
      getInvites: vi.fn(),
      getAccounts: vi.fn(),
      revokeInvite: vi.fn(),
      deleteAccount: vi.fn(),
      setMemberPassword: vi.fn(),
      makeAdmin: vi.fn(),
      removeMemberTotp: vi.fn(),
    },
  };
});

const refresh = vi.hoisted(() => vi.fn());
const me = vi.hoisted(() => ({
  account: { id: "a1", username: "owner", isAdmin: true } as { id: string; username: string; isAdmin: boolean; totpEnabled?: boolean },
}));
vi.mock("../../hooks/useAccount", () => ({
  useAccount: () => ({ account: me.account, isAdmin: me.account.isAdmin, refresh }),
}));

const { api, ApiError } = await import("../../api");

const FUTURE = new Date(Date.now() + 3 * 24 * 60 * 60 * 1000).toISOString();

beforeEach(() => {
  vi.clearAllMocks();
  me.account = { id: "a1", username: "owner", isAdmin: true };
  vi.mocked(api.getInvites).mockResolvedValue({
    invites: [{ id: "i9", createdAt: "2026-11-01T00:00:00Z", expiresAt: FUTURE, usedAt: null, usedBy: null }],
  });
  vi.mocked(api.getAccounts).mockResolvedValue({
    accounts: [
      { id: "a1", username: "owner", isAdmin: true, createdAt: "2026-10-01T00:00:00Z", profileCount: 2 },
      { id: "a2", username: "friend", isAdmin: false, createdAt: "2026-10-02T00:00:00Z", profileCount: 1 },
    ],
  });
  vi.mocked(api.createInvite).mockResolvedValue({
    invite: { id: "i1", code: "the-code", expiresAt: "2026-11-02T00:00:00Z" },
    url: "https://watchfetch.tv/invite/the-code",
  });
  vi.mocked(api.deleteAccount).mockResolvedValue(undefined);
  vi.mocked(api.revokeInvite).mockResolvedValue(undefined);
  vi.mocked(api.setMemberPassword).mockResolvedValue(undefined);
  vi.mocked(api.makeAdmin).mockResolvedValue(undefined);
  vi.mocked(api.removeMemberTotp).mockResolvedValue(undefined);
});

describe("InvitesSettings", () => {
  it("shows a new invite's link, once, ready to copy, for the chosen number of days", async () => {
    const user = userEvent.setup();
    render(<InvitesSettings />);

    await user.selectOptions(screen.getByLabelText("Invite link works for"), "14");
    await user.click(screen.getByRole("button", { name: /create invite link/i }));

    expect(await screen.findByLabelText("Invite link")).toHaveValue("https://watchfetch.tv/invite/the-code");
    expect(api.createInvite).toHaveBeenCalledWith(14);
  });

  it("revokes an invite only after confirming", async () => {
    const user = userEvent.setup();
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Revoke invite" }));
    expect(api.revokeInvite).not.toHaveBeenCalled();
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Revoke invite" }));

    await waitFor(() => expect(api.revokeInvite).toHaveBeenCalledWith("i9"));
  });

  it("clears used and expired invites after confirming, leaving open ones (#1172)", async () => {
    const user = userEvent.setup();
    const PAST = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    vi.mocked(api.getInvites).mockResolvedValue({
      invites: [
        { id: "i9", createdAt: "2026-11-01T00:00:00Z", expiresAt: FUTURE, usedAt: null, usedBy: null },
        { id: "used", createdAt: "2026-11-01T00:00:00Z", expiresAt: FUTURE, usedAt: "2026-11-02T00:00:00Z", usedBy: "a2" },
        { id: "old", createdAt: "2026-10-01T00:00:00Z", expiresAt: PAST, usedAt: null, usedBy: null },
      ],
    });
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Clear used and expired" }));
    expect(api.revokeInvite).not.toHaveBeenCalled();
    const review = screen.getByRole("alertdialog", { name: "Clear used and expired invites?" });
    expect(review).toHaveTextContent("Clear 2 used and expired invites");
    await user.click(within(review).getByRole("button", { name: "Clear" }));

    await waitFor(() => expect(api.revokeInvite).toHaveBeenCalledTimes(2));
    expect(api.revokeInvite).toHaveBeenCalledWith("used");
    expect(api.revokeInvite).toHaveBeenCalledWith("old");
    expect(api.revokeInvite).not.toHaveBeenCalledWith("i9");
  });

  it("offers no clean-up when every invite is still open (#1172)", async () => {
    render(<InvitesSettings />);
    await screen.findByRole("button", { name: "Revoke invite" });
    expect(screen.queryByRole("button", { name: "Clear used and expired" })).not.toBeInTheDocument();
  });

  it("doesn't say only the admin sets up the AI provider (#1172)", async () => {
    render(<InvitesSettings />);
    expect(await screen.findByText(/Each person sets up their own AI provider/)).toBeInTheDocument();
    expect(screen.queryByText(/the AI provider\)/)).not.toBeInTheDocument();
  });

  it("removes an account after an inline review, never the admin", async () => {
    const user = userEvent.setup();
    render(<InvitesSettings />);

    expect(await screen.findByText("friend")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Remove owner" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Remove friend" }));
    expect(screen.getByRole("alertdialog", { name: "Remove friend?" })).toHaveTextContent(/1 profile/);
    expect(api.deleteAccount).not.toHaveBeenCalled();
    const confirm = screen.getByRole("button", { name: "Remove account" });
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText("Your password"), "owner-password");
    await user.click(confirm);

    await waitFor(() => expect(api.deleteAccount).toHaveBeenCalledWith("a2", { adminPassword: "owner-password" }));
  });

  it("sets a temporary password, checking the length first", async () => {
    const user = userEvent.setup();
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Set a temporary password for friend" }));
    await user.type(screen.getByLabelText("Temporary password"), "short");
    await user.type(screen.getByLabelText("Your password"), "owner-password");
    await user.click(screen.getByRole("button", { name: "Set temporary password" }));
    expect(api.setMemberPassword).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText("Temporary password"), "-but-longer");
    await user.click(screen.getByRole("button", { name: "Set temporary password" }));

    await waitFor(() => expect(api.setMemberPassword).toHaveBeenCalledWith("a2", "short-but-longer", { adminPassword: "owner-password" }));
    expect(await screen.findByRole("status")).toHaveTextContent(/pass it on/i);
  });

  it("generates a temporary password instead of asking for one by hand", async () => {
    const user = userEvent.setup();
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Set a temporary password for friend" }));
    await user.click(screen.getByRole("button", { name: "Generate" }));

    const field = screen.getByLabelText("Temporary password") as HTMLInputElement;
    const value = field.value;
    expect(value).toHaveLength(16);
    // No characters that read as another at a glance or over the phone, and
    // long enough that the field accepts it without the length complaint.
    expect(value).toMatch(/^[A-HJ-NP-Za-kmnp-z2-9]+$/);
    expect(newPasswordProblem(value)).toBeNull();
    expect(screen.getByRole("button", { name: "Copy temporary password" })).toBeInTheDocument();

    // It goes straight into the save, without typing anything by hand.
    await user.type(screen.getByLabelText("Your password"), "owner-password");
    await user.click(screen.getByRole("button", { name: "Set temporary password" }));
    await waitFor(() => expect(api.setMemberPassword).toHaveBeenCalledWith("a2", value, { adminPassword: "owner-password" }));
  });

  it("hands admin on with the admin's password, and says when it's wrong", async () => {
    const user = userEvent.setup();
    vi.mocked(api.makeAdmin).mockRejectedValueOnce(new ApiError("Incorrect password", 401));
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Make friend the admin" }));
    const review = screen.getByRole("alertdialog", { name: "Make friend the admin?" });
    expect(within(review).getByRole("button", { name: "Make admin" })).toBeDisabled();
    await user.type(within(review).getByLabelText("Your password"), "wrong-password");
    await user.click(within(review).getByRole("button", { name: "Make admin" }));
    expect(await within(review).findByRole("alert")).toHaveTextContent("Your password is incorrect.");
    expect(refresh).not.toHaveBeenCalled();

    await user.click(within(review).getByRole("button", { name: "Make admin" }));
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(api.makeAdmin).toHaveBeenLastCalledWith("a2", { adminPassword: "wrong-password" });
  });

  it("turns off a member's two-factor sign-in with the admin's password", async () => {
    vi.mocked(api.getAccounts).mockResolvedValue({
      accounts: [
        { id: "a1", username: "owner", isAdmin: true, createdAt: "2026-10-01T00:00:00Z", profileCount: 2 },
        { id: "a2", username: "friend", isAdmin: false, createdAt: "2026-10-02T00:00:00Z", profileCount: 1, totpEnabled: true },
      ],
    });
    const user = userEvent.setup();
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Turn off two-factor sign-in for friend" }));
    const review = screen.getByRole("alertdialog", { name: "Turn off two-factor sign-in for friend?" });
    expect(within(review).getByRole("button", { name: "Turn off two-factor" })).toBeDisabled();
    await user.type(within(review).getByLabelText("Your password"), "owner-password");
    await user.click(within(review).getByRole("button", { name: "Turn off two-factor" }));

    expect(await screen.findByText(/two-factor sign-in is off for friend/i)).toBeInTheDocument();
    expect(api.removeMemberTotp).toHaveBeenCalledWith("a2", { adminPassword: "owner-password" });
  });

  it("asks an admin with two-factor on for a code too, or a recovery code", async () => {
    me.account = { ...me.account, totpEnabled: true };
    const user = userEvent.setup();
    vi.mocked(api.makeAdmin).mockRejectedValueOnce(new ApiError("That code isn't right", 401, "totp_incorrect"));
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Make friend the admin" }));
    const review = screen.getByRole("alertdialog", { name: "Make friend the admin?" });
    const confirm = within(review).getByRole("button", { name: "Make admin" });
    await user.type(within(review).getByLabelText("Your password"), "owner-password");
    expect(confirm).toBeDisabled();
    await user.type(within(review).getByLabelText("Code from your authenticator app"), "123456");
    await user.click(confirm);
    expect(await within(review).findByRole("alert")).toHaveTextContent("That code isn't right.");
    expect(api.makeAdmin).toHaveBeenLastCalledWith("a2", { adminPassword: "owner-password", code: "123456" });

    await user.click(within(review).getByRole("button", { name: "Use a recovery code instead" }));
    await user.type(within(review).getByLabelText("Recovery code"), "aaaa-bbbb-cccc");
    await user.click(confirm);
    await waitFor(() =>
      expect(api.makeAdmin).toHaveBeenLastCalledWith("a2", { adminPassword: "owner-password", recoveryCode: "aaaa-bbbb-cccc" })
    );
  });

  it("asks for the code when the server says it is needed", async () => {
    const user = userEvent.setup();
    vi.mocked(api.deleteAccount).mockRejectedValueOnce(new ApiError("Enter a code", 401, "totp_required"));
    render(<InvitesSettings />);

    await user.click(await screen.findByRole("button", { name: "Remove friend" }));
    await user.type(screen.getByLabelText("Your password"), "owner-password");
    await user.click(screen.getByRole("button", { name: "Remove account" }));

    expect(await screen.findByLabelText("Code from your authenticator app")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent("Enter a code from your authenticator app as well.");
  });
});
