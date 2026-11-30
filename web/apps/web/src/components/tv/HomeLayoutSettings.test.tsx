import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { HomeLayoutSettings } from "./HomeLayoutSettings";
import type { HomeRow } from "../../api";

const PROFILE = { id: "11111111-1111-4111-8111-111111111111", name: "Alex", hasPin: false };

vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: PROFILE }) }));

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getHomeLayout: vi.fn(), saveHomeLayout: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getHomeLayout = vi.mocked(api.getHomeLayout);
const saveHomeLayout = vi.mocked(api.saveHomeLayout);

const row = (over: Partial<HomeRow>): HomeRow => ({
  key: "builtin:continue_watching",
  title: "Continue Watching",
  hidden: false,
  source: "builtin",
  addonName: null,
  type: null,
  available: true,
  ...over,
});

const ROWS = [
  row({}),
  row({ key: "addon:com.cinemeta:movie:top", title: "Popular", source: "addon", addonName: "Cinemeta", type: "movie" }),
  row({ key: "list:l1", title: "Watchlist", source: "list" }),
];

async function renderLayout() {
  render(<HomeLayoutSettings />);
  await waitFor(() => expect(screen.queryByText("Loading Home rows…")).not.toBeInTheDocument());
}

describe("HomeLayoutSettings", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getHomeLayout.mockResolvedValue({ rows: ROWS, version: 3, updatedAt: null });
  });

  it("saves a new order and hidden rows against the version it loaded", async () => {
    saveHomeLayout.mockImplementation(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 4,
      updatedAt: "2026-10-26T12:00:00Z",
    }));
    await renderLayout();

    expect(screen.getByRole("button", { name: /Save layout/ })).toBeDisabled();
    await userEvent.click(screen.getByRole("button", { name: "Move Watchlist up" }));
    await userEvent.click(screen.getByRole("switch", { name: "Show Popular on Home" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    expect(saveHomeLayout).toHaveBeenCalledWith(
      PROFILE.id,
      [
        { key: "builtin:continue_watching", hidden: false, title: "Continue Watching" },
        { key: "list:l1", hidden: false, title: "Watchlist" },
        { key: "addon:com.cinemeta:movie:top", hidden: true, title: "Popular" },
      ],
      3
    );
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  it("merges its edits onto a layout the TV saved in between", async () => {
    saveHomeLayout.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    saveHomeLayout.mockImplementationOnce(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 5,
      updatedAt: null,
    }));
    await renderLayout();
    // Meanwhile the TV hid Popular.
    getHomeLayout.mockResolvedValue({ rows: [ROWS[0]!, { ...ROWS[1]!, hidden: true }, ROWS[2]!], version: 4, updatedAt: null });

    await userEvent.click(screen.getByRole("button", { name: "Move Watchlist up" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(2));
    expect(saveHomeLayout.mock.calls[1]).toEqual([
      PROFILE.id,
      [
        { key: "builtin:continue_watching", hidden: false, title: "Continue Watching" },
        { key: "list:l1", hidden: false, title: "Watchlist" },
        { key: "addon:com.cinemeta:movie:top", hidden: true, title: "Popular" },
      ],
      4,
    ]);
    expect(await screen.findByText(/Saved\./)).toBeInTheDocument();
  });

  it("asks when the same row changed on both sides, keeping the edits until then", async () => {
    saveHomeLayout.mockRejectedValueOnce(new ApiError("changed", 412, "version_conflict"));
    saveHomeLayout.mockImplementationOnce(async (_profileId, rows) => ({
      rows: rows.map((r) => ({ ...ROWS.find((x) => x.key === r.key)!, hidden: r.hidden })),
      version: 5,
      updatedAt: null,
    }));
    await renderLayout();
    // Meanwhile the TV moved Watchlist to the top.
    getHomeLayout.mockResolvedValue({ rows: [ROWS[2]!, ROWS[0]!, ROWS[1]!], version: 4, updatedAt: null });

    await userEvent.click(screen.getByRole("button", { name: "Move Popular up" }));
    await userEvent.click(screen.getByRole("button", { name: /Save layout/ }));

    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("The order of the rows");
    expect(saveHomeLayout).toHaveBeenCalledTimes(1);
    expect(within(screen.getByRole("list", { name: "Home rows" })).getAllByRole("listitem").map((li) => li.textContent)).toEqual([
      expect.stringContaining("Popular"),
      expect.stringContaining("Continue Watching"),
      expect.stringContaining("Watchlist"),
    ]);

    await userEvent.click(screen.getByRole("button", { name: "Take theirs" }));
    await waitFor(() => expect(saveHomeLayout).toHaveBeenCalledTimes(2));
    expect(saveHomeLayout.mock.calls[1]![1].map((r) => r.key)).toEqual(["list:l1", "builtin:continue_watching", "addon:com.cinemeta:movie:top"]);
    expect(saveHomeLayout.mock.calls[1]![2]).toBe(4);
  });

  it("marks a row it can't reach but keeps it", async () => {
    getHomeLayout.mockResolvedValue({
      rows: [row({ key: "addon:gone:movie:x", title: "Old row", source: "addon", available: false })],
      version: 1,
      updatedAt: null,
    });
    await renderLayout();
    expect(screen.getByText("Old row")).toBeInTheDocument();
    expect(screen.getByText("Not reachable from here")).toBeInTheDocument();
  });
});
