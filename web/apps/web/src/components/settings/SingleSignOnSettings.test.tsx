import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SingleSignOnSettings } from "./SingleSignOnSettings";

vi.mock("../../api/sso", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api/sso")>();
  return {
    ...actual,
    ssoApi: { getSso: vi.fn(), startSsoLink: vi.fn(), unlinkSso: vi.fn() },
  };
});

const { ssoApi, parseSsoFragment, ssoErrorMessage } = await import("../../api/sso");
const { ApiError } = await import("../../api");
const getSso = vi.mocked(ssoApi.getSso);
const startSsoLink = vi.mocked(ssoApi.startSsoLink);
const unlinkSso = vi.mocked(ssoApi.unlinkSso);

const LINKED = { label: "alex@id.example", createdAt: "2026-11-01T00:00:00.000Z", lastUsedAt: null };

beforeEach(() => {
  vi.clearAllMocks();
  getSso.mockResolvedValue({ enabled: true, providerName: "Authentik", linked: null });
  unlinkSso.mockResolvedValue(undefined);
});

afterEach(() => {
  window.history.replaceState(null, "", "/");
  vi.restoreAllMocks();
});

describe("SingleSignOnSettings", () => {
  it("says the server has none rather than offering to link", async () => {
    getSso.mockResolvedValue({ enabled: false, providerName: null, linked: null });
    render(<SingleSignOnSettings />);

    expect(await screen.findByText(/isn't set up on this server/i)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /link/i })).not.toBeInTheDocument();
  });

  it("asks for the password, then sends the browser to the provider", async () => {
    startSsoLink.mockResolvedValue({ url: "https://id.example/authorize?state=x" });
    const assign = vi.fn();
    vi.spyOn(window, "location", "get").mockReturnValue({ ...window.location, assign } as Location);
    const user = userEvent.setup();
    render(<SingleSignOnSettings />);

    await user.click(await screen.findByRole("button", { name: "Link Authentik" }));
    await user.type(screen.getByLabelText("Current password"), "correct-horse");
    await user.click(screen.getByRole("button", { name: /continue to authentik/i }));

    expect(startSsoLink).toHaveBeenCalledWith("correct-horse");
    await waitFor(() => expect(assign).toHaveBeenCalledWith("https://id.example/authorize?state=x"));
  });

  it("keeps the browser here when the password is wrong", async () => {
    startSsoLink.mockRejectedValue(new ApiError("Incorrect password", 401, "password_incorrect"));
    const user = userEvent.setup();
    render(<SingleSignOnSettings />);

    await user.click(await screen.findByRole("button", { name: "Link Authentik" }));
    await user.type(screen.getByLabelText("Current password"), "wrong");
    await user.click(screen.getByRole("button", { name: /continue to authentik/i }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Incorrect password");
  });

  it("shows the linked account and unlinks it", async () => {
    getSso.mockResolvedValue({ enabled: true, providerName: "Authentik", linked: LINKED });
    const user = userEvent.setup();
    render(<SingleSignOnSettings />);

    expect(await screen.findByText("alex@id.example")).toBeInTheDocument();
    expect(screen.getByText(/not used to sign in yet/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /unlink/i }));
    const review = screen.getByRole("alertdialog", { name: "Unlink Authentik?" });
    expect(review).toHaveTextContent(/signed in with it are signed out/);
    expect(within(review).getByRole("button", { name: "Unlink" })).toBeDisabled();
    await user.type(within(review).getByLabelText("Current password"), "correct-horse");
    await user.click(within(review).getByRole("button", { name: "Unlink" }));

    expect(unlinkSso).toHaveBeenCalledWith("correct-horse");
    expect(await screen.findByRole("button", { name: "Link Authentik" })).toBeInTheDocument();
  });

  it("stays linked when the password is wrong", async () => {
    getSso.mockResolvedValue({ enabled: true, providerName: "Authentik", linked: LINKED });
    unlinkSso.mockRejectedValueOnce(new ApiError("Incorrect password", 401, "password_incorrect"));
    const user = userEvent.setup();
    render(<SingleSignOnSettings />);

    await user.click(await screen.findByRole("button", { name: /unlink/i }));
    await user.type(screen.getByLabelText("Current password"), "wrong");
    await user.click(screen.getByRole("button", { name: "Unlink" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Incorrect password");
    expect(screen.getByText("alex@id.example")).toBeInTheDocument();
  });

  it("says how linking went when the provider sent the browser back", async () => {
    window.history.replaceState(null, "", "/settings?section=single-sign-on#sso-error=taken");
    render(<SingleSignOnSettings />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/already linked to another Fetch account/);
    expect(window.location.hash).toBe("");
    expect(window.location.search).toBe("?section=single-sign-on");
  });

  it("offers a retry when it can't load", async () => {
    getSso.mockRejectedValueOnce(new Error("offline"));
    const user = userEvent.setup();
    render(<SingleSignOnSettings />);

    await user.click(await screen.findByRole("button", { name: "Retry" }));
    expect(await screen.findByRole("button", { name: "Link Authentik" })).toBeInTheDocument();
  });
});

describe("parseSsoFragment", () => {
  it("reads each outcome the callback sends", () => {
    expect(parseSsoFragment("#sso=signed-in")).toEqual({ kind: "signed-in" });
    expect(parseSsoFragment("#sso=linked")).toEqual({ kind: "linked" });
    expect(parseSsoFragment("#sso-totp=abc.def")).toEqual({ kind: "totp", challenge: "abc.def" });
    expect(parseSsoFragment("#sso-error=not_linked")).toEqual({ kind: "error", code: "not_linked" });
  });

  it("ignores anything else", () => {
    expect(parseSsoFragment("")).toBeNull();
    expect(parseSsoFragment("#top")).toBeNull();
    expect(parseSsoFragment("#sso=admin")).toBeNull();
    expect(parseSsoFragment("#sso-error=<script>")).toBeNull();
  });

  it("names the provider in what it says", () => {
    expect(ssoErrorMessage("denied", "Authelia")).toBe("Authelia didn't sign you in.");
    expect(ssoErrorMessage("something-new", null)).toMatch(/single sign-on didn't work/);
  });
});
