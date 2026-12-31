import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AccountSettings } from "./AccountSettings";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      logout: vi.fn(),
      changePassword: vi.fn(),
      deleteMyAccount: vi.fn(),
      getSignIns: vi.fn(),
      getActivity: vi.fn(),
      getTotpStatus: vi.fn(),
    },
  };
});

const me = vi.hoisted(() => ({
  account: { id: "a1", username: "owner", isAdmin: true, totpEnabled: false } as {
    id: string;
    username: string;
    isAdmin: boolean;
    totpEnabled: boolean;
  },
}));
vi.mock("../../hooks/useAccount", () => ({
  useAccount: () => ({ account: me.account, isAdmin: me.account.isAdmin, refresh: () => {} }),
}));
vi.mock("../../hooks/useToast", () => ({ useToast: () => ({ showToast: vi.fn() }) }));

const { api } = await import("../../api");

beforeEach(() => {
  me.account = { id: "a1", username: "owner", isAdmin: true, totpEnabled: false };
  vi.mocked(api.deleteMyAccount).mockReset().mockResolvedValue(undefined);
  vi.mocked(api.logout).mockReset().mockResolvedValue(undefined);
  vi.mocked(api.changePassword).mockReset().mockResolvedValue(undefined);
  vi.mocked(api.getSignIns).mockReset().mockResolvedValue({ sessions: [] });
  vi.mocked(api.getActivity).mockReset().mockResolvedValue({ events: [] });
  vi.mocked(api.getTotpStatus).mockReset().mockResolvedValue({ enabled: false, enabledAt: null, recoveryCodesLeft: 0 });
});

describe("AccountSettings", () => {
  it("says who is signed in", () => {
    render(<AccountSettings />);
    expect(screen.getByText("owner")).toBeInTheDocument();
  });

  it("signs out and sends the app back to sign-in", async () => {
    const unauthorized = vi.fn();
    window.addEventListener("fetch:unauthorized", unauthorized);
    const user = userEvent.setup();
    render(<AccountSettings />);

    await user.click(screen.getByRole("button", { name: /^sign out$/i }));
    // Asked first (#1214): one click no longer signs out.
    expect(api.logout).not.toHaveBeenCalled();
    const review = screen.getByRole("alertdialog", { name: "Sign out?" });
    expect(review).toHaveTextContent("Sign out of Fetch on this browser?");
    await user.click(within(review).getByRole("button", { name: /sign out/i }));

    await waitFor(() => expect(unauthorized).toHaveBeenCalled());
    expect(api.logout).toHaveBeenCalled();
    window.removeEventListener("fetch:unauthorized", unauthorized);
  });

  it("goes back to the plain button on Cancel or Esc without signing out (#1214)", async () => {
    const user = userEvent.setup();
    render(<AccountSettings />);

    await user.click(screen.getByRole("button", { name: /^sign out$/i }));
    await user.click(within(screen.getByRole("alertdialog", { name: "Sign out?" })).getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("alertdialog", { name: "Sign out?" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /^sign out$/i }));
    await user.keyboard("{Escape}");
    expect(screen.queryByRole("alertdialog", { name: "Sign out?" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /^sign out$/i })).toBeInTheDocument();
    expect(api.logout).not.toHaveBeenCalled();
  });

  it("changes the password, and refuses new passwords that don't match", async () => {
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.type(screen.getByLabelText("Current password"), "old-password");
    await user.type(screen.getByLabelText("New password"), "new-password");
    await user.type(screen.getByLabelText("Confirm new password"), "typo-password");
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(await screen.findByText(/don't match/i)).toBeInTheDocument();
    expect(api.changePassword).not.toHaveBeenCalled();

    await user.clear(screen.getByLabelText("Confirm new password"));
    await user.type(screen.getByLabelText("Confirm new password"), "new-password");
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(await screen.findByText(/password changed/i)).toBeInTheDocument();
    expect(api.changePassword).toHaveBeenCalledWith("old-password", "new-password", { signOutTvs: false, revokeAccessTokens: true, replaceLinks: false });
  });

  it("keeps access tokens with a new password only when that is chosen", async () => {
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.type(await screen.findByLabelText("Current password"), "old-password");
    await user.type(screen.getByLabelText("New password"), "new-password");
    await user.type(screen.getByLabelText("Confirm new password"), "new-password");
    await user.click(screen.getByRole("checkbox", { name: /delete my access tokens/i }));
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(await screen.findByText(/password changed/i)).toBeInTheDocument();
    expect(api.changePassword).toHaveBeenCalledWith("old-password", "new-password", { signOutTvs: false, revokeAccessTokens: false, replaceLinks: false });
  });

  it("stops the account's links with a new password only when that is chosen", async () => {
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.type(await screen.findByLabelText("Current password"), "old-password");
    await user.type(screen.getByLabelText("New password"), "new-password");
    await user.type(screen.getByLabelText("Confirm new password"), "new-password");
    await user.click(screen.getByRole("checkbox", { name: /stop my old links/i }));
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(await screen.findByText(/your old links have stopped working/i)).toBeInTheDocument();
    expect(api.changePassword).toHaveBeenCalledWith("old-password", "new-password", { signOutTvs: false, revokeAccessTokens: true, replaceLinks: true });
    expect(screen.getByRole("checkbox", { name: /stop my old links/i })).not.toBeChecked();
  });

  // #1146: the same rule as the temporary-password screen.
  it("refuses a new password that is the current one", async () => {
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.type(screen.getByLabelText("Current password"), "same-password");
    await user.type(screen.getByLabelText("New password"), "same-password");
    await user.type(screen.getByLabelText("Confirm new password"), "same-password");
    await user.click(screen.getByRole("button", { name: "Change password" }));

    expect(await screen.findByText("Choose a different password.")).toBeInTheDocument();
    expect(api.changePassword).not.toHaveBeenCalled();
  });

  it("asks for the password alone to delete an account without two-factor", async () => {
    me.account = { id: "a2", username: "friend", isAdmin: false, totpEnabled: false };
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.click(screen.getByRole("button", { name: /delete my account/i }));

    expect(screen.queryByLabelText(/code from your authenticator app/i)).not.toBeInTheDocument();
    await user.type(screen.getByLabelText("Your password"), "friend-password");
    await user.click(screen.getAllByRole("button", { name: /delete my account/i }).at(-1)!);

    await waitFor(() => expect(api.deleteMyAccount).toHaveBeenCalledWith("friend-password", undefined));
  });

  // #1146: deleting everything asks for the second factor too.
  it("asks for a code as well as the password to delete an account with two-factor on", async () => {
    me.account = { id: "a2", username: "friend", isAdmin: false, totpEnabled: true };
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.click(screen.getByRole("button", { name: /delete my account/i }));

    await user.type(screen.getByLabelText("Your password"), "friend-password");
    const confirm = screen.getAllByRole("button", { name: /delete my account/i }).at(-1)!;
    expect(confirm).toBeDisabled();

    await user.type(screen.getByLabelText("Code from your authenticator app"), "123456");
    await user.click(confirm);

    await waitFor(() => expect(api.deleteMyAccount).toHaveBeenCalledWith("friend-password", { code: "123456" }));
  });

  it("asks for a code when the server says two-factor was turned on meanwhile", async () => {
    me.account = { id: "a2", username: "friend", isAdmin: false, totpEnabled: false };
    const { ApiError } = await import("../../api");
    vi.mocked(api.deleteMyAccount).mockRejectedValueOnce(new ApiError("Enter a code", 401, "totp_required"));
    const user = userEvent.setup();
    render(<AccountSettings />);
    await user.click(screen.getByRole("button", { name: /delete my account/i }));
    await user.type(screen.getByLabelText("Your password"), "friend-password");
    await user.click(screen.getAllByRole("button", { name: /delete my account/i }).at(-1)!);

    expect(await screen.findByLabelText("Code from your authenticator app")).toBeInTheDocument();
    expect(screen.getByText(/enter a code from your authenticator app as well/i)).toBeInTheDocument();
  });
});
