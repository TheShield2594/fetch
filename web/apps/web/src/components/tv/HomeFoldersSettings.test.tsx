import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ToastProvider } from "../../hooks/useToast";
import { ProfileProvider } from "../../hooks/useProfile";
import { HomeFoldersSettings } from "./HomeFoldersSettings";
import type { Collection } from "../../api";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      getCollections: vi.fn(),
      saveCollections: vi.fn(),
      previewCollectionSource: vi.fn(),
      searchTmdbEntities: vi.fn(),
      getLists: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../../api");
const getCollections = vi.mocked(api.getCollections);
const saveCollections = vi.mocked(api.saveCollections);
const previewCollectionSource = vi.mocked(api.previewCollectionSource);
const searchTmdbEntities = vi.mocked(api.searchTmdbEntities);

const LIST_ID = "44444444-4444-4444-8444-444444444444";
// Made on the TV, with a field this version of the website doesn't know.
const FROM_TV: Collection = {
  id: "c1",
  title: "Weekend",
  viewMode: "ROWS",
  folders: [{ id: "f1", title: "Picks", sources: [], focusGifEnabled: true, tvOnlyField: 3 }],
};

const renderSection = async () => {
  render(
    <ProfileProvider>
      <ToastProvider>
        <HomeFoldersSettings />
      </ToastProvider>
    </ProfileProvider>
  );
  await screen.findByRole("list", { name: "Folder rows" });
};

beforeEach(() => {
  vi.clearAllMocks();
  getCollections.mockResolvedValue({ collections: [FROM_TV], updatedAt: "2026-10-26T10:00:00.000Z", version: 3 });
  vi.mocked(api.getLists).mockResolvedValue({
    lists: [
      { id: "w", name: "Watchlist", kind: "watchlist", itemCount: 3 },
      { id: LIST_ID, name: "Family night", kind: "custom", itemCount: 12 },
    ],
  });
  saveCollections.mockImplementation(async (collections, version) => ({ collections, updatedAt: "2026-10-26T11:00:00.000Z", version: version + 1 }));
  previewCollectionSource.mockResolvedValue({ metas: [] });
});

describe("HomeFoldersSettings", () => {
  it("adds one of your lists as a source and saves the TV's fields untouched", async () => {
    const user = userEvent.setup();
    await renderSection();

    expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Add source" }));
    // Your lists are the first choice, and only lists you made are offered.
    const list = screen.getByRole("combobox", { name: "List" });
    expect(within(list).queryByText(/Watchlist/)).not.toBeInTheDocument();
    await user.selectOptions(screen.getByRole("combobox", { name: "Show" }), "MOVIE");
    await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(saveCollections).toHaveBeenCalled());
    const [saved, version] = saveCollections.mock.calls[0]!;
    expect(version).toBe(3);
    expect(saved[0]!.folders[0]).toEqual({
      ...FROM_TV.folders[0],
      sources: [{ provider: "fetch", listId: LIST_ID, title: "Family night", mediaType: "MOVIE" }],
    });
  });

  it("previews a source before it is added", async () => {
    const user = userEvent.setup();
    previewCollectionSource.mockResolvedValue({ metas: [{ id: "tt1", type: "movie", name: "Up" }] });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Add source" }));
    await user.click(screen.getByRole("button", { name: "Preview" }));

    const preview = await screen.findByRole("list", { name: /^Preview of/ });
    expect(await within(preview).findByText("Up")).toBeInTheDocument();
    expect(previewCollectionSource).toHaveBeenCalledWith({ provider: "fetch", listId: LIST_ID, title: "Family night" });
  });

  it("picks a TMDB person by searching for them rather than by typing an id", async () => {
    const user = userEvent.setup();
    searchTmdbEntities.mockResolvedValue({ results: [{ id: 525, name: "Christopher Nolan", image: null, detail: "Directing" }] });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Add source" }));
    await user.click(screen.getByRole("button", { name: "TMDB" }));
    await user.selectOptions(screen.getByRole("combobox", { name: "From" }), "DIRECTOR");
    await user.type(screen.getByLabelText("Search TMDB for a person"), "nolan");
    await user.click(await screen.findByRole("button", { name: /Christopher Nolan/ }));
    await user.click(screen.getAllByRole("button", { name: "Add source" })[0]!);

    expect(searchTmdbEntities).toHaveBeenCalledWith("person", "nolan", expect.any(AbortSignal));
    expect(screen.getByRole("list", { name: "Sources in Picks" })).toHaveTextContent("TMDB director: Christopher Nolan");
  });

  it("puts its edits on top of a newer save from the TV and saves again", async () => {
    const user = userEvent.setup();
    const ADDED_ON_TV: Collection = { id: "c2", title: "Added on the TV", folders: [] };
    saveCollections.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    await renderSection();
    getCollections.mockResolvedValue({ collections: [FROM_TV, ADDED_ON_TV], updatedAt: "2026-10-26T10:30:00.000Z", version: 4 });

    await user.clear(screen.getByLabelText("Folder row title"));
    await user.type(screen.getByLabelText("Folder row title"), "Renamed");
    await user.click(screen.getByRole("button", { name: "Save" }));

    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(2));
    const [retried, version] = saveCollections.mock.calls[1]!;
    expect(version).toBe(4);
    expect(retried).toEqual([{ ...FROM_TV, title: "Renamed" }, ADDED_ON_TV]);
    expect(screen.queryByText(/Pick which to keep/)).not.toBeInTheDocument();
  });

  it("keeps the edits and asks when the TV changed the same folder row", async () => {
    const user = userEvent.setup();
    saveCollections.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    await renderSection();
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, title: "Renamed on the TV" }],
      updatedAt: "2026-10-26T10:30:00.000Z",
      version: 4,
    });

    await user.clear(screen.getByLabelText("Folder row title"));
    await user.type(screen.getByLabelText("Folder row title"), "Renamed");
    await user.click(screen.getByRole("button", { name: "Save" }));

    const alert = (await screen.findByText(/Pick which to keep/)).closest<HTMLElement>("[role=alert]")!;
    expect(alert).toHaveTextContent('The folder row "Renamed"');
    expect(screen.getByLabelText("Folder row title")).toHaveValue("Renamed");
    expect(saveCollections).toHaveBeenCalledTimes(1);

    await user.click(within(alert).getByRole("button", { name: "Keep mine" }));
    await waitFor(() => expect(saveCollections).toHaveBeenCalledTimes(2));
    expect(saveCollections.mock.calls[1]).toEqual([[{ ...FROM_TV, title: "Renamed" }], 4]);
  });

  it("starts a new folder row with a folder", async () => {
    const user = userEvent.setup();
    getCollections.mockResolvedValue({ collections: [], updatedAt: null, version: 0 });
    await renderSection();

    expect(screen.getByText("No folder rows yet")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "New folder row" }));

    expect(screen.getByLabelText("Folder row title")).toHaveValue("New folder row");
    expect(screen.getByLabelText("Folder title")).toHaveValue("New folder");
  });

  it("goes back to a saved row when Discard drops the unsaved one that was open", async () => {
    const user = userEvent.setup();
    await renderSection();

    await user.click(screen.getByRole("button", { name: "New folder row" }));
    expect(screen.getByLabelText("Folder row title")).toHaveValue("New folder row");
    await user.click(screen.getByRole("button", { name: /discard/i }));

    expect(screen.getByLabelText("Folder row title")).toHaveValue("Weekend");
    expect(screen.queryByText("No folder rows yet")).not.toBeInTheDocument();
  });

  it("puts a removed folder back with Undo", async () => {
    const user = userEvent.setup();
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Remove folder Picks" }));
    expect(screen.queryByLabelText("Folder title")).not.toBeInTheDocument();
    await user.click(await screen.findByRole("button", { name: "Undo" }));

    expect(screen.getByLabelText("Folder title")).toHaveValue("Picks");
    expect(screen.getByRole("button", { name: "Save" })).toBeDisabled();
  });

  it("reorders folders without a drag, from the keyboard", async () => {
    const user = userEvent.setup();
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, folders: [...FROM_TV.folders, { id: "f2", title: "Classics", sources: [] }] }],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();

    await user.click(screen.getByRole("button", { name: "Move Classics up" }));

    const titles = screen.getAllByLabelText("Folder title").map((input) => (input as HTMLInputElement).value);
    expect(titles).toEqual(["Classics", "Picks"]);
  });

  it("reorders folders by dragging one onto another", async () => {
    getCollections.mockResolvedValue({
      collections: [{ ...FROM_TV, folders: [...FROM_TV.folders, { id: "f2", title: "Classics", sources: [] }] }],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();
    const rows = within(screen.getByRole("list", { name: "Folders" })).getAllByRole("listitem").filter((li) => li.draggable);
    const dataTransfer = { setData: vi.fn(), effectAllowed: "" };

    fireEvent.dragStart(rows[1]!, { dataTransfer });
    fireEvent.dragOver(rows[0]!, { dataTransfer });
    fireEvent.drop(rows[0]!, { dataTransfer });

    const titles = screen.getAllByLabelText("Folder title").map((input) => (input as HTMLInputElement).value);
    expect(titles).toEqual(["Classics", "Picks"]);
    expect(screen.getByRole("button", { name: "Save" })).toBeEnabled();
  });

  it("previews each folder's first source live, through the server, from the address it carries", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch");
    previewCollectionSource.mockResolvedValue({ metas: [{ id: "tt9", type: "movie", name: "Alien" }] });
    getCollections.mockResolvedValue({
      collections: [
        {
          ...FROM_TV,
          folders: [
            {
              id: "f1",
              title: "Picks",
              sources: [
                { provider: "addon", addonId: "org.example", addonUrl: "https://addon.example", type: "movie", catalogId: "top", title: "Top" },
              ],
            },
          ],
        },
      ],
      updatedAt: "2026-10-26T10:00:00.000Z",
      version: 3,
    });
    await renderSection();

    const preview = await screen.findByRole("list", { name: /^Preview of Top/ });
    expect(within(preview).getByTitle("Alien")).toBeInTheDocument();
    // The site's CSP only lets the browser reach this deployment, so the server asks the addon.
    expect(previewCollectionSource).toHaveBeenCalledWith(
      expect.objectContaining({ provider: "addon", addonUrl: "https://addon.example", catalogId: "top" })
    );
    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.queryByLabelText("Addon manifest URL")).not.toBeInTheDocument();
    fetchMock.mockRestore();
  });

  describe("artwork", () => {
    const WITH_ART: Collection = {
      ...FROM_TV,
      backdropImageUrl: "https://img.example/row.jpg",
      folders: [
        {
          ...FROM_TV.folders[0]!,
          coverImageUrl: "https://img.example/cover.jpg",
          focusGifUrl: "https://img.example/focus.gif",
          focusGifEnabled: false,
          heroBackdropUrl: "https://img.example/hero.jpg",
          heroVideoUrl: "https://img.example/hero.mp4",
          titleLogoUrl: "https://img.example/logo.png",
          hideTitle: true,
        },
      ],
    };
    const loadWithArt = () =>
      getCollections.mockResolvedValue({ collections: [WITH_ART], updatedAt: "2026-10-26T10:00:00.000Z", version: 3 });

    const saveAndRead = async (user: ReturnType<typeof userEvent.setup>) => {
      await user.click(screen.getByRole("button", { name: "Save" }));
      await waitFor(() => expect(saveCollections).toHaveBeenCalled());
      return saveCollections.mock.calls[0]![0];
    };

    it("saves typed artwork addresses into the folder and the folder row", async () => {
      const user = userEvent.setup();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      await user.type(screen.getByLabelText("Cover image"), "https://img.example/cover.jpg");
      await user.type(screen.getByLabelText("Focus GIF"), "https://img.example/focus.gif");
      await user.click(screen.getByRole("switch", { name: "Play the GIF on focus" }));
      await user.type(screen.getByLabelText("Hero backdrop"), "https://img.example/hero.jpg");
      await user.type(screen.getByLabelText("Hero video"), "https://img.example/hero.mp4");
      await user.type(screen.getByLabelText("Title logo"), "https://img.example/logo.png");
      await user.click(screen.getByRole("switch", { name: "Hide title" }));
      await user.type(screen.getByLabelText("Backdrop image URL"), "https://img.example/row.jpg");

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual(WITH_ART);
    });

    it("shows a thumbnail of an image address, and drops it when it fails to load", async () => {
      loadWithArt();
      await renderSection();

      const cover = document.querySelector<HTMLImageElement>('img[src="https://img.example/cover.jpg"]');
      expect(cover).not.toBeNull();
      expect(document.querySelector('img[src="https://img.example/row.jpg"]')).not.toBeNull();
      // A video gets no thumbnail.
      expect(document.querySelector('img[src="https://img.example/hero.mp4"]')).toBeNull();
      fireEvent.error(cover!);
      expect(document.querySelector('img[src="https://img.example/cover.jpg"]')).toBeNull();
    });

    it("clears a value set on the TV by saving null", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      await user.clear(screen.getByLabelText("Cover image"));
      await user.clear(screen.getByLabelText("Backdrop image URL"));

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual({ ...WITH_ART, backdropImageUrl: null, folders: [{ ...WITH_ART.folders[0], coverImageUrl: null }] });
    });

    it("shows an error for an address that isn't http(s) and doesn't save it", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      const field = screen.getByLabelText("Title logo");
      fireEvent.change(field, { target: { value: "ftp://img.example/other.png" } });
      expect(field).toHaveValue("ftp://img.example/other.png");
      expect(field).toHaveAttribute("aria-invalid", "true");
      expect(field).toHaveAccessibleDescription("Use an address starting with http:// or https://.");
      await user.type(screen.getByLabelText("Folder title"), "!");

      // The TV's logo stays; the edit made alongside it saves.
      const saved = await saveAndRead(user);
      expect(saved[0]!.folders[0]).toEqual({ ...WITH_ART.folders[0], title: "Picks!" });
    });

    it("carries the TV's artwork through an unrelated edit untouched", async () => {
      const user = userEvent.setup();
      loadWithArt();
      await renderSection();

      await user.click(screen.getByText("Artwork"));
      expect(screen.getByLabelText("Cover image")).toHaveValue("https://img.example/cover.jpg");
      expect(screen.getByRole("switch", { name: "Play the GIF on focus" })).not.toBeChecked();
      expect(screen.getByRole("switch", { name: "Hide title" })).toBeChecked();
      await user.type(screen.getByLabelText("Folder title"), "!");

      const saved = await saveAndRead(user);
      expect(saved[0]).toEqual({ ...WITH_ART, folders: [{ ...WITH_ART.folders[0], title: "Picks!" }] });
    });
  });
});
