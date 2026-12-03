import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { DEFAULT_RANKING_RULES, type RankingRules } from "@fetch/shared/tv-settings";
import { RankingRulesEditor } from "./RankingRulesEditor";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getProfiles: vi.fn(), getTvSettings: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getProfiles = vi.mocked(api.getProfiles);
const getTvSettings = vi.mocked(api.getTvSettings);

const ME = "11111111-1111-4111-8111-111111111111";
const SAM = { id: "22222222-2222-4222-8222-222222222222", name: "Sam", hasPin: false };
const KID = { id: "33333333-3333-4333-8333-333333333333", name: "Kid", hasPin: true };

let latest: RankingRules = DEFAULT_RANKING_RULES;

function Harness({ initial = DEFAULT_RANKING_RULES }: { initial?: RankingRules }) {
  const [rules, setRules] = useState(initial);
  latest = rules;
  return <RankingRulesEditor rules={rules} onChange={setRules} profileId={ME} />;
}

describe("RankingRulesEditor", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    latest = DEFAULT_RANKING_RULES;
  });

  it("groups every rule under Prefer, Require, Exclude and Limits", () => {
    render(<Harness />);
    for (const title of ["Prefer", "Require", "Exclude", "Limits"]) {
      expect(screen.getByRole("region", { name: title })).toBeInTheDocument();
    }
    expect(screen.getByLabelText("Never below")).toHaveValue("UNKNOWN");
    expect(screen.getByLabelText("Release groups to prefer")).toBeInTheDocument();
    expect(screen.getByLabelText("Per source")).toBeInTheDocument();
  });

  it("shows a resolution it doesn't know as it is, not as the first option (#1033)", () => {
    render(<Harness initial={{ ...DEFAULT_RANKING_RULES, preferredResolution: "SD_240", minResolution: "SD_240" }} />);
    const aim = screen.getByLabelText<HTMLSelectElement>("Aim for");
    expect(aim).toHaveValue("SD_240");
    expect(aim.selectedOptions[0]?.textContent).toBe("SD_240");
    expect(screen.getByLabelText("Never below")).toHaveValue("SD_240");
    // Known values add no extra option.
    expect(within(screen.getByLabelText("Never above")).queryByText("SD_240")).toBeNull();
  });

  it("adds release groups as chips, and takes one off", async () => {
    render(<Harness />);
    const input = screen.getByLabelText("Release groups to prefer");
    await userEvent.type(input, "FLUX,NTb{Enter}");
    expect(latest.preferredReleaseGroups).toEqual(["FLUX", "NTb"]);
    await userEvent.type(input, "flux{Enter}");
    expect(latest.preferredReleaseGroups).toEqual(["FLUX", "NTb"]);
    await userEvent.click(screen.getByRole("button", { name: "Remove FLUX from Release groups to prefer" }));
    expect(latest.preferredReleaseGroups).toEqual(["NTb"]);
  });

  it("orders preferred codecs, most wanted first", async () => {
    render(<Harness />);
    await userEvent.click(screen.getByRole("button", { name: "Add HEVC to Video codecs, most wanted first" }));
    await userEvent.click(screen.getByRole("button", { name: "Add AV1 to Video codecs, most wanted first" }));
    expect(latest.preferredCodecs).toEqual(["HEVC", "AV1"]);
    await userEvent.click(screen.getByRole("button", { name: "Move AV1 up" }));
    expect(latest.preferredCodecs).toEqual(["AV1", "HEVC"]);
  });

  it("sets exclusions and limits", async () => {
    render(<Harness />);
    const exclude = screen.getByRole("region", { name: "Exclude" });
    const sources = within(exclude).getByRole("group", { name: "Sources" });
    await userEvent.click(within(sources).getByLabelText("CAM"));
    expect(latest.excludedSources).toEqual(["CAM"]);
    const limit = screen.getByLabelText("In all");
    await userEvent.clear(limit);
    await userEvent.type(limit, "25{Enter}");
    expect(latest.maxResults).toBe(25);
  });

  it("imports pasted rules and says what it left out", async () => {
    render(<Harness />);
    await userEvent.click(screen.getByRole("button", { name: /Import/ }));
    await userEvent.click(screen.getByLabelText("Paste exported rules"));
    await userEvent.paste(JSON.stringify({ minResolution: "FHD_1080", bogus: 1 }));
    await userEvent.click(screen.getByRole("button", { name: "Import pasted rules" }));
    expect(latest.minResolution).toBe("FHD_1080");
    expect(screen.getByText(/Left out what the TV can't read: bogus/)).toBeInTheDocument();
  });

  it("copies another profile's rules, and explains a locked one", async () => {
    getProfiles.mockResolvedValue({ profiles: [{ id: ME, name: "Me", hasPin: false }, SAM, KID] });
    getTvSettings.mockImplementation(async (id) => {
      if (id === KID.id) throw new ApiError("locked", 401);
      return {
        settings: { features: { player_settings: { stream_ranking_rules: { type: "string", value: JSON.stringify({ exclude3d: false }) } } } },
        version: 1,
        updatedAt: null,
      };
    });
    render(<Harness />);
    await userEvent.click(screen.getByRole("button", { name: /Copy from another profile/ }));
    const select = await screen.findByLabelText("Profile");
    expect(within(select).queryByText("Me")).not.toBeInTheDocument();

    await userEvent.selectOptions(select, KID.id);
    await userEvent.click(screen.getByRole("button", { name: "Copy their rules" }));
    expect(await screen.findByText(/Kid has a PIN/)).toBeInTheDocument();

    await userEvent.selectOptions(select, SAM.id);
    await userEvent.click(screen.getByRole("button", { name: "Copy their rules" }));
    await waitFor(() => expect(latest.exclude3d).toBe(false));
    expect(getTvSettings).toHaveBeenLastCalledWith(SAM.id);
  });
});
