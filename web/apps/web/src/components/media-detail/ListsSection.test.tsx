import { render, screen } from "@testing-library/react";
import { act } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { CatalogList } from "../../api";
import { ListsSection } from "./ListsSection";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getLists: vi.fn() } };
});

vi.mock("../../api/listMembers", () => ({
  listMembersApi: { getSharedLists: vi.fn(), getItemListsWithShared: vi.fn() },
}));

const { api } = await import("../../api");
const { listMembersApi } = await import("../../api/listMembers");

const WATCHLIST: CatalogList = { id: "l-watch", name: "Watchlist", kind: "watchlist", itemCount: 0 };
const SHARED: CatalogList = {
  id: "l-shared",
  name: "Movie night",
  kind: "custom",
  itemCount: 1,
  role: "edit",
  owner: { profileId: "p-sam", name: "Sam" },
};

beforeEach(() => {
  vi.mocked(api.getLists).mockResolvedValue({ lists: [WATCHLIST] });
  vi.mocked(listMembersApi.getItemListsWithShared).mockResolvedValue({
    lists: [{ listId: SHARED.id, type: "movie" }],
  } as never);
});

// #1016: a slow answer for the shared lists doesn't hold the profile's own back.
describe("ListsSection with shared lists", () => {
  it("shows the profile's own lists before the shared ones arrive, then adds those", async () => {
    let answerShared!: (res: { lists: CatalogList[] }) => void;
    vi.mocked(listMembersApi.getSharedLists).mockReturnValue(
      new Promise((resolve) => {
        answerShared = resolve;
      })
    );

    render(<ListsSection imdbId="tt1" type="movie" name="Alien" initialListIds={[]} showToast={vi.fn()} />);

    expect(await screen.findByRole("button", { name: "Add Alien to Watchlist" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Remove from Movie night" })).not.toBeInTheDocument();

    await act(async () => answerShared({ lists: [SHARED] }));

    expect(await screen.findByRole("button", { name: "Remove from Movie night" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Add Alien to Watchlist" })).toBeInTheDocument();
  });
});
