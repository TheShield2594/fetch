import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Collection, CollectionFolder } from "../../api";
import { FillMissingCovers, FolderCoverPicker, coverFor } from "./FolderCoverFinder";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));
vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { suggestFolderCovers: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const suggestFolderCovers = vi.mocked(api.suggestFolderCovers);

const MAD_MAX = { name: "Mad Max: Fury Road", year: 2015, type: "movie" as const, poster: "https://img/p.jpg", backdrop: "https://img/bg.jpg" };

const folder = (over: Partial<CollectionFolder> = {}): CollectionFolder => ({ id: "f1", title: "Action", ...over });

beforeEach(() => vi.clearAllMocks());

describe("coverFor", () => {
  it("takes the poster for a poster tile and the backdrop for wider ones, else whichever there is", () => {
    expect(coverFor(MAD_MAX, "POSTER")).toBe("https://img/p.jpg");
    expect(coverFor(MAD_MAX, "LANDSCAPE")).toBe("https://img/bg.jpg");
    expect(coverFor({ ...MAD_MAX, backdrop: null }, "SQUARE")).toBe("https://img/p.jpg");
  });
});

describe("FolderCoverPicker", () => {
  it("offers artwork for the folder's name and sets the one picked", async () => {
    suggestFolderCovers.mockResolvedValue({ covers: [{ id: "f1", candidates: [MAD_MAX] }] });
    const onPick = vi.fn();
    render(<FolderCoverPicker folder={folder({ tileShape: "LANDSCAPE" })} rowTitle="Genres" onPick={onPick} />);
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /Find a cover with AI/ }));
    expect(suggestFolderCovers).toHaveBeenCalledWith(PROFILE.id, [{ id: "f1", title: "Action" }], "Genres");
    await user.click(await screen.findByRole("button", { name: "Use artwork from Mad Max: Fury Road (2015)" }));
    expect(onPick).toHaveBeenCalledWith("https://img/bg.jpg");
  });

  it("says a failed TMDB lookup failed, rather than that nothing was found", async () => {
    suggestFolderCovers.mockResolvedValue({ covers: [{ id: "f1", candidates: [], lookupFailed: true }] });
    render(<FolderCoverPicker folder={folder()} rowTitle="" onPick={vi.fn()} />);
    await userEvent.setup().click(screen.getByRole("button", { name: /Find a cover with AI/ }));
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Couldn't look up artwork on TMDB");
    expect(alert).not.toHaveTextContent("No artwork found");
  });

  it("says when nothing was found, and passes on the server's reason for a failure", async () => {
    suggestFolderCovers.mockResolvedValueOnce({ covers: [{ id: "f1", candidates: [] }] });
    render(<FolderCoverPicker folder={folder()} rowTitle="" onPick={vi.fn()} />);
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /Find a cover with AI/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent("No artwork found for “Action”");

    suggestFolderCovers.mockRejectedValueOnce(new ApiError("Set up an AI provider in Settings › AI recommendations first.", 409, "ai_not_configured"));
    await user.click(screen.getByRole("button", { name: /Find a cover with AI/ }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Set up an AI provider");
  });
});

describe("FillMissingCovers", () => {
  const row = (folders: CollectionFolder[]): Collection => ({ id: "r1", title: "Genres", folders });

  it("fills only folders with no cover, and says how many it found", async () => {
    suggestFolderCovers.mockResolvedValue({
      covers: [
        { id: "f1", candidates: [MAD_MAX] },
        { id: "f3", candidates: [], lookupFailed: true },
      ],
    });
    const onChange = vi.fn();
    const collection = row([
      folder(),
      folder({ id: "f2", title: "Comedy", coverImageUrl: "https://mine.jpg" }),
      folder({ id: "f3", title: "Obscure" }),
    ]);
    render(<FillMissingCovers collection={collection} onChange={onChange} />);
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /Find covers for 2 folders without one/ }));
    expect(suggestFolderCovers).toHaveBeenCalledWith(PROFILE.id, [{ id: "f1", title: "Action" }, { id: "f3", title: "Obscure" }], "Genres");
    await waitFor(() => expect(onChange).toHaveBeenCalledTimes(1));
    const next = onChange.mock.calls[0]![0] as Collection;
    expect(next.folders.map((f) => f.coverImageUrl)).toEqual(["https://img/p.jpg", "https://mine.jpg", undefined]);
    expect(await screen.findByText(/Found covers for 1 of 2 folders\. TMDB couldn't be reached for 1 of them/)).toBeInTheDocument();
  });

  it("moves on to folders not tried yet, then offers to try them all again", async () => {
    suggestFolderCovers.mockResolvedValue({ covers: [] });
    const folders = Array.from({ length: 13 }, (_, i) => folder({ id: `f${i}`, title: `T${i}` }));
    render(<FillMissingCovers collection={row(folders)} onChange={vi.fn()} />);
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: /Find covers for 13 folders/ }));
    expect(suggestFolderCovers.mock.calls[0]![1]).toHaveLength(12);
    expect(await screen.findByText(/1 more not tried yet/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /Find covers for 1 folder without one/ }));
    expect(suggestFolderCovers.mock.calls[1]![1]).toEqual([{ id: "f12", title: "T12" }]);

    await user.click(await screen.findByRole("button", { name: /Try again for 13 folders/ }));
    expect(suggestFolderCovers.mock.calls[2]![1]).toHaveLength(12);
  });

  it("drops an answer that arrives after the row's settings closed", async () => {
    let answer!: (value: { covers: { id: string; candidates: (typeof MAD_MAX)[] }[] }) => void;
    suggestFolderCovers.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    const onChange = vi.fn();
    const { unmount } = render(<FillMissingCovers collection={row([folder()])} onChange={onChange} />);
    await userEvent.setup().click(screen.getByRole("button", { name: /Find covers for 1 folder/ }));
    unmount();
    answer({ covers: [{ id: "f1", candidates: [MAD_MAX] }] });
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(onChange).not.toHaveBeenCalled();
  });

  it("shows nothing when every folder has a cover", () => {
    const { container } = render(<FillMissingCovers collection={row([folder({ coverImageUrl: "https://x.jpg" })])} onChange={vi.fn()} />);
    expect(container).toBeEmptyDOMElement();
  });
});
