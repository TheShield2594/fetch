import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { AutoPlayAddonsPicker } from "./AutoPlayAddonsPicker";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getTvAddons: vi.fn() } };
});

const { api, ApiError } = await import("../../api");
const getTvAddons = vi.mocked(api.getTvAddons);

const addon = (name: string, enabled = true, position = 0) => ({
  id: name,
  manifestUrl: `https://addons.example/${name}/manifest.json`,
  host: "addons.example",
  ownAddon: false,
  position,
  enabled,
  addonId: name,
  name,
  version: "1.0.0",
  description: null,
});

const renderPicker = (selected: string[] = []) =>
  render(<AutoPlayAddonsPicker profileId="p1" label="Allowed addons" selected={selected} onChange={() => {}} />);

afterEach(() => {
  cleanup();
  getTvAddons.mockReset();
});

describe("AutoPlayAddonsPicker", () => {
  it("lists the profile's enabled addons in order, once each", async () => {
    getTvAddons.mockResolvedValue({
      addons: [addon("Torrentio", true, 1), addon("Comet", true, 0), addon("Off", false, 2), addon("Comet", true, 3)],
    } as Awaited<ReturnType<typeof api.getTvAddons>>);
    renderPicker();

    expect(screen.getByText("Loading addons…")).toBeInTheDocument();
    const boxes = await screen.findAllByRole("checkbox");
    expect(boxes.map((box) => box.closest("label")?.textContent)).toEqual(["Comet", "Torrentio"]);
  });

  it("says when the addons can't be loaded, and doesn't call a ticked one missing", async () => {
    getTvAddons.mockRejectedValue(new ApiError("Server unavailable", 503));
    renderPicker(["Comet"]);

    expect(await screen.findByRole("alert")).toHaveTextContent("Server unavailable");
    expect(screen.queryByText("Loading addons…")).not.toBeInTheDocument();
    expect(screen.getByRole("checkbox", { name: "Comet" })).toBeChecked();
  });
});
