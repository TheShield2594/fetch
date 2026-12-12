import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { SignInsSettings } from "./SignInsSettings";

const getSignIns = vi.fn();
const revokeSession = vi.fn();

vi.mock("../../api", () => ({
  api: { getSignIns: () => getSignIns(), revokeSession: (id: string) => revokeSession(id) },
}));
vi.mock("../../hooks/useToast", () => ({ useToast: () => ({ showToast: vi.fn() }) }));

const browser = (id: string, current: boolean) => ({
  kind: "browser" as const,
  id,
  current,
  userAgent: null,
  ipAddress: null,
  createdAt: "2026-12-01T12:00:00.000Z",
  lastUsedAt: "2026-12-04T12:00:00.000Z",
  expiresAt: "2027-01-01T12:00:00.000Z",
});

beforeEach(() => {
  getSignIns.mockReset().mockResolvedValue({ sessions: [browser("here", true)] });
  revokeSession.mockReset().mockResolvedValue(undefined);
});

describe("SignInsSettings", () => {
  it("lists where the account is signed in", async () => {
    render(<SignInsSettings />);

    expect(await screen.findByText("This browser")).toBeInTheDocument();
  });

  it("says when the list can't be read, and tries again", async () => {
    const user = userEvent.setup();
    getSignIns.mockRejectedValueOnce(new Error("Network request failed"));

    render(<SignInsSettings />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Network request failed");
    await user.click(screen.getByRole("button", { name: "Try again" }));

    expect(await screen.findByText("This browser")).toBeInTheDocument();
    expect(getSignIns).toHaveBeenCalledTimes(2);
  });

  it("reads the list again after signing another browser out", async () => {
    const user = userEvent.setup();
    getSignIns
      .mockResolvedValueOnce({ sessions: [browser("here", true), browser("other", false)] })
      .mockResolvedValue({ sessions: [browser("here", true)] });

    render(<SignInsSettings />);

    const signOut = await screen.findByRole("button", { name: "Sign out Unknown browser" });
    await user.click(signOut);
    await user.click(screen.getByRole("button", { name: "Sign out" }));

    expect(revokeSession).toHaveBeenCalledWith("other");
    await vi.waitFor(() => expect(screen.queryByRole("button", { name: "Sign out Unknown browser" })).not.toBeInTheDocument());
    expect(getSignIns).toHaveBeenCalledTimes(2);
  });

  it("asks again when the page's epoch moves on", async () => {
    const { rerender } = render(<SignInsSettings epoch={0} />);
    await screen.findByText("This browser");

    rerender(<SignInsSettings epoch={1} />);

    await vi.waitFor(() => expect(getSignIns).toHaveBeenCalledTimes(2));
  });
});
