import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Collection, HomeFoldersSuggestion } from "../../api";
import { HomeFoldersAssistant, applyFolderEdits, applyFolderSuggestion, coverBatches, describeFolderEdits } from "./HomeFoldersAssistant";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getAiConfig: vi.fn(), suggestHomeFolders: vi.fn(), suggestFolderCovers: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getAiConfig = vi.mocked(api.getAiConfig);
const suggestHomeFolders = vi.mocked(api.suggestHomeFolders);
const suggestFolderCovers = vi.mocked(api.suggestFolderCovers);
const ART = (name: string) => ({ name, year: 2020, type: "series" as const, poster: `https://img/${name}-p.jpg`, backdrop: `https://img/${name}-b.jpg` });

const PROFILE_ID = "11111111-1111-4111-8111-111111111111";
const GENRES: Collection = { id: "g", title: "Genres", folders: [{ id: "a", title: "Action", sources: [] }] };
const SOURCE = { provider: "tmdb" as const, tmdbSourceType: "DISCOVER" as const, title: "Netflix", mediaType: "MOVIE" as const, sortBy: "popularity.desc", filters: { watchRegion: "US", withWatchProviders: "8" } };

const SUGGESTION: HomeFoldersSuggestion = {
  summary: "Made a streaming row and added Horror.",
  rows: [
    {
      id: "s",
      title: "Streaming",
      folders: [{ id: "n", title: "Netflix", coverEmoji: "🍿", tileShape: "LANDSCAPE", sources: [SOURCE], description: "Films on Netflix · most popular first" }],
    },
  ],
  additions: [{ rowId: "g", folders: [{ id: "h", title: "Horror", sources: [], description: "Films · Horror" }] }],
};

/** The assistant over rows held as the page holds its draft. */
function Harness({ initial, onRows }: { initial: Collection[]; onRows: (rows: Collection[]) => void }) {
  const [rows, setRows] = useState(initial);
  return (
    <MemoryRouter>
      <HomeFoldersAssistant
        profileId={PROFILE_ID}
        rows={rows}
        disabled={false}
        onApply={(next) => {
          setRows(next);
          onRows(next);
        }}
      />
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  getAiConfig.mockResolvedValue({ configured: true } as never);
  suggestFolderCovers.mockResolvedValue({ covers: [] });
});

const folderOf = (rows: Collection[], id: string) => rows.flatMap((row) => row.folders).find((f) => f.id === id);

describe("applyFolderSuggestion", () => {
  it("adds folders after a row's own, new rows after the rest, and keeps the description off the document", () => {
    const next = applyFolderSuggestion([GENRES], SUGGESTION);
    expect(next.map((row) => row.title)).toEqual(["Genres", "Streaming"]);
    expect(next[0]!.folders.map((f) => f.title)).toEqual(["Action", "Horror"]);
    expect(next.flatMap((row) => row.folders).some((f) => "description" in f)).toBe(false);
    // A row removed while the AI was thinking gets nothing, and nothing breaks.
    expect(applyFolderSuggestion([], SUGGESTION).map((row) => row.title)).toEqual(["Streaming"]);
  });
});

describe("folder edits", () => {
  const discover = (genre: string) => ({ provider: "tmdb" as const, tmdbSourceType: "DISCOVER" as const, mediaType: "MOVIE" as const, filters: { withGenres: genre } });
  const ROW: Collection = {
    id: "g",
    title: "Genres",
    folders: [
      { id: "c", title: "Comedy", sources: [discover("35")] },
      { id: "c2", title: "Comedies", coverImageUrl: "https://x/c2.jpg", sources: [discover("35"), discover("10751")] },
      { id: "x", title: "Misc", sources: [] },
      { id: "a", title: "Action", sources: [] },
    ],
  };

  it("renames, merges each source once (taking a cover when the folder has none) and removes", () => {
    const [row] = applyFolderEdits(
      [ROW],
      [
        { op: "renameRow", rowId: "g", title: "By genre" },
        { op: "mergeFolders", rowId: "g", into: "c", from: ["c2"] },
        { op: "removeFolder", rowId: "g", folderId: "x" },
        { op: "renameFolder", rowId: "g", folderId: "a", title: "Action & Adventure" },
        // Gone meanwhile: nothing happens.
        { op: "removeFolder", rowId: "gone", folderId: "a" },
      ]
    );
    expect(row!.title).toBe("By genre");
    expect(row!.folders.map((f) => f.title)).toEqual(["Comedy", "Action & Adventure"]);
    expect(row!.folders[0]).toMatchObject({ coverImageUrl: "https://x/c2.jpg", sources: [discover("35"), discover("10751")] });
  });

  it("says what each change did, by name", () => {
    expect(
      describeFolderEdits([ROW], [
        { op: "mergeFolders", rowId: "g", into: "c", from: ["c2"] },
        { op: "removeFolder", rowId: "g", folderId: "x" },
        { op: "renameRow", rowId: "gone", title: "x" },
      ])
    ).toEqual(["Merged “Comedies” into “Comedy” in “Genres”", "Removed “Misc” from “Genres”"]);
  });

  it("applies the changes before the new folders, so a split replaces the folder it splits", () => {
    const next = applyFolderSuggestion([ROW], {
      summary: "",
      rows: [],
      additions: [{ rowId: "g", folders: [{ id: "k", title: "Kids comedies", sources: [] }] }],
      edits: [{ op: "removeFolder", rowId: "g", folderId: "c2" }],
    });
    expect(next[0]!.folders.map((f) => f.title)).toEqual(["Comedy", "Misc", "Action", "Kids comedies"]);
  });
});

describe("coverBatches", () => {
  it("asks for the new folders without a cover, by row, at most twelve a request", () => {
    const many = Array.from({ length: 14 }, (_, n) => ({ id: `m${n}`, title: `Folder ${n}`, sources: [] }));
    const suggestion: HomeFoldersSuggestion = {
      summary: "",
      rows: [{ id: "s", title: "Lots", folders: [...many, { id: "c", title: "Has one", coverImageUrl: "https://x/c.jpg", sources: [] }] }],
      additions: [{ rowId: "g", folders: [{ id: "h", title: " Horror ", sources: [] }] }, { rowId: "gone", folders: [{ id: "z", title: "Z", sources: [] }] }],
    };
    expect(coverBatches([GENRES], suggestion).map((b) => [b.rowTitle, b.folders.length])).toEqual([
      ["Lots", 12],
      ["Lots", 2],
      ["Genres", 1],
    ]);
    expect(coverBatches([GENRES], suggestion)[2]!.folders).toEqual([{ id: "h", title: "Horror" }]);
  });
});

describe("HomeFoldersAssistant", () => {
  it("builds folders from the request as an unsaved edit, lists what it made, and can undo it", async () => {
    suggestHomeFolders.mockResolvedValue(SUGGESTION);
    const onRows = vi.fn();
    render(<Harness initial={[GENRES]} onRows={onRows} />);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "My streaming services" }));
    expect(screen.getByRole("textbox")).toHaveValue("A row with a folder for each streaming service I use, wide tiles.");
    await user.click(screen.getByRole("button", { name: /Build folders/ }));

    expect(suggestHomeFolders).toHaveBeenCalledWith(PROFILE_ID, expect.stringContaining("streaming service"), [
      { id: "g", title: "Genres", folders: [{ id: "a", title: "Action", sources: [] }] },
    ]);
    await waitFor(() => expect(onRows).toHaveBeenCalledTimes(1));
    expect(onRows.mock.calls[0]![0].map((row: Collection) => row.title)).toEqual(["Genres", "Streaming"]);
    expect(screen.getByText(/Made a streaming row and added Horror\. Nothing is saved until you press Save\./)).toBeInTheDocument();
    const made = screen.getByRole("list", { name: "What was made" });
    expect(made).toHaveTextContent("New row “Streaming”");
    expect(made).toHaveTextContent("Films on Netflix · most popular first");
    expect(made).toHaveTextContent("Added to “Genres”");
    expect(screen.getByRole("link", { name: "Home rows" })).toHaveAttribute("href", `/tv?section=tv-home&profile=${PROFILE_ID}`);

    await user.click(screen.getByRole("button", { name: /Undo suggestion/ }));
    expect(onRows).toHaveBeenLastCalledWith([GENRES]);
    expect(screen.queryByRole("list", { name: "What was made" })).not.toBeInTheDocument();
  });

  it("then finds covers for the new folders, fitting each tile, as part of the same edit", async () => {
    suggestHomeFolders.mockResolvedValue(SUGGESTION);
    suggestFolderCovers.mockImplementation(async (_profile, folders) => ({
      covers: folders.map((f) => ({ id: f.id, candidates: f.id === "n" ? [ART("Stranger Things")] : [] })),
    }));
    const onRows = vi.fn();
    render(<Harness initial={[GENRES]} onRows={onRows} />);
    const user = userEvent.setup();
    await user.type(await screen.findByRole("textbox"), "streaming");
    await user.click(screen.getByRole("button", { name: /Build folders/ }));

    expect(await screen.findByText(/Found covers for 1 of 2 new folders\. Use Fill missing covers/)).toBeInTheDocument();
    expect(suggestFolderCovers).toHaveBeenCalledWith(PROFILE_ID, [{ id: "n", title: "Netflix" }], "Streaming");
    expect(suggestFolderCovers).toHaveBeenCalledWith(PROFILE_ID, [{ id: "h", title: "Horror" }], "Genres");
    const covered = onRows.mock.lastCall![0] as Collection[];
    // The Netflix tile is wide, so it takes the backdrop.
    expect(folderOf(covered, "n")?.coverImageUrl).toBe("https://img/Stranger Things-b.jpg");
    expect(folderOf(covered, "h")?.coverImageUrl).toBeUndefined();

    // Undo takes the covers away with the folders.
    await user.click(screen.getByRole("button", { name: /Undo suggestion/ }));
    expect(onRows).toHaveBeenLastCalledWith([GENRES]);
  });

  it("finds no covers when that is unticked, and says when finding them failed", async () => {
    suggestHomeFolders.mockResolvedValue(SUGGESTION);
    const onRows = vi.fn();
    render(<Harness initial={[GENRES]} onRows={onRows} />);
    const user = userEvent.setup();
    await user.type(await screen.findByRole("textbox"), "streaming");
    await user.click(screen.getByRole("checkbox", { name: "Find covers too" }));
    await user.click(screen.getByRole("button", { name: /Build folders/ }));
    await waitFor(() => expect(onRows).toHaveBeenCalledTimes(1));
    expect(suggestFolderCovers).not.toHaveBeenCalled();

    await user.click(screen.getByRole("checkbox", { name: "Find covers too" }));
    suggestFolderCovers.mockRejectedValue(new ApiError("Finding artwork needs a TMDB key.", 409, "tmdb_not_configured"));
    await user.click(screen.getByRole("button", { name: /Build folders/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Finding artwork needs a TMDB key. Use Fill missing covers");
    // The folders are kept all the same.
    expect((onRows.mock.lastCall![0] as Collection[]).map((row) => row.title)).toContain("Streaming");
  });

  it("sends each folder's sources in words, and lists the changes a tidy-up made", async () => {
    const withSource: Collection = {
      ...GENRES,
      folders: [{ id: "a", title: "Action", sources: [{ provider: "tmdb", tmdbSourceType: "DISCOVER", mediaType: "MOVIE", filters: { withGenres: "28" } }] }],
    };
    suggestHomeFolders.mockResolvedValue({
      summary: "Gave Action a clearer name.",
      rows: [],
      additions: [],
      edits: [{ op: "renameFolder", rowId: "g", folderId: "a", title: "Action films" }],
    });
    const onRows = vi.fn();
    render(<Harness initial={[withSource]} onRows={onRows} />);
    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Tidy my folders" }));
    await user.click(screen.getByRole("button", { name: /Build folders/ }));
    expect(suggestHomeFolders.mock.calls[0]![2]).toEqual([
      { id: "g", title: "Genres", folders: [{ id: "a", title: "Action", sources: ["TMDB movies: Action"] }] },
    ]);
    expect(await screen.findByRole("list", { name: "What was changed" })).toHaveTextContent("Renamed “Action” to “Action films” in “Genres”");
    expect(screen.queryByRole("list", { name: "What was made" })).not.toBeInTheDocument();
    expect((onRows.mock.lastCall![0] as Collection[])[0]!.folders[0]!.title).toBe("Action films");
    // Nothing new, so no covers to find.
    expect(suggestFolderCovers).not.toHaveBeenCalled();
  });

  it("says so when nothing could be made, and changes nothing", async () => {
    suggestHomeFolders.mockResolvedValue({ summary: "Couldn't make “Anime”: TMDB lists no “Foo” service in US. Nothing was made.", rows: [], additions: [] });
    const onRows = vi.fn();
    render(<Harness initial={[GENRES]} onRows={onRows} />);
    await userEvent.setup().click(await screen.findByRole("button", { name: "Suggest some" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Nothing was made.");
    expect(onRows).not.toHaveBeenCalled();
  });

  it("points to the AI settings when no provider is set up", async () => {
    getAiConfig.mockResolvedValue({ configured: false } as never);
    render(<Harness initial={[]} onRows={vi.fn()} />);
    expect(await screen.findByRole("link", { name: "Settings › AI recommendations" })).toBeInTheDocument();

    getAiConfig.mockResolvedValue({ configured: true } as never);
    suggestHomeFolders.mockRejectedValue(new ApiError("Set up an AI provider in Settings › AI recommendations first.", 409, "ai_not_configured"));
    render(<Harness initial={[]} onRows={vi.fn()} />);
    await userEvent.setup().click(await screen.findByRole("button", { name: "Suggest some" }));
    expect(await screen.findAllByRole("link", { name: "Settings › AI recommendations" })).toHaveLength(2);
  });
});
