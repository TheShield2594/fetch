import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { PreferencesSettings } from "./PreferencesSettings";

const getPreferences = vi.fn();
const updatePreferences = vi.fn();

vi.mock("../../api", () => ({
  api: {
    getPreferences: () => getPreferences(),
    updatePreferences: (body: unknown) => updatePreferences(body),
  },
}));

const signedIn = vi.hoisted(() => ({ isAdmin: true }));
vi.mock("../../hooks/useAccount", () => ({
  useAccount: () => ({ account: null, isAdmin: signedIn.isAdmin, refresh: () => {} }),
}));

const LOADED = { language: "en-US", region: "US", spoilerProtection: false };

beforeEach(() => {
  signedIn.isAdmin = true;
  getPreferences.mockReset().mockResolvedValue(LOADED);
  updatePreferences.mockReset().mockImplementation((body) => Promise.resolve({ ...LOADED, ...(body as object) }));
});

async function renderLoaded() {
  render(<PreferencesSettings />);
  await screen.findByLabelText("Metadata language");
}

describe("PreferencesSettings", () => {
  it("saves a changed select without a submit button", async () => {
    await renderLoaded();
    expect(screen.queryByRole("button", { name: /save preferences/i })).not.toBeInTheDocument();

    await userEvent.selectOptions(screen.getByLabelText("Metadata language"), "fr-FR");

    await waitFor(() => expect(updatePreferences).toHaveBeenCalledTimes(1));
    expect(updatePreferences).toHaveBeenCalledWith(expect.objectContaining({ language: "fr-FR" }));
  });

  it("posts the value just chosen, not the one it replaced", async () => {
    // The change handler fires before its own setState has landed, so a save
    // that read `language` back out of state would post the previous value.
    await renderLoaded();
    await userEvent.selectOptions(screen.getByLabelText("Streaming region"), "DE");

    await waitFor(() => expect(updatePreferences).toHaveBeenCalledTimes(1));
    // Only the changed field: a member's region change must never carry the
    // (admin-only) metadata language along with it.
    expect(updatePreferences).toHaveBeenCalledWith({ region: "DE" });
  });

  it("saves the spoiler switch, and exposes it as a switch", async () => {
    await renderLoaded();
    const toggle = screen.getByRole("switch", { name: /spoiler protection/i });
    expect(toggle).not.toBeChecked();

    await userEvent.click(toggle);

    await waitFor(() => expect(updatePreferences).toHaveBeenCalledWith(expect.objectContaining({ spoilerProtection: true })));
    await waitFor(() => expect(toggle).toBeChecked());
  });

  it("confirms a save in a live region", async () => {
    await renderLoaded();
    await userEvent.selectOptions(screen.getByLabelText("Metadata language"), "de-DE");
    expect(await screen.findByText("Saved")).toBeInTheDocument();
  });

  it("reports a failed save instead of implying it landed", async () => {
    updatePreferences.mockRejectedValue(new Error("nope"));
    await renderLoaded();

    await userEvent.selectOptions(screen.getByLabelText("Metadata language"), "ja-JP");

    expect(await screen.findByText("nope")).toBeInTheDocument();
    expect(screen.queryByText("Saved")).not.toBeInTheDocument();
  });

  it("lets another account set its region but not the server's language", async () => {
    signedIn.isAdmin = false;
    await renderLoaded();

    expect(screen.getByLabelText("Metadata language")).toBeDisabled();
    expect(screen.getByLabelText("Streaming region")).toBeEnabled();
    expect(screen.getByText(/only the admin can change it/i)).toBeInTheDocument();
  });

  it("shows Retry, not an editable form of defaults, when the load fails", async () => {
    getPreferences.mockReset().mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce({ ...LOADED, language: "fr-FR" });
    render(<PreferencesSettings />);

    await userEvent.click(await screen.findByRole("button", { name: "Retry" }));

    expect(await screen.findByLabelText("Metadata language")).toHaveValue("fr-FR");
    expect(updatePreferences).not.toHaveBeenCalled();
  });
});
