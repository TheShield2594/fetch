import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { runtimeConfig } from "../../api/runtime";
import { csvRecords, DataSettings, previewHistoryCsv, previewJsonExport, slugify } from "./DataSettings";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return {
    ...actual,
    api: {
      refreshAllMetadata: vi.fn(),
      exportData: vi.fn(),
      importData: vi.fn(),
      importCsv: vi.fn(),
      importExternal: vi.fn(),
      clearProfileData: vi.fn(),
    },
  };
});
const accountDataMock = vi.hoisted(() => ({
  exportAccount: vi.fn(),
  previewAccountImport: vi.fn(),
  importAccount: vi.fn(),
}));
// Onto the module's own object, so downloadAccountExport calls the mock too.
vi.mock("../../api/accountData", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api/accountData")>();
  Object.assign(actual.accountDataApi, accountDataMock);
  return actual;
});
vi.mock("../../hooks/useAccount", () => ({ useAccount: () => ({ account: null, isAdmin: false, refresh: () => {} }) }));
vi.mock("../../hooks/useProfile", () => ({ useProfile: () => ({ profile: { id: "p1", name: "Alex" } }) }));

const { api } = await import("../../api");

const EXPORT = {
  version: 1,
  exportedAt: "2026-11-01T00:00:00Z",
  profile: { name: "Alex" },
  lists: [
    {
      name: "Watchlist",
      kind: "watchlist",
      items: [
        { type: "movie", imdbId: "tt0111161", addedAt: "2026-10-01T00:00:00Z" },
        { type: "series", imdbId: "tt0903747", addedAt: "2026-10-02T00:00:00Z" },
        { type: "movie", imdbId: "tt0068646", addedAt: "2026-10-03T00:00:00Z" },
      ],
    },
  ],
  watchEvents: [
    { type: "movie", imdbId: "tt0111161", seriesImdbId: null, season: null, episode: null, watchedAt: "2026-10-04T00:00:00Z", plays: 1 },
    { type: "episode", imdbId: "tt0959621", seriesImdbId: "tt0903747", season: 1, episode: 1, watchedAt: "2026-10-05T00:00:00Z", plays: 1 },
  ],
  seriesProgress: [{ seriesImdbId: "tt0903747", lastSeason: 1, lastEpisode: 1, lastWatchedAt: "2026-10-05T00:00:00Z" }],
  ratings: [],
  playback: [
    { type: "movie", imdbId: "tt0068646", season: 0, episode: 0, progress: 0.4, positionSeconds: 2400, durationSeconds: 6000, pausedAt: "2026-10-06T00:00:00Z" },
  ],
};

const file = (contents: string, name: string, type: string) => new File([contents], name, { type });
const fileInputs = () => document.querySelectorAll<HTMLInputElement>('input[type="file"]');

beforeEach(() => {
  vi.clearAllMocks();
  vi.mocked(api.importData).mockResolvedValue({
    status: "ok",
    summary: { lists: 0, listItems: 3, watchEvents: 2, seriesProgress: 1, ratings: 0, playback: 1 },
  });
  vi.mocked(api.importCsv).mockResolvedValue({ status: "ok", summary: { imported: 2, skipped: 0 } });
  vi.mocked(api.clearProfileData).mockResolvedValue({
    cleared: { watchEvents: 12, seriesProgress: 3, playbackProgress: 2, ratings: 0 },
  });
});

describe("previews", () => {
  it("counts a Fetch export's contents", () => {
    expect(previewJsonExport(JSON.stringify(EXPORT))).toMatchObject({
      parts: ["1 list (3 titles)", "2 watch events", "1 series progress entry", "1 resume point"],
    });
  });

  it("refuses something that isn't a Fetch export", () => {
    expect(previewJsonExport("{nope")).toHaveProperty("error");
    expect(previewJsonExport(JSON.stringify({ version: 9 }))).toHaveProperty("error");
    expect(previewJsonExport(JSON.stringify({ ...EXPORT, lists: [null] }))).toHaveProperty("error");
  });

  it("counts settings and Home folders, and says the settings replace the profile's", () => {
    const settingsOnly = {
      ...EXPORT,
      lists: [],
      watchEvents: [],
      seriesProgress: [],
      playback: [],
      collections: [{ id: "c1" }],
      profile: { name: "Alex", settings: { avatarColorHex: "#ff0000" } },
    };
    expect(previewJsonExport(JSON.stringify(settingsOnly))).toMatchObject({
      parts: ["1 Home folder", "profile settings"],
      replacesSettings: true,
    });
  });

  it("reads a version 2 export and counts what it added", () => {
    const v2 = {
      ...EXPORT,
      version: 2,
      tags: [{ name: "cosy", createdAt: "2026-10-01T00:00:00Z", items: [] }],
      droppedShows: [{ imdbId: "tt0141842", droppedAt: "2026-10-01T00:00:00Z" }],
      tvSettings: { version: 1, features: {} },
      homeLayout: { rows: [{ key: "builtin:continue_watching", hidden: false }] },
    };
    expect(previewJsonExport(JSON.stringify(v2))).toMatchObject({
      parts: [
        "1 list (3 titles)",
        "2 watch events",
        "1 series progress entry",
        "1 resume point",
        "1 tag",
        "1 dropped show",
        "TV settings",
        "a Home layout",
      ],
      restoresTvDocuments: true,
    });
    expect(previewJsonExport(JSON.stringify({ ...v2, tvSettings: null, homeLayout: null }))).toMatchObject({
      restoresTvDocuments: false,
    });
  });

  it("counts CSV rows the way the server parses them, quoted line breaks included", () => {
    expect(csvRecords('a,b\n"x\ny",2\n\n3,4\r\n')).toEqual([["a", "b"], ["x\ny", "2"], ["3", "4"]]);
    expect(previewHistoryCsv("imdbId,type,watchedAt\ntt1,movie,2026-01-01\n")).toEqual({ rows: 1 });
    expect(previewHistoryCsv("title,year\nX,2000")).toHaveProperty("error");
  });

  it("makes a file name from a profile name", () => {
    expect(slugify("Alex's Profile!")).toBe("alexs-profile");
  });
});

describe("DataSettings", () => {
  it("names the profile an export covers", () => {
    render(<DataSettings />);
    expect(screen.getByText("Export Alex")).toBeInTheDocument();
    expect(screen.getByText(/covers this profile only/)).toBeInTheDocument();
  });

  it("shows what a JSON export holds and imports only once confirmed", async () => {
    const user = userEvent.setup();
    render(<DataSettings />);

    await user.upload(fileInputs()[0]!, file(JSON.stringify(EXPORT), "backup.json", "application/json"));

    const review = await screen.findByRole("alertdialog", { name: "Import backup.json?" });
    expect(review).toHaveTextContent("2 watch events");
    expect(review).toHaveTextContent(/never deletes anything/);
    expect(api.importData).not.toHaveBeenCalled();

    await user.click(screen.getByRole("button", { name: "Import" }));
    await waitFor(() => expect(api.importData).toHaveBeenCalled());
    expect(await screen.findByText(/Imported 2 watch events/)).toBeInTheDocument();
  });

  it("reports what a version 2 import restored", async () => {
    vi.mocked(api.importData).mockResolvedValue({
      status: "ok",
      summary: {
        lists: 0,
        listItems: 3,
        watchEvents: 2,
        seriesProgress: 1,
        ratings: 0,
        playback: 0,
        tags: 1,
        taggedItems: 4,
        droppedShows: 2,
        tvSettings: true,
        homeLayout: false,
      },
    });
    const user = userEvent.setup();
    render(<DataSettings />);

    await user.upload(
      fileInputs()[0]!,
      file(JSON.stringify({ ...EXPORT, version: 2, tvSettings: { version: 1 } }), "backup.json", "application/json")
    );
    const review = await screen.findByRole("alertdialog", { name: "Import backup.json?" });
    expect(review).toHaveTextContent(/only used if Alex doesn.t have its own yet/);

    await user.click(screen.getByRole("button", { name: "Import" }));
    expect(await screen.findByText(/4 tagged titles, 2 dropped shows, TV settings$/)).toBeInTheDocument();
  });

  it("discards a previewed file on Cancel, and says when a file can't be read", async () => {
    const user = userEvent.setup();
    render(<DataSettings />);

    await user.upload(fileInputs()[1]!, file("imdbId,type,watchedAt\ntt1,movie,2026-01-01\n", "h.csv", "text/csv"));
    expect(await screen.findByRole("alertdialog")).toHaveTextContent("1 row of watch history");
    await user.click(screen.getByRole("button", { name: "Cancel" }));
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
    expect(api.importCsv).not.toHaveBeenCalled();

    await user.upload(fileInputs()[0]!, file("not json", "bad.json", "application/json"));
    expect(await screen.findByRole("alert")).toHaveTextContent(/isn't valid JSON/);
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
  });

  it("returns focus to the button that opened the review when it is cancelled", async () => {
    const user = userEvent.setup();
    render(<DataSettings />);

    await user.click(screen.getByRole("button", { name: "Clear ratings" }));
    const review = screen.getByRole("alertdialog", { name: /clear alex's ratings/i });
    expect(within(review).getByRole("button", { name: "Cancel" })).toHaveFocus();
    await user.click(within(review).getByRole("button", { name: "Cancel" }));

    // Not the first control in the row ("Clear watch history"), but the one it came from.
    await waitFor(() => expect(screen.getByRole("button", { name: "Clear ratings" })).toHaveFocus());
  });

  it("clears watch history after confirming, and says how much went", async () => {
    const user = userEvent.setup();
    render(<DataSettings />);

    await user.click(screen.getByRole("button", { name: "Clear watch history" }));
    expect(screen.getByRole("alertdialog", { name: "Clear Alex's watch history?" })).toHaveTextContent(/Lists and settings stay/);
    expect(api.clearProfileData).not.toHaveBeenCalled();
    await user.click(screen.getByRole("button", { name: "Clear watch history" }));

    await waitFor(() => expect(api.clearProfileData).toHaveBeenCalledWith({ history: true }));
    expect(await screen.findByRole("status")).toHaveTextContent("Cleared 12 watch events and 2 resume points.");
  });

  describe("all profiles", () => {
    const ACCOUNT_FILE = { kind: "account", version: 2, exportedAt: "2026-12-01T00:00:00Z", profiles: [EXPORT], skipped: [] };
    const PREVIEW = {
      kind: "account",
      entries: [
        { index: 0, name: "Alex", isKidsProfile: false, match: { id: "p1", name: "Alex" }, blocked: null },
        { index: 1, name: "Robin", isKidsProfile: false, match: null, blocked: null },
        { index: 2, name: "Kid", isKidsProfile: false, match: { id: "p2", name: "Kid" }, blocked: "kids_target" },
      ],
      skipped: ["Sam"],
      canCreateProfiles: true,
      profiles: [
        { id: "p1", name: "Alex", isKidsProfile: false, locked: false },
        { id: "p2", name: "Kid", isKidsProfile: true, locked: false },
        { id: "p3", name: "Sam", isKidsProfile: false, locked: true },
      ],
    };

    it("exports every profile and names the ones left out for their PIN", async () => {
      accountDataMock.exportAccount.mockResolvedValue({ ...ACCOUNT_FILE, skipped: [{ name: "Sam" }] });
      const createObjectURL = vi.fn(() => "blob:x");
      Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
      const click = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.click(screen.getByRole("button", { name: "Export all profiles" }));

      expect(await screen.findByRole("status")).toHaveTextContent(
        "Exported 1 profile. Left out because their PIN wasn't entered on this browser: Sam."
      );
      expect(click).toHaveBeenCalled();
      expect((click.mock.contexts[0] as HTMLAnchorElement).download).toMatch(/^fetch-export-account-\d{4}-\d{2}-\d{2}\.json$/);
      click.mockRestore();
    });

    it("reviews an account file before importing, with blocked rows explained and left out", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      accountDataMock.importAccount.mockResolvedValue({
        status: "imported",
        profiles: [
          {
            entryIndex: 0,
            name: "Alex",
            status: "imported",
            profileId: "p1",
            profileName: "Alex",
            created: false,
            summary: { lists: 0, listItems: 3, watchEvents: 2, seriesProgress: 1, ratings: 0 },
          },
          {
            entryIndex: 1,
            name: "Robin",
            status: "imported",
            profileId: "p9",
            profileName: "Robin",
            created: true,
            summary: { lists: 0, listItems: 0, watchEvents: 1, seriesProgress: 0, ratings: 1 },
          },
        ],
      });
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));

      const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
      expect(accountDataMock.previewAccountImport).toHaveBeenCalledWith(ACCOUNT_FILE);
      expect(review).toHaveTextContent("Not in the file, for their PIN: Sam.");
      expect(within(review).getByRole("combobox", { name: "Import Alex into" })).toHaveValue("p1");
      expect(within(review).getByRole("combobox", { name: "Import Robin into" })).toHaveValue("new");
      const kid = within(review).getByRole("combobox", { name: "Import Kid into" });
      expect(kid).toHaveValue("skip");
      expect(review).toHaveTextContent("Kid is a kids profile, so it can't take a grown-up's lists and history.");
      // A kids profile and a locked one can't be picked for a grown-up's entry.
      expect(within(kid).getByRole("option", { name: "Kid (kids profile)" })).toBeDisabled();
      expect(within(kid).getByRole("option", { name: "Sam (PIN not entered)" })).toBeDisabled();
      expect(accountDataMock.importAccount).not.toHaveBeenCalled();

      await user.click(within(review).getByRole("button", { name: "Import" }));

      expect(accountDataMock.importAccount).toHaveBeenCalledWith(ACCOUNT_FILE, [
        { entryIndex: 0, targetProfileId: "p1", importKey: expect.any(String) },
        { entryIndex: 1, targetProfileId: "new", importKey: expect.any(String) },
      ]);
      const result = await screen.findByRole("status");
      expect(result).toHaveTextContent("Alex into Alex: 2 watch events, 3 list items, 0 ratings");
      expect(result).toHaveTextContent("Robin into a new profile, Robin: 1 watch event, 0 list items, 1 rating");
    });

    const IMPORTED_ALEX = {
      entryIndex: 0,
      name: "Alex",
      status: "imported",
      profileId: "p1",
      profileName: "Alex",
      created: false,
      summary: { lists: 0, listItems: 3, watchEvents: 2, seriesProgress: 1, ratings: 0 },
    };

    it("opens the review of the file picked last, whichever preview answers first", async () => {
      let answerFirst: (value: unknown) => void = () => {};
      const second = { ...PREVIEW, entries: [{ ...PREVIEW.entries[1], index: 0 }] };
      accountDataMock.previewAccountImport
        .mockImplementationOnce(() => new Promise((resolve) => (answerFirst = resolve)))
        .mockResolvedValueOnce(second);
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "first.json", "application/json"));
      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "second.json", "application/json"));
      await screen.findByRole("alertdialog", { name: "Import second.json?" });

      answerFirst(PREVIEW);
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(screen.queryByRole("alertdialog", { name: "Import first.json?" })).not.toBeInTheDocument();
      expect(screen.getByRole("alertdialog", { name: "Import second.json?" })).toBeInTheDocument();
    });

    it("ignores a file whose read finishes after a later pick", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      let finishFirstRead: (text: string) => void = () => {};
      const slow = file("", "first.json", "application/json");
      slow.text = () => new Promise<string>((resolve) => (finishFirstRead = resolve));
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, slow);
      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "second.json", "application/json"));
      await screen.findByRole("alertdialog", { name: "Import second.json?" });

      finishFirstRead(JSON.stringify(ACCOUNT_FILE));
      await new Promise((resolve) => setTimeout(resolve, 0));
      expect(accountDataMock.previewAccountImport).toHaveBeenCalledTimes(1);
      expect(screen.queryByRole("alertdialog", { name: "Import first.json?" })).not.toBeInTheDocument();
      expect(screen.getByRole("alertdialog", { name: "Import second.json?" })).toBeInTheDocument();
    });

    it("starts each file's review from its own matches", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "a.json", "application/json"));
      const first = await screen.findByRole("alertdialog", { name: "Import a.json?" });
      await user.selectOptions(within(first).getByRole("combobox", { name: "Import Alex into" }), "skip");

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "b.json", "application/json"));
      const next = await screen.findByRole("alertdialog", { name: "Import b.json?" });
      expect(within(next).getByRole("combobox", { name: "Import Alex into" })).toHaveValue("p1");
    });

    it("keeps the file from being replaced while an account import runs", async () => {
      let finish: (value: unknown) => void = () => {};
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      accountDataMock.importAccount.mockImplementation(() => new Promise((resolve) => (finish = resolve)));
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));
      const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
      await user.click(within(review).getByRole("button", { name: "Import" }));

      expect(screen.getByRole("button", { name: "Import JSON export" })).toBeDisabled();
      expect(screen.getByRole("button", { name: "Import CSV history" })).toBeDisabled();
      expect(screen.getByRole("button", { name: "Import CSV" })).toBeDisabled();

      finish({ status: "imported", profiles: [IMPORTED_ALEX] });
      expect(await screen.findByRole("status")).toHaveTextContent("Alex into Alex");
      expect(screen.getByRole("button", { name: "Import JSON export" })).toBeEnabled();
    });

    it("asks for the file again once a review has been open longer than the server keeps import keys", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));
      const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
      const openedAt = Date.now();
      const now = vi.spyOn(Date, "now").mockReturnValue(openedAt + 24 * 60 * 60_000);
      try {
        await user.click(within(review).getByRole("button", { name: "Import" }));
      } finally {
        now.mockRestore();
      }

      expect(await within(review).findByText(/open too long to import safely/)).toBeInTheDocument();
      expect(accountDataMock.importAccount).not.toHaveBeenCalled();
    });

    it("leaves a name more than one profile could take for the person to place", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue({
        ...PREVIEW,
        entries: [{ index: 0, name: "Alex", isKidsProfile: false, match: null, blocked: "ambiguous" }],
      });
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));
      const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
      expect(within(review).getByRole("combobox", { name: "Import Alex into" })).toHaveValue("skip");
      expect(review).toHaveTextContent("More than one profile could take Alex. Pick the one it goes into.");
    });

    it("imports in the server's batch size, and a retry sends the same import keys", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue({ ...PREVIEW, maxEntriesPerImport: 1 });
      accountDataMock.importAccount
        .mockResolvedValueOnce({ status: "imported", profiles: [IMPORTED_ALEX] })
        // The second batch times out, though the server finished it.
        .mockRejectedValueOnce(new Error("Request timed out"))
        .mockResolvedValueOnce({ status: "imported", profiles: [{ ...IMPORTED_ALEX, alreadyImported: true }] })
        .mockResolvedValueOnce({
          status: "imported",
          profiles: [
            {
              entryIndex: 1,
              name: "Robin",
              status: "imported",
              profileId: "p9",
              profileName: "Robin",
              created: true,
              summary: { lists: 0, listItems: 0, watchEvents: 1, seriesProgress: 0, ratings: 1 },
              alreadyImported: true,
            },
          ],
        });
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));
      const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
      await user.click(within(review).getByRole("button", { name: "Import" }));
      expect(await within(review).findByText(/Importing again won't repeat the profiles that already went in/)).toBeInTheDocument();

      await user.click(within(review).getByRole("button", { name: "Import" }));
      const result = await screen.findByRole("status");
      expect(result).toHaveTextContent("Robin into a new profile, Robin: 1 watch event, 0 list items, 1 rating (already imported)");

      const batches = accountDataMock.importAccount.mock.calls.map(
        ([, mapping]) => mapping as Array<{ entryIndex: number; importKey: string }>
      );
      expect(batches.map((mapping) => mapping.map((row) => row.entryIndex))).toEqual([[0], [1], [0], [1]]);
      // The same key for an entry on every attempt, and each entry its own.
      expect(batches[2]![0]!.importKey).toBe(batches[0]![0]!.importKey);
      expect(batches[3]![0]!.importKey).toBe(batches[1]![0]!.importKey);
      expect(batches[0]![0]!.importKey).not.toBe(batches[1]![0]!.importKey);
      expect(batches[0]![0]!.importKey).toMatch(/^[0-9a-f]{32}$/);
    });

    it("sends no more batches once the profile changes during an import", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue({ ...PREVIEW, maxEntriesPerImport: 1 });
      accountDataMock.importAccount.mockImplementationOnce(async () => {
        // Someone else signs in while the first batch runs.
        runtimeConfig.setProfileId("someone-else");
        return { status: "imported", profiles: [IMPORTED_ALEX] };
      });
      const user = userEvent.setup();
      render(<DataSettings />);

      try {
        await user.upload(fileInputs()[0]!, file(JSON.stringify(ACCOUNT_FILE), "all.json", "application/json"));
        const review = await screen.findByRole("alertdialog", { name: "Import all.json?" });
        await user.click(within(review).getByRole("button", { name: "Import" }));
        expect(await within(review).findByText(/The profile changed while importing/)).toBeInTheDocument();
        expect(accountDataMock.importAccount).toHaveBeenCalledTimes(1);
      } finally {
        runtimeConfig.setProfileId("");
      }
    });

    it("sends the same import keys when the same file is picked again, and others for another file", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue(PREVIEW);
      // The first import times out with the server maybe still at work on it.
      accountDataMock.importAccount.mockRejectedValueOnce(new Error("Request timed out"));
      const user = userEvent.setup();
      render(<DataSettings />);
      const keysOf = (call: number) =>
        (accountDataMock.importAccount.mock.calls[call]![1] as Array<{ importKey: string }>).map((row) => row.importKey);
      const importFile = async (contents: unknown, name: string) => {
        await user.upload(fileInputs()[0]!, file(JSON.stringify(contents), name, "application/json"));
        const review = await screen.findByRole("alertdialog", { name: `Import ${name}?` });
        await user.click(within(review).getByRole("button", { name: "Import" }));
        return review;
      };

      const first = await importFile(ACCOUNT_FILE, "all.json");
      expect(await within(first).findByText(/Request timed out/)).toBeInTheDocument();
      await user.click(within(first).getByRole("button", { name: "Cancel" }));

      accountDataMock.importAccount.mockResolvedValue({ status: "imported", profiles: [] });
      await importFile(ACCOUNT_FILE, "all.json");
      await waitFor(() => expect(accountDataMock.importAccount).toHaveBeenCalledTimes(2));
      expect(keysOf(1)).toEqual(keysOf(0));

      await importFile({ ...ACCOUNT_FILE, exportedAt: "2026-12-09T00:00:00.000Z" }, "later.json");
      await waitFor(() => expect(accountDataMock.importAccount).toHaveBeenCalledTimes(3));
      expect(keysOf(2)[0]).not.toBe(keysOf(0)[0]);
    });

    it("opens no account review that was still loading when the file's review was cancelled", async () => {
      let answer: (value: unknown) => void = () => {};
      accountDataMock.previewAccountImport.mockImplementation(() => new Promise((resolve) => (answer = resolve)));
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(EXPORT), "backup.json", "application/json"));
      const single = await screen.findByRole("alertdialog", { name: "Import backup.json?" });
      await user.click(within(single).getByRole("button", { name: "Choose another profile for it" }));
      await user.click(within(single).getByRole("button", { name: "Cancel" }));

      await act(async () => answer({ ...PREVIEW, kind: "profile", entries: [PREVIEW.entries[0]], skipped: [] }));
      expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();
      expect(screen.queryByText("Reading the file…")).not.toBeInTheDocument();
    });

    it("keeps the single-profile flow, and can send the file through the account review", async () => {
      accountDataMock.previewAccountImport.mockResolvedValue({ ...PREVIEW, kind: "profile", entries: [PREVIEW.entries[0]], skipped: [] });
      const user = userEvent.setup();
      render(<DataSettings />);

      await user.upload(fileInputs()[0]!, file(JSON.stringify(EXPORT), "backup.json", "application/json"));
      const single = await screen.findByRole("alertdialog", { name: "Import backup.json?" });
      expect(single).toHaveTextContent("Importing adds it to Alex");
      expect(accountDataMock.previewAccountImport).not.toHaveBeenCalled();

      await user.click(within(single).getByRole("button", { name: "Choose another profile for it" }));

      expect(accountDataMock.previewAccountImport).toHaveBeenCalledWith(EXPORT);
      const review = await screen.findByRole("alertdialog", { name: "Import backup.json?" });
      expect(within(review).getByRole("combobox", { name: "Import Alex into" })).toBeInTheDocument();
    });
  });
});
