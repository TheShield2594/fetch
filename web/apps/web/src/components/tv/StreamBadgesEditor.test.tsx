import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useState } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { type StreamBadgeRules } from "@fetch/shared/stream-badges";
import { StreamBadgesEditor } from "./StreamBadgesEditor";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { readBadgePack: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const readBadgePack = vi.mocked(api.readBadgePack);

const PACK = JSON.stringify({
  filters: [
    { name: "4K", pattern: "2160p", tagStyle: "filled", tagColor: "#FF0000AA" },
    { name: "Atmos", pattern: "(?i)atmos" },
    { name: "Remux", pattern: "REMUX" },
  ],
});

let latest: StreamBadgeRules = { imports: [] };

function Harness({ placement = "BOTTOM" }: { placement?: string }) {
  const [rules, setRules] = useState<StreamBadgeRules>({ imports: [] });
  latest = rules;
  return <StreamBadgesEditor rules={rules} onChange={(update) => setRules(update)} placement={placement} showFileSize showAddon />;
}

const preview = () => screen.getByRole("figure", { name: "Preview of a source on the TV" });

describe("StreamBadgesEditor", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    latest = { imports: [] };
  });

  it("imports a pack by address through the server and previews its badges", async () => {
    readBadgePack.mockResolvedValue({ url: "https://example.com/badges.json", body: PACK });
    render(<Harness />);
    await userEvent.type(screen.getByLabelText("Badge pack address"), "https://example.com/badges.json");
    await userEvent.click(screen.getByRole("button", { name: /Add pack/ }));

    expect(readBadgePack).toHaveBeenCalledWith("https://example.com/badges.json");
    expect(latest.imports).toHaveLength(1);
    expect(screen.getByText(/3 of 3 badges on/)).toBeInTheDocument();
    // The sample release name has 2160p, REMUX and Atmos.
    expect(within(preview()).getByText("Badges: 4K, Atmos, Remux", { exact: false })).toBeInTheDocument();
  });

  it("applies a fetched pack to the packs as they are when it arrives", async () => {
    let answer: (value: { url: string; body: string }) => void = () => {};
    readBadgePack.mockImplementation(() => new Promise((resolve) => (answer = resolve)));
    render(<Harness />);
    // A pasted pack with its first badge turned off, while the address import waits.
    await userEvent.type(screen.getByLabelText("Badge pack address"), "https://example.com/badges.json");
    await userEvent.click(screen.getByRole("button", { name: /Add pack/ }));
    await userEvent.click(screen.getByLabelText("Pasted JSON"));
    await userEvent.click(screen.getByLabelText("Badge pack JSON"));
    await userEvent.paste(PACK);
    await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
    await userEvent.click(screen.getByRole("button", { name: /^Pasted pack 1/ }));
    await userEvent.click(screen.getByRole("switch", { name: "Show the 4K badge" }));

    answer({ url: "https://example.com/badges.json", body: PACK });
    await screen.findByText(/^example\.com/);
    expect(latest.imports.map((pack) => pack.sourceUrl)).toEqual(["pasted:pack-1", "https://example.com/badges.json"]);
    expect(latest.imports[0]!.filters[0]!.isEnabled).toBe(false);
  });

  it("shows the server's reason when a pack can't be fetched", async () => {
    readBadgePack.mockRejectedValue(new ApiError("That address isn't one this server may fetch.", 400, "badge_pack_invalid"));
    render(<Harness />);
    await userEvent.type(screen.getByLabelText("Badge pack address"), "http://10.0.0.1/x.json");
    await userEvent.click(screen.getByRole("button", { name: /Add pack/ }));
    expect(await screen.findByText("That address isn't one this server may fetch.")).toBeInTheDocument();
    expect(latest.imports).toHaveLength(0);
  });

  it("adds a pasted pack, toggles one badge off, and the preview follows", async () => {
    render(<Harness />);
    await userEvent.click(screen.getByLabelText("Pasted JSON"));
    await userEvent.click(screen.getByLabelText("Badge pack JSON"));
    await userEvent.paste(PACK);
    await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
    expect(screen.getByText("Pasted pack 1")).toBeInTheDocument();

    await userEvent.click(screen.getByRole("button", { name: /^Pasted pack 1/ }));
    await userEvent.click(screen.getByRole("switch", { name: "Show the Atmos badge" }));
    expect(latest.imports[0]!.filters[1]!.isEnabled).toBe(false);
    expect(within(preview()).getByText("Badges: 4K, Remux", { exact: false })).toBeInTheDocument();

    const release = screen.getByLabelText("Try a release name");
    await userEvent.clear(release);
    await userEvent.type(release, "Show.S01E01.720p");
    expect(within(preview()).getByText("No badges match.")).toBeInTheDocument();
  });

  it("switches the pack in use, deletes one, and refuses a fourth", async () => {
    render(<Harness />);
    await userEvent.click(screen.getByLabelText("Pasted JSON"));
    for (let i = 0; i < 3; i++) {
      await userEvent.click(screen.getByLabelText("Badge pack JSON"));
      await userEvent.paste(PACK);
      await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
    }
    expect(latest.imports.map((pack) => pack.isActive)).toEqual([false, false, true]);

    await userEvent.click(screen.getByLabelText("Badge pack JSON"));
    await userEvent.paste(PACK);
    await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
    expect(screen.getByText(/The TV keeps 3 packs/)).toBeInTheDocument();
    expect(latest.imports).toHaveLength(3);

    await userEvent.click(screen.getAllByRole("button", { name: "Use this pack" })[0]!);
    expect(latest.imports.map((pack) => pack.isActive)).toEqual([true, false, false]);
    await userEvent.click(screen.getByRole("button", { name: "Delete Pasted pack 1" }));
    expect(latest.imports.map((pack) => pack.sourceUrl)).toEqual(["pasted:pack-2", "pasted:pack-3"]);
    expect(latest.imports[0]!.isActive).toBe(true);
  });

  it("puts the badges above the release name when the TV does", async () => {
    render(<Harness placement="TOP" />);
    await userEvent.click(screen.getByLabelText("Pasted JSON"));
    await userEvent.click(screen.getByLabelText("Badge pack JSON"));
    await userEvent.paste(PACK);
    await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
    const card = preview();
    const name = within(card).getByText(/Film\.Title/);
    const chip = within(card).getByText("4K");
    expect(chip.compareDocumentPosition(name) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
});
