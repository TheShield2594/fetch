import { act, fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useEffect, useState } from "react";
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

/** Holds each change until `flush`, as a form whose state lags a change made here would. */
let flush: () => void = () => {};
const queued: ((rules: StreamBadgeRules) => StreamBadgeRules)[] = [];

function LaggingHarness() {
  const [rules, setRules] = useState<StreamBadgeRules>({ imports: [] });
  useEffect(() => {
    latest = rules;
  }, [rules]);
  useEffect(() => {
    queued.length = 0;
    flush = () => setRules((current) => queued.splice(0).reduce((acc, change) => change(acc), current));
  }, []);
  return <StreamBadgesEditor rules={rules} onChange={(update) => queued.push(update)} placement="BOTTOM" showFileSize showAddon />;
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

  describe("badges of your own (#1037)", () => {
    const addOwn = async (name: string, pattern: string) => {
      const form = screen.getByRole("form", { name: "Add a badge" });
      await userEvent.type(within(form).getByLabelText("Badge name"), name);
      await userEvent.type(within(form).getByLabelText("Pattern"), pattern);
      return form;
    };

    it("makes a Custom badges pack from the first badge, tried on a release name as it's typed", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      const form = await addOwn("Remux", "REMUX");
      expect(within(form).getByText("This badge matches.")).toBeInTheDocument();
      await userEvent.click(within(form).getByRole("button", { name: /Add badge/ }));

      expect(latest.imports).toHaveLength(1);
      expect(latest.imports[0]).toMatchObject({ sourceUrl: "fetch://custom", isActive: true });
      expect(latest.imports[0]!.filters).toEqual([expect.objectContaining({ name: "Remux", pattern: "REMUX" })]);
      expect(screen.getAllByText("Custom badges").length).toBeGreaterThan(0);
      expect(within(preview()).getByText("Badges: Remux", { exact: false })).toBeInTheDocument();
    });

    it("won't add a pattern the TV can't compile, and says why", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      const form = await addOwn("Broken", "(remux");
      expect(within(form).getByLabelText("Pattern")).toHaveAttribute("aria-invalid", "true");
      expect(within(form).getByText(/The TV can't use that pattern/)).toBeInTheDocument();
      expect(within(form).getByRole("button", { name: /Add badge/ })).toBeDisabled();
      expect(latest.imports).toEqual([]);
    });

    it("edits and deletes a badge of your own", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      await userEvent.click(within(await addOwn("Remux", "REMUX")).getByRole("button", { name: /Add badge/ }));
      await userEvent.click(within(await addOwn("Atmos", "(?i)atmos")).getByRole("button", { name: /Add badge/ }));
      expect(latest.imports[0]!.filters).toHaveLength(2);

      await userEvent.click(screen.getByRole("button", { name: "Edit Remux" }));
      const edit = screen.getByRole("form", { name: "Edit Remux" });
      const name = within(edit).getByLabelText("Badge name");
      await userEvent.clear(name);
      await userEvent.type(name, "REMUX");
      await userEvent.click(within(edit).getByRole("button", { name: /Keep changes/ }));
      expect(latest.imports[0]!.filters.map((f) => f.name)).toEqual(["REMUX", "Atmos"]);

      await userEvent.click(screen.getByRole("button", { name: "Delete Atmos" }));
      expect(latest.imports[0]!.filters.map((f) => f.name)).toEqual(["REMUX"]);
    });

    it("says the TV keeps three packs when your own would be a fourth", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByLabelText("Pasted JSON"));
      for (let i = 0; i < 3; i++) {
        await userEvent.click(screen.getByLabelText("Badge pack JSON"));
        await userEvent.paste(PACK);
        await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
      }
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      await userEvent.click(within(await addOwn("Remux", "REMUX")).getByRole("button", { name: /Add badge/ }));
      expect(screen.getByRole("alert")).toHaveTextContent("The TV keeps 3 packs. Delete one first.");
      expect(latest.imports).toHaveLength(3);
    });

    it("starts your own badges from a copy of a pack, without putting them in use", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByLabelText("Pasted JSON"));
      await userEvent.click(screen.getByLabelText("Badge pack JSON"));
      await userEvent.paste(PACK);
      await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
      await userEvent.click(screen.getByRole("button", { name: /^Pasted pack 1/ }));
      await userEvent.click(screen.getByRole("button", { name: /Start my own badges from a copy/ }));
      expect(latest.imports.map((pack) => [pack.sourceUrl, pack.isActive])).toEqual([
        ["pasted:pack-1", true],
        ["fetch://custom", false],
      ]);
      expect(latest.imports[1]!.filters.map((f) => f.name)).toEqual(["4K", "Atmos", "Remux"]);
      expect(screen.getByRole("list", { name: "Your badges" })).toBeInTheDocument();
    });

    it("keeps a copied badge's transparent colours when only its name is edited", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByLabelText("Pasted JSON"));
      await userEvent.click(screen.getByLabelText("Badge pack JSON"));
      await userEvent.paste(
        JSON.stringify({ filters: [{ name: "4K", pattern: "2160p", tagStyle: "filled", tagColor: "#80336699", textColor: "#CCFFFFFF" }] })
      );
      await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
      await userEvent.click(screen.getByRole("button", { name: /^Pasted pack 1/ }));
      await userEvent.click(screen.getByRole("button", { name: /Start my own badges from a copy/ }));

      await userEvent.click(screen.getByRole("button", { name: "Edit 4K" }));
      const edit = screen.getByRole("form", { name: "Edit 4K" });
      expect(within(edit).getByLabelText("Tag colour")).toHaveValue("#336699");
      await userEvent.type(within(edit).getByLabelText("Badge name"), " UHD");
      await userEvent.click(within(edit).getByRole("button", { name: /Keep changes/ }));
      expect(latest.imports[1]!.filters[0]).toMatchObject({ name: "4K UHD", tagColor: "#80336699", textColor: "#CCFFFFFF" });
    });

    it("tries a corrected picture address in the form's preview again", async () => {
      render(<Harness />);
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      const form = await addOwn("Remux", "REMUX");
      const matches = within(form).getByTestId("badge-form-matches");
      await userEvent.type(within(form).getByLabelText("Picture address (optional)"), "https://img.example/bad.png");
      fireEvent.error(within(matches).getByRole("img", { name: "Remux" }));
      expect(within(matches).queryByRole("img")).not.toBeInTheDocument();

      const address = within(form).getByLabelText("Picture address (optional)");
      await userEvent.clear(address);
      await userEvent.type(address, "https://img.example/good.png");
      expect(within(matches).getByRole("img", { name: "Remux" })).toHaveAttribute("src", "https://img.example/good.png");
    });

    it("refuses your own badges as a fourth pack while a third is still on its way to the form", async () => {
      render(<LaggingHarness />);
      await userEvent.click(screen.getByLabelText("Pasted JSON"));
      for (let i = 0; i < 3; i++) {
        await userEvent.click(screen.getByLabelText("Badge pack JSON"));
        await userEvent.paste(PACK);
        await userEvent.click(screen.getByRole("button", { name: "Add pasted pack" }));
        // The third stays queued: the form hasn't taken it when the badge is added.
        if (i < 2) act(() => flush());
      }
      expect(latest.imports).toHaveLength(2);
      await userEvent.click(screen.getByRole("button", { name: /Make your own badges/ }));
      const form = await addOwn("Remux", "REMUX");
      await userEvent.click(within(form).getByRole("button", { name: /Add badge/ }));
      expect(within(form).getByRole("alert")).toHaveTextContent("The TV keeps 3 packs. Delete one first.");
      expect(within(form).getByLabelText("Badge name")).toHaveValue("Remux");

      act(() => flush());
      expect(latest.imports.map((pack) => pack.sourceUrl)).toEqual(["pasted:pack-1", "pasted:pack-2", "pasted:pack-3"]);
    });

    it("refuses to import from a fetch:// address", async () => {
      render(<Harness />);
      await userEvent.type(screen.getByLabelText("Badge pack address"), "fetch://custom");
      await userEvent.click(screen.getByRole("button", { name: /Add pack/ }));
      expect(readBadgePack).not.toHaveBeenCalled();
      expect(screen.getByText(/Addresses starting with fetch:\/\/ are kept/)).toBeInTheDocument();
    });
  });
});
