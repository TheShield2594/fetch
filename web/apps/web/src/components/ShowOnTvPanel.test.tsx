import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { ProfileProvider } from "../hooks/useProfile";
import type { CatalogList, Collection } from "../api";
import { ShowOnTvPanel } from "./ShowOnTvPanel";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getCollections: vi.fn(),
      saveCollections: vi.fn(),
      getAddonConfig: vi.fn(),
      updateAddonConfig: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../api");
const getCollections = vi.mocked(api.getCollections);
const saveCollections = vi.mocked(api.saveCollections);
const getAddonConfig = vi.mocked(api.getAddonConfig);
const updateAddonConfig = vi.mocked(api.updateAddonConfig);

const LIST: CatalogList = { id: "44444444-4444-4444-8444-444444444444", name: "Family night", kind: "custom", itemCount: 3 };
const FROM_TV: Collection = { id: "tv", title: "Weekend", viewMode: "ROWS", folders: [{ id: "f", title: "Picks", sources: [] }] };

const renderPanel = (list: CatalogList = LIST, onChanged = vi.fn()) => {
  render(
    <MemoryRouter>
      <ProfileProvider initialProfile={null}>
        <ToastProvider>
          <ShowOnTvPanel list={list} onChanged={onChanged} />
        </ToastProvider>
      </ProfileProvider>
    </MemoryRouter>
  );
  return onChanged;
};

const homeSwitch = () => screen.getByRole("switch", { name: "Home row on the TV" });

beforeEach(() => {
  vi.clearAllMocks();
  getCollections.mockResolvedValue({ collections: [FROM_TV], updatedAt: null, version: 3 });
  saveCollections.mockImplementation(async (collections, version) => ({ collections, updatedAt: null, version: version + 1 }));
});

describe("ShowOnTvPanel", () => {
  it("puts the list on the TV's Home in one click, after the rows already there", async () => {
    const user = userEvent.setup();
    const onChanged = renderPanel();

    await waitFor(() => expect(homeSwitch()).toBeEnabled());
    expect(homeSwitch()).not.toBeChecked();
    await user.click(homeSwitch());

    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(1));
    const [saved, version] = saveCollections.mock.calls[0]!;
    expect(version).toBe(3);
    expect(saved[0]).toEqual(FROM_TV);
    expect(saved[1]).toMatchObject({
      title: "Family night",
      folders: [{ title: "Family night", sources: [{ provider: "fetch", listId: LIST.id }] }],
    });
    await waitFor(() => expect(homeSwitch()).toBeChecked());
    expect(onChanged).toHaveBeenCalled();
    expect(await screen.findByText("Family night is on the TV's Home")).toBeInTheDocument();
  });

  it("shows a list already on Home as on, and takes it off", async () => {
    const user = userEvent.setup();
    const added: Collection = {
      id: "mine",
      title: "Family night",
      folders: [{ id: "g", title: "Family night", sources: [{ provider: "fetch", listId: LIST.id }] }],
    };
    getCollections.mockResolvedValue({ collections: [FROM_TV, added], updatedAt: null, version: 5 });
    renderPanel({ ...LIST, onTvHome: true });

    // On from the index's answer while Home loads, and from Home itself after.
    expect(homeSwitch()).toBeChecked();
    expect(homeSwitch()).toBeDisabled();
    await waitFor(() => expect(homeSwitch()).toBeEnabled());
    expect(screen.getByText("On TV Home, as a folder row.")).toBeInTheDocument();

    await user.click(homeSwitch());

    await waitFor(() => expect(saveCollections).toHaveBeenCalledWith([FROM_TV], 5));
    await waitFor(() => expect(homeSwitch()).not.toBeChecked());
  });

  it("keeps a row the TV added meanwhile when the save meets a newer version", async () => {
    const user = userEvent.setup();
    const fromTvLater: Collection = { id: "later", title: "Saved on the TV", folders: [] };
    renderPanel();
    await waitFor(() => expect(homeSwitch()).toBeEnabled());

    saveCollections.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    getCollections.mockResolvedValueOnce({ collections: [FROM_TV, fromTvLater], updatedAt: null, version: 4 });
    await user.click(homeSwitch());

    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(2));
    const [saved, version] = saveCollections.mock.calls[1]!;
    expect(version).toBe(4);
    // Where each lands is the editor's merge's business (`merge.test.ts`); that both do is this one's.
    expect(saved.map((c) => c.title).sort()).toEqual(["Family night", "Saved on the TV", "Weekend"]);
    await waitFor(() => expect(homeSwitch()).toBeChecked());
  });

  it("says when Home couldn't be saved, and lets the change be dropped", async () => {
    const user = userEvent.setup();
    renderPanel();
    await waitFor(() => expect(homeSwitch()).toBeEnabled());
    saveCollections.mockRejectedValueOnce(new Error("At most 50 collections"));

    await user.click(homeSwitch());

    expect(await screen.findByText("At most 50 collections")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(homeSwitch()).not.toBeChecked();
    expect(homeSwitch()).toBeEnabled();
  });

  it("flips the list's Stremio catalog on the newest addon config, keeping the rest", async () => {
    const user = userEvent.setup();
    getAddonConfig.mockResolvedValue({
      config: { enabledCatalogs: ["popular-movies", "list:another"] },
      availableCatalogs: [],
      availableLists: [],
      aiConfigured: false,
    });
    updateAddonConfig.mockImplementation(async (enabledCatalogs) => ({ config: { enabledCatalogs } }));
    const onChanged = renderPanel();
    const stremio = screen.getByRole("switch", { name: "Stremio catalog" });
    expect(stremio).not.toBeChecked();

    await user.click(stremio);

    await waitFor(() => expect(updateAddonConfig).toHaveBeenCalledWith(["popular-movies", "list:another", `list:${LIST.id}`]));
    await waitFor(() => expect(stremio).toBeChecked());
    expect(onChanged).toHaveBeenCalled();
  });

  it("takes the page's next full answer, not a summary's, even when it says the same", async () => {
    const user = userEvent.setup();
    getAddonConfig.mockResolvedValue({ config: { enabledCatalogs: [] }, availableCatalogs: [], availableLists: [], aiConfigured: false });
    updateAddonConfig.mockImplementation(async (enabledCatalogs) => ({ config: { enabledCatalogs } }));
    const panel = (list: CatalogList, fullLoads: number) => (
      <MemoryRouter>
        <ProfileProvider initialProfile={null}>
          <ToastProvider>
            <ShowOnTvPanel list={list} fullLoads={fullLoads} onChanged={vi.fn()} />
          </ToastProvider>
        </ProfileProvider>
      </MemoryRouter>
    );
    const { rerender } = render(panel({ ...LIST, stremioCatalog: false }, 1));
    const stremio = screen.getByRole("switch", { name: "Stremio catalog" });

    await user.click(stremio);
    await waitFor(() => expect(stremio).toBeChecked());

    // The sidebar's summary lands: new objects, the old value. The switch keeps the result.
    rerender(panel({ ...LIST, stremioCatalog: false }, 1));
    expect(stremio).toBeChecked();

    // A full answer, read after another device took the list out again.
    rerender(panel({ ...LIST, stremioCatalog: false }, 2));
    expect(stremio).not.toBeChecked();
  });
});
