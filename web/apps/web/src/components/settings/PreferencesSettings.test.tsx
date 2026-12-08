import { render, screen, waitFor, within } from "@testing-library/react";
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

// Names come from Intl.DisplayNames in the runtime's own language; the
// assertions below are in English, so pin it rather than depend on the
// machine's locale.
const NativeDisplayNames = Intl.DisplayNames;
class EnglishDisplayNames extends NativeDisplayNames {
  constructor(_locales: Intl.LocalesArgument, options: Intl.DisplayNamesOptions) {
    super("en", options);
  }
}

beforeEach(() => {
  vi.spyOn(Intl, "DisplayNames", "get").mockReturnValue(EnglishDisplayNames);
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

  it("offers every region, named, including ones the old list of 20 left out (#1171)", async () => {
    await renderLoaded();
    const region = screen.getByLabelText("Streaming region");

    expect(within(region).getByRole("option", { name: "Norway (NO)" })).toBeInTheDocument();
    await userEvent.selectOptions(region, "NZ");
    await waitFor(() => expect(updatePreferences).toHaveBeenCalledWith({ region: "NZ" }));
  });

  it("offers plain language codes beyond the regional ones (#1171)", async () => {
    await renderLoaded();
    await userEvent.selectOptions(screen.getByLabelText("Metadata language"), "nb");
    await waitFor(() => expect(updatePreferences).toHaveBeenCalledWith(expect.objectContaining({ language: "nb" })));
  });

  it("narrows a list by what is typed in its filter, keeping the saved value (#1171)", async () => {
    await renderLoaded();
    await userEvent.type(screen.getByRole("searchbox", { name: "Filter regions" }), "zeal");

    const names = within(screen.getByLabelText("Streaming region")).getAllByRole("option").map((o) => o.textContent);
    expect(names).toContain("New Zealand (NZ)");
    expect(names).not.toContain("Norway (NO)");
    // The saved region stays, so the select still shows what is saved.
    expect(screen.getByLabelText("Streaming region")).toHaveValue("US");
  });

  describe("services shown on Discover (#1298)", () => {
    const PROVIDERS = [
      { key: "netflix", id: 8, name: "Netflix" },
      { key: "hulu", id: 15, name: "Hulu" },
      { key: "disney", id: 337, name: "Disney+" },
      { key: "max", id: 1899, name: "Max" },
    ];

    it("lists the catalog's services, saving the whole choice as one changes", async () => {
      getPreferences.mockReset().mockResolvedValue({ ...LOADED, streamingProviders: ["netflix"], availableProviders: PROVIDERS });
      await renderLoaded();

      const group = screen.getByRole("group", { name: "Show on Discover" });
      expect(within(group).getByRole("checkbox", { name: "Netflix" })).toBeChecked();
      expect(within(group).getByRole("checkbox", { name: "Hulu" })).not.toBeChecked();

      await userEvent.click(within(group).getByRole("checkbox", { name: "Hulu" }));
      await waitFor(() => expect(updatePreferences).toHaveBeenCalledWith({ streamingProviders: ["netflix", "hulu"] }));
      await waitFor(() => expect(within(group).getByRole("checkbox", { name: "Hulu" })).toBeChecked());

      await userEvent.click(within(group).getByRole("checkbox", { name: "Netflix" }));
      await waitFor(() => expect(updatePreferences).toHaveBeenLastCalledWith({ streamingProviders: ["hulu"] }));
    });

    it("can't take a fourth: the rest are disabled once three are on", async () => {
      getPreferences
        .mockReset()
        .mockResolvedValue({ ...LOADED, streamingProviders: ["netflix", "hulu", "disney"], availableProviders: PROVIDERS });
      await renderLoaded();

      const group = screen.getByRole("group", { name: "Show on Discover" });
      expect(within(group).getByRole("checkbox", { name: "Max" })).toBeDisabled();
      expect(within(group).getByRole("checkbox", { name: "Netflix" })).toBeEnabled();
      expect(screen.getByText(/Up to 3\. Untick one/)).toBeInTheDocument();
    });

    it("shows no choice against an API without a catalog", async () => {
      await renderLoaded();
      expect(screen.queryByRole("group", { name: "Show on Discover" })).toBeNull();
    });
  });

  it("shows a saved code that isn't in the list instead of replacing it (#1171)", async () => {
    getPreferences.mockReset().mockResolvedValue({ ...LOADED, region: "XK", language: "xx-YY" });
    await renderLoaded();

    expect(screen.getByLabelText("Streaming region")).toHaveValue("XK");
    expect(screen.getByLabelText("Metadata language")).toHaveValue("xx-YY");
  });
});
