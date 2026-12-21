import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Collection, HomeFoldersSuggestion } from "../../api";
import { HomeFoldersAssistant, applyFolderSuggestion } from "./HomeFoldersAssistant";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getAiConfig: vi.fn(), suggestHomeFolders: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getAiConfig = vi.mocked(api.getAiConfig);
const suggestHomeFolders = vi.mocked(api.suggestHomeFolders);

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
});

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
      { id: "g", title: "Genres", folders: ["Action"] },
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
