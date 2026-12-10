import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Profile } from "../api";
import type { SetupShare } from "../api/setupShares";
import { ShareSetupPage } from "./ShareSetupPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: { getProfiles: vi.fn() },
  };
});
vi.mock("../api/setupShares", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/setupShares")>()),
  setupSharesApi: {
    getSetupShareCandidates: vi.fn(),
    createSetupShare: vi.fn(),
    getSetupShares: vi.fn(),
    stopSetupShare: vi.fn(),
  },
}));

const { api, runtimeConfig } = await import("../api");
const { setupSharesApi } = await import("../api/setupShares");
const getProfiles = vi.mocked(api.getProfiles);
const getSetupShareCandidates = vi.mocked(setupSharesApi.getSetupShareCandidates);
const createSetupShare = vi.mocked(setupSharesApi.createSetupShare);
const getSetupShares = vi.mocked(setupSharesApi.getSetupShares);
const stopSetupShare = vi.mocked(setupSharesApi.stopSetupShare);

const SAM = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const LOCKED = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const KID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";

const profiles: Profile[] = [
  { id: SAM, name: "Sam", hasPin: false },
  { id: LOCKED, name: "Alex", hasPin: true },
  { id: KID, name: "Mia", hasPin: false, parental: { isKidsProfile: true, maxRating: null, allowUnrated: false } },
];

const share = (changes: Partial<SetupShare> = {}): SetupShare => ({
  id: "11111111-1111-4111-8111-111111111111",
  profileId: SAM,
  label: "Sam",
  addonCount: 1,
  hasSettings: true,
  createdAt: "2026-12-09T12:00:00.000Z",
  expiresAt: "2026-12-16T12:00:00.000Z",
  code: "ABCD-EFGH-JKMN",
  link: "https://fetch.example/shared/setup/ABCD-EFGH-JKMN?api=https%3A%2F%2Ffetch.example%2Fapi",
  ...changes,
});

function renderPage() {
  return render(
    <MemoryRouter initialEntries={["/share-setup"]}>
      <ShareSetupPage />
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  runtimeConfig.setProfileId(SAM);
  getProfiles.mockResolvedValue({ profiles });
  getSetupShareCandidates.mockResolvedValue({
    addons: [
      { id: "a1", name: "Cinemeta", manifestUrl: "https://v3-cinemeta.strem.io/manifest.json", enabled: true },
      { id: "a2", name: "Torrentio RD", manifestUrl: "https://torrentio.strem.fun/realdebrid=ABC123/manifest.json", enabled: true },
    ],
    hasSettings: true,
  });
  getSetupShares.mockResolvedValue({ shares: [] });
});

describe("ShareSetupPage", () => {
  it("leaves an addon with a key unticked and says why, and sends what was ticked", async () => {
    const user = userEvent.setup();
    createSetupShare.mockResolvedValue({ share: share() });
    getSetupShares.mockResolvedValueOnce({ shares: [] }).mockResolvedValue({ shares: [share()] });
    renderPage();

    const cinemeta = await screen.findByRole("checkbox", { name: /Cinemeta/ });
    const torrentio = screen.getByRole("checkbox", { name: /Torrentio RD/ });
    expect(cinemeta).toBeChecked();
    expect(torrentio).not.toBeChecked();
    expect(torrentio.closest("label")).toHaveTextContent("Has your personal key");
    expect(cinemeta.closest("label")).not.toHaveTextContent("Has your personal key");
    expect(getSetupShareCandidates).toHaveBeenCalledWith(SAM);
    // No addresses on screen, the sharer's own included.
    expect(screen.queryByText(/ABC123/)).toBeNull();

    await user.click(screen.getByRole("checkbox", { name: /Include my TV settings/ }));
    await user.type(screen.getByRole("textbox", { name: "Shared as" }), "The Smiths");
    await user.click(screen.getByRole("button", { name: "Make link" }));

    await waitFor(() =>
      expect(createSetupShare).toHaveBeenCalledWith(SAM, { addonIds: ["a1"], homeFolderIds: [], includeSettings: false, label: "The Smiths" })
    );
    expect(await screen.findByRole("textbox", { name: "Link to your setup" })).toHaveValue(share().link);
    expect(screen.getByText("ABCD-EFGH-JKMN")).toBeInTheDocument();
    expect(screen.getByText(/works on any Fetch website for 7 days/)).toBeInTheDocument();
    // The list of open links is read again.
    expect(await screen.findByRole("list", { name: "Open links" })).toHaveTextContent("Sam");
  });

  it("shares Home folder rows, every one ticked to start", async () => {
    const user = userEvent.setup();
    createSetupShare.mockResolvedValue({ share: share() });
    getSetupShareCandidates.mockResolvedValue({
      addons: [],
      hasSettings: false,
      homeFolders: [
        { id: "r1", title: "Studios", folderCount: 4 },
        { id: "r2", title: "Moods", folderCount: 1 },
      ],
    });
    renderPage();

    const studios = await screen.findByRole("checkbox", { name: /Studios/ });
    expect(studios.closest("label")).toHaveTextContent("4 folders");
    await user.click(screen.getByRole("checkbox", { name: /Moods/ }));
    await user.click(screen.getByRole("button", { name: "Make link" }));

    await waitFor(() =>
      expect(createSetupShare).toHaveBeenCalledWith(SAM, { addonIds: [], homeFolderIds: ["r1"], includeSettings: false })
    );
  });

  it("builds the link here when the server doesn't know its website's address", async () => {
    const user = userEvent.setup();
    createSetupShare.mockResolvedValue({ share: share({ link: null }) });
    renderPage();

    await screen.findByRole("checkbox", { name: /Cinemeta/ });
    await user.click(screen.getByRole("button", { name: "Make link" }));

    const field = await screen.findByRole("textbox", { name: "Link to your setup" });
    const url = new URL((field as HTMLInputElement).value);
    expect(url.origin).toBe(window.location.origin);
    expect(url.pathname).toBe("/shared/setup/ABCD-EFGH-JKMN");
    expect(url.searchParams.get("api")).toMatch(/^https?:\/\//);
  });

  it("offers no kids profile and no locked PIN profile to share from", async () => {
    renderPage();

    const select = await screen.findByRole("combobox", { name: "Share the setup of" });
    const options = within(select).getAllByRole("option");
    expect(options.map((o) => o.textContent)).toEqual(["Sam", "Alex (has a PIN)"]);
    expect(options[1]).toBeDisabled();
  });

  it("lists open links and stops one only once confirmed", async () => {
    const user = userEvent.setup();
    getSetupShares.mockResolvedValue({
      shares: [share({ label: "For Mum", addonCount: 3, hasSettings: false })],
    });
    stopSetupShare.mockResolvedValue(undefined);
    renderPage();

    const list = await screen.findByRole("list", { name: "Open links" });
    expect(list).toHaveTextContent("For Mum");
    expect(list).toHaveTextContent("3 addons");
    expect(list).toHaveTextContent("No TV settings");
    expect(within(list).getByRole("button", { name: "Copy link for For Mum" })).toBeInTheDocument();

    await user.click(within(list).getByRole("button", { name: "Stop sharing" }));
    expect(stopSetupShare).not.toHaveBeenCalled();
    // The row's own button gives way to the confirmation's.
    const confirm = screen.getByRole("alertdialog", { name: "Stop sharing For Mum?" });
    await user.click(within(confirm).getByRole("button", { name: "Stop sharing" }));
    await waitFor(() => expect(stopSetupShare).toHaveBeenCalledWith(share().id));
    expect(await screen.findByText("No links are open.")).toBeInTheDocument();
  });
});
