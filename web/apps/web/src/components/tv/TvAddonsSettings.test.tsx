import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TvAddonsSettings } from "./TvAddonsSettings";
import { TvProfileContext } from "./TvProfileContext";
import type { TvAddon } from "../../api";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getTvAddons: vi.fn(),
      addTvAddon: vi.fn(),
      updateTvAddon: vi.fn(),
      refreshTvAddon: vi.fn(),
      removeTvAddon: vi.fn(),
      reorderTvAddons: vi.fn(),
      getAddonConfig: vi.fn(),
    },
  };
});

vi.mock("../../api/client", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../../api/client")>()),
  request: vi.fn().mockResolvedValue({ stremioProfileKey: "m".repeat(64) }),
}));

const { api, ApiError } = await import("../../api");
const { request } = await import("../../api/client");
const getTvAddons = vi.mocked(api.getTvAddons);
const addTvAddon = vi.mocked(api.addTvAddon);
const reorderTvAddons = vi.mocked(api.reorderTvAddons);
const updateTvAddon = vi.mocked(api.updateTvAddon);
const removeTvAddon = vi.mocked(api.removeTvAddon);
const getAddonConfig = vi.mocked(api.getAddonConfig);

const addon = (over: Partial<TvAddon> = {}): TvAddon => ({
  id: "a1",
  manifestUrl: "https://torrentio.example/debrid=SECRET/manifest.json",
  position: 0,
  enabled: true,
  addonId: "com.torrentio",
  name: "Torrentio",
  version: "0.0.14",
  description: null,
  logo: null,
  types: ["movie"],
  resources: ["stream"],
  catalogs: [],
  configurable: true,
  configureUrl: "https://torrentio.example/debrid=SECRET/configure",
  reachable: true,
  manifestFetchedAt: null,
  ...over,
});

async function renderAddons() {
  render(<TvAddonsSettings />);
  await waitFor(() => expect(screen.queryByText("Loading addons…")).not.toBeInTheDocument());
}

describe("TvAddonsSettings", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getTvAddons.mockResolvedValue({ addons: [], updatedAt: null });
    getAddonConfig.mockResolvedValue({
      config: { enabledCatalogs: [] },
      availableCatalogs: [],
      availableLists: [],
      aiConfigured: false,
      stremioProfileKey: "k".repeat(64),
    });
  });

  it("lists addons by host, never showing the configured URL", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    await renderAddons();
    expect(getTvAddons).toHaveBeenCalledWith(PROFILE.id);
    expect(screen.getByText("Torrentio")).toBeInTheDocument();
    expect(screen.getByText(/torrentio\.example/)).toBeInTheDocument();
    expect(document.body.textContent).not.toContain("SECRET");
    expect(screen.getByRole("link", { name: "Configure Torrentio" })).toHaveAttribute("target", "_blank");
  });

  it("asks for the signed install key as the profile being set up", async () => {
    await renderAddons();
    expect(getAddonConfig).toHaveBeenCalled();
    expect(request).not.toHaveBeenCalled();

    const kid = { id: "22222222-2222-4222-8222-222222222222", name: "Mia", hasPin: false };
    getAddonConfig.mockClear();
    render(
      <TvProfileContext.Provider value={{ profile: kid, isActive: false }}>
        <TvAddonsSettings />
      </TvProfileContext.Provider>
    );
    await waitFor(() => expect(getTvAddons).toHaveBeenCalledWith(kid.id));
    expect(request).toHaveBeenCalledWith("/addon/config", { headers: { "x-profile-id": kid.id } });
    expect(getAddonConfig).not.toHaveBeenCalled();
  });

  it("adds an addon by manifest address", async () => {
    addTvAddon.mockResolvedValue({ addon: addon({ id: "a2", name: "Cinemeta" }) });
    await renderAddons();
    await userEvent.type(screen.getByLabelText("Manifest address"), "https://cinemeta.example/manifest.json");
    await userEvent.click(screen.getByRole("button", { name: /Add addon/ }));
    expect(addTvAddon).toHaveBeenCalledWith(PROFILE.id, "https://cinemeta.example/manifest.json", undefined);
    expect(await screen.findByText("Cinemeta")).toBeInTheDocument();
  });

  it("shows why a manifest was rejected", async () => {
    addTvAddon.mockRejectedValue(new ApiError("The addon didn't answer.", 400, "manifest_invalid"));
    await renderAddons();
    await userEvent.type(screen.getByLabelText("Manifest address"), "https://down.example/manifest.json");
    await userEvent.click(screen.getByRole("button", { name: /Add addon/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent("The addon didn't answer.");
  });

  it("moves an addon with the buttons and saves the new order", async () => {
    const first = addon({ id: "a1", name: "Torrentio" });
    const second = addon({ id: "a2", name: "Cinemeta", configureUrl: null });
    getTvAddons.mockResolvedValue({ addons: [first, second], updatedAt: null });
    reorderTvAddons.mockResolvedValue({ addons: [second, first] });
    await renderAddons();

    expect(screen.getByRole("button", { name: "Move Torrentio up" })).toBeDisabled();
    await userEvent.click(screen.getByRole("button", { name: "Move Cinemeta up" }));
    expect(reorderTvAddons).toHaveBeenCalledWith(PROFILE.id, ["a2", "a1"]);
    const names = screen.getAllByRole("listitem").map((item) => item.textContent ?? "");
    expect(names[0]).toContain("Cinemeta");
  });

  it("holds further moves until the order being saved lands", async () => {
    getTvAddons.mockResolvedValue({
      addons: [addon({ id: "a1", name: "Torrentio" }), addon({ id: "a2", name: "Cinemeta" }), addon({ id: "a3", name: "Comet" })],
      updatedAt: null,
    });
    let finish: (value: { addons: TvAddon[] }) => void = () => {};
    reorderTvAddons.mockReturnValue(new Promise((resolve) => (finish = resolve)));
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Move Comet up" }));
    expect(screen.getByRole("button", { name: "Move Torrentio down" })).toBeDisabled();
    expect(reorderTvAddons).toHaveBeenCalledTimes(1);

    finish({ addons: [] });
    await waitFor(() => expect(screen.queryAllByRole("button", { name: /^Move/ }).length).toBe(0));
  });

  it("puts the order back when saving it fails", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon({ id: "a1", name: "Torrentio" }), addon({ id: "a2", name: "Cinemeta" })], updatedAt: null });
    reorderTvAddons.mockRejectedValue(new Error("offline"));
    await renderAddons();
    await userEvent.click(screen.getByRole("button", { name: "Move Cinemeta up" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("offline");
    expect(screen.getAllByRole("listitem")[0]?.textContent).toContain("Torrentio");
  });

  it("turns an addon off", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    updateTvAddon.mockResolvedValue({ addon: addon({ enabled: false }) });
    await renderAddons();
    await userEvent.click(screen.getByRole("switch", { name: "Torrentio enabled" }));
    expect(updateTvAddon).toHaveBeenCalledWith(PROFILE.id, "a1", { enabled: false });
    await waitFor(() => expect(screen.getByRole("switch", { name: "Torrentio enabled" })).not.toBeChecked());
  });

  // #1042: a reconfigured addon gets its new address pasted back, not a remove-and-add round trip.
  it("reconfigures an addon by pasting the new install link", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    updateTvAddon.mockResolvedValue({
      addon: addon({ manifestUrl: "https://torrentio.example/debrid=NEWKEY/manifest.json" }),
    });
    const openSpy = vi.spyOn(window, "open").mockReturnValue(null);
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Reconfigure Torrentio" }));
    expect(openSpy).toHaveBeenCalledWith(
      "https://torrentio.example/debrid=SECRET/configure",
      "_blank",
      "noopener,noreferrer"
    );
    const field = screen.getByLabelText("Paste the new install link");
    expect(field).toBeInTheDocument();

    await userEvent.type(field, "https://torrentio.example/debrid=NEWKEY/manifest.json");
    await userEvent.click(screen.getByRole("button", { name: /Update address/ }));

    expect(updateTvAddon).toHaveBeenCalledWith(PROFILE.id, "a1", {
      manifestUrl: "https://torrentio.example/debrid=NEWKEY/manifest.json",
    });
    // The row keeps its place and its enabled state, and the pasted link is never shown whole.
    await waitFor(() => expect(screen.queryByLabelText("Paste the new install link")).not.toBeInTheDocument());
    expect(screen.getByText("Torrentio")).toBeInTheDocument();
    expect(screen.getByRole("switch", { name: "Torrentio enabled" })).toBeChecked();
    expect(document.body.textContent).not.toContain("NEWKEY");
    openSpy.mockRestore();
  });

  it("keeps the paste field open with the server's reason when the new link is rejected", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    updateTvAddon.mockRejectedValue(
      new ApiError("That doesn't look like an addon manifest address.", 400, "manifest_invalid")
    );
    const openSpy = vi.spyOn(window, "open").mockReturnValue(null);
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Reconfigure Torrentio" }));
    await userEvent.type(screen.getByLabelText("Paste the new install link"), "https://nope.example/manifest.json");
    await userEvent.click(screen.getByRole("button", { name: /Update address/ }));

    expect(await screen.findByRole("alert")).toHaveTextContent("That doesn't look like an addon manifest address.");
    expect(screen.getByLabelText("Paste the new install link")).toBeInTheDocument();
    // A rejected link changes nothing: the addon row still stands as it was.
    expect(screen.getByText("Torrentio")).toBeInTheDocument();
    openSpy.mockRestore();
  });

  it("offers Replace address for an addon without a configure page, opening nothing", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon({ id: "a2", name: "Cinemeta", configureUrl: null })], updatedAt: null });
    const openSpy = vi.spyOn(window, "open").mockReturnValue(null);
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Replace Cinemeta's address" }));
    expect(openSpy).not.toHaveBeenCalled();
    expect(screen.getByLabelText("Paste the new install link")).toBeInTheDocument();
    openSpy.mockRestore();
  });

  it("keeps each addon busy until its own save lands", async () => {
    const torrentio = addon();
    const cinemeta = addon({ id: "a2", name: "Cinemeta", addonId: "com.cinemeta", manifestUrl: "https://cinemeta.example/manifest.json" });
    getTvAddons.mockResolvedValue({ addons: [torrentio, cinemeta], updatedAt: null });
    const pending = new Map<string, (value: { addon: TvAddon }) => void>();
    updateTvAddon.mockImplementation((_profile, id) => new Promise((resolve) => { pending.set(id, resolve); }));
    await renderAddons();

    await userEvent.click(screen.getByRole("switch", { name: "Torrentio enabled" }));
    await userEvent.click(screen.getByRole("switch", { name: "Cinemeta enabled" }));
    expect(screen.getByRole("switch", { name: "Torrentio enabled" })).toBeDisabled();
    expect(screen.getByRole("switch", { name: "Cinemeta enabled" })).toBeDisabled();

    // Torrentio finishing must not hand Cinemeta's switch back while it is still saving.
    pending.get("a1")!({ addon: { ...torrentio, enabled: false } });
    await waitFor(() => expect(screen.getByRole("switch", { name: "Torrentio enabled" })).toBeEnabled());
    expect(screen.getByRole("switch", { name: "Cinemeta enabled" })).toBeDisabled();

    pending.get("a2")!({ addon: { ...cinemeta, enabled: false } });
    await waitFor(() => expect(screen.getByRole("switch", { name: "Cinemeta enabled" })).toBeEnabled());
  });

  // #1029: the address can carry the addon's own configuration, lost with it.
  it("asks before removing an addon, and Cancel leaves it", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Remove Torrentio" }));
    const review = screen.getByRole("alertdialog", { name: "Remove Torrentio?" });
    expect(review).toHaveTextContent("debrid key");
    expect(removeTvAddon).not.toHaveBeenCalled();

    await userEvent.click(within(review).getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("alertdialog", { name: "Remove Torrentio?" })).not.toBeInTheDocument();
    expect(screen.getByText("Torrentio")).toBeInTheDocument();
    expect(removeTvAddon).not.toHaveBeenCalled();
  });

  it("removes an addon once confirmed, and keeps the review up with the error when that fails", async () => {
    getTvAddons.mockResolvedValue({ addons: [addon()], updatedAt: null });
    removeTvAddon.mockRejectedValueOnce(new Error("offline")).mockResolvedValueOnce(undefined);
    await renderAddons();

    await userEvent.click(screen.getByRole("button", { name: "Remove Torrentio" }));
    await userEvent.click(screen.getByRole("button", { name: "Remove addon" }));
    const review = screen.getByRole("alertdialog", { name: "Remove Torrentio?" });
    expect(await within(review).findByRole("alert")).toHaveTextContent("offline");

    await userEvent.click(within(review).getByRole("button", { name: "Remove addon" }));
    expect(removeTvAddon).toHaveBeenLastCalledWith(PROFILE.id, "a1");
    await waitFor(() => expect(screen.queryByText("Torrentio")).not.toBeInTheDocument());
  });

  // #1022: a row dropped while an addon's save is out would be put back by its answer.
  it("doesn't let rows be dragged while an addon is being saved", async () => {
    const torrentio = addon();
    const cinemeta = addon({ id: "a2", name: "Cinemeta", configureUrl: null });
    getTvAddons.mockResolvedValue({ addons: [torrentio, cinemeta], updatedAt: null });
    let finish: (value: { addon: TvAddon }) => void = () => {};
    updateTvAddon.mockReturnValue(new Promise((resolve) => (finish = resolve)));
    await renderAddons();

    const rows = () => screen.getAllByRole("listitem");
    expect(rows()[0]).toHaveAttribute("draggable", "true");
    await userEvent.click(screen.getByRole("switch", { name: "Torrentio enabled" }));
    expect(rows()[0]).toHaveAttribute("draggable", "false");

    // A drop that arrives anyway moves nothing.
    fireEvent.dragStart(rows()[1]!, { dataTransfer: { setData: () => {}, effectAllowed: "" } });
    fireEvent.drop(rows()[0]!);
    expect(reorderTvAddons).not.toHaveBeenCalled();

    finish({ addon: { ...torrentio, enabled: false } });
    await waitFor(() => expect(rows()[0]).toHaveAttribute("draggable", "true"));
  });

  it("offers this server's addon until it is installed", async () => {
    await renderAddons();
    expect(screen.getByRole("button", { name: /Add this server's addon/ })).toBeInTheDocument();
  });

  it("installs this server's addon by the profile's signed URL", async () => {
    addTvAddon.mockResolvedValue({ addon: addon({ id: "own" }) });
    await renderAddons();
    await userEvent.click(screen.getByRole("button", { name: /Add this server's addon/ }));
    await waitFor(() => expect(addTvAddon).toHaveBeenCalled());
    expect(addTvAddon.mock.calls[0]?.[1]).toMatch(new RegExp(`/u/${PROFILE.id}/${"k".repeat(64)}/manifest\\.json$`));
  });

  it("counts an addon installed by the older unsigned URL as this server's", async () => {
    const { runtimeConfig } = await import("../../api");
    const unsigned = `${runtimeConfig.getAddonBase()}/p/${PROFILE.id}/manifest.json`;
    getTvAddons.mockResolvedValue({ addons: [addon({ manifestUrl: unsigned })], updatedAt: null });
    await renderAddons();
    expect(screen.queryByRole("button", { name: /Add this server's addon/ })).not.toBeInTheDocument();
  });
});
