import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AccessTokensSettings } from "./AccessTokensSettings";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: { getAccessTokens: vi.fn(), createAccessToken: vi.fn(), revokeAccessToken: vi.fn() },
  };
});

const { api, ApiError } = await import("../../api");
const getAccessTokens = vi.mocked(api.getAccessTokens);
const createAccessToken = vi.mocked(api.createAccessToken);
const revokeAccessToken = vi.mocked(api.revokeAccessToken);

const token = (over: Partial<import("../../api").AccessToken> = {}) => ({
  id: "t1",
  name: "Home Assistant",
  readOnly: true,
  createdAt: "2026-11-01T00:00:00.000Z",
  lastUsedAt: null,
  expiresAt: null,
  ...over,
});

beforeEach(() => {
  vi.clearAllMocks();
  getAccessTokens.mockResolvedValue({ tokens: [] });
  revokeAccessToken.mockResolvedValue(undefined);
});

describe("AccessTokensSettings", () => {
  it("makes a read-only token by default and shows it once", async () => {
    const user = userEvent.setup();
    createAccessToken.mockResolvedValue({ token: "fpat_secret", accessToken: token() });
    render(<AccessTokensSettings />);

    await user.type(await screen.findByLabelText("Name"), "Home Assistant");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /make a token/i }));

    expect(createAccessToken).toHaveBeenCalledWith({ currentPassword: "my-password", name: "Home Assistant", readOnly: true, expiresInDays: 90 });
    expect(await screen.findByLabelText("New access token")).toHaveValue("fpat_secret");
    expect(screen.getByText(/read-only · never used · no expiry/i)).toBeInTheDocument();
  });

  it("sends the chosen access and lifetime", async () => {
    const user = userEvent.setup();
    createAccessToken.mockResolvedValue({ token: "fpat_secret", accessToken: token({ readOnly: false }) });
    render(<AccessTokensSettings />);

    await user.type(await screen.findByLabelText("Name"), "Importer");
    await user.click(screen.getByLabelText(/read-only/i));
    await user.selectOptions(screen.getByLabelText("Expires after"), "No expiry");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /make a token/i }));

    expect(createAccessToken).toHaveBeenCalledWith({ currentPassword: "my-password", name: "Importer", readOnly: false, expiresInDays: null });
  });

  it("lists existing tokens without their secret, and revokes one", async () => {
    const user = userEvent.setup();
    getAccessTokens.mockResolvedValue({ tokens: [token()] });
    render(<AccessTokensSettings />);

    await user.click(await screen.findByRole("button", { name: "Revoke Home Assistant" }));
    // Asked first, saying what stops working (#1168).
    expect(revokeAccessToken).not.toHaveBeenCalled();
    await user.click(within(screen.getByRole("alertdialog", { name: "Revoke Home Assistant?" })).getByRole("button", { name: "Revoke" }));

    expect(revokeAccessToken).toHaveBeenCalledWith("t1");
    expect(screen.queryByText("Home Assistant")).not.toBeInTheDocument();
    expect(screen.queryByLabelText("New access token")).not.toBeInTheDocument();
  });

  it("keeps a new token's secret on screen when an older one of the same name is revoked", async () => {
    const user = userEvent.setup();
    getAccessTokens.mockResolvedValue({ tokens: [token({ id: "old" })] });
    createAccessToken.mockResolvedValue({ token: "fpat_new", accessToken: token({ id: "new" }) });
    render(<AccessTokensSettings />);

    await user.type(await screen.findByLabelText("Name"), "Home Assistant");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /make a token/i }));
    expect(await screen.findByLabelText("New access token")).toHaveValue("fpat_new");

    // The older token is listed first.
    await user.click(screen.getAllByRole("button", { name: "Revoke Home Assistant" })[0]!);
    await user.click(within(screen.getByRole("alertdialog", { name: "Revoke Home Assistant?" })).getByRole("button", { name: "Revoke" }));

    expect(revokeAccessToken).toHaveBeenCalledWith("old");
    expect(screen.getByLabelText("New access token")).toHaveValue("fpat_new");
  });

  it("needs the account's password, and says so at the field when it's wrong", async () => {
    const user = userEvent.setup();
    createAccessToken.mockRejectedValue(new ApiError("Incorrect password", 401, "password_incorrect"));
    render(<AccessTokensSettings />);

    await user.type(await screen.findByLabelText("Name"), "Importer");
    expect(screen.getByRole("button", { name: /make a token/i })).toBeDisabled();
    await user.type(screen.getByLabelText("Your password"), "guess{Enter}");

    expect(await screen.findByText("That password is incorrect.")).toBeInTheDocument();
    expect(screen.getByLabelText("Your password")).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByLabelText("Name")).toHaveValue("Importer");
  });

  it("says why a token couldn't be made", async () => {
    const user = userEvent.setup();
    createAccessToken.mockRejectedValue(new Error("An account can have at most 25 access tokens. Revoke one first."));
    render(<AccessTokensSettings />);

    await user.type(await screen.findByLabelText("Name"), "One more");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /make a token/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent(/at most 25/);
  });

  it("shows the shared retry card when the list can't be read, and recovers (#1161)", async () => {
    const user = userEvent.setup();
    getAccessTokens
      .mockRejectedValueOnce(new Error("Network request failed"))
      .mockResolvedValue({ tokens: [token()] });

    render(<AccessTokensSettings />);

    // A failed load has its own retry (#1161), apart from the action errors,
    // which keep the inline alert above.
    expect(await screen.findByText("Network request failed")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /make a token/i })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Retry" }));

    expect(await screen.findByRole("button", { name: "Revoke Home Assistant" })).toBeInTheDocument();
    expect(getAccessTokens).toHaveBeenCalledTimes(2);
  });
});
