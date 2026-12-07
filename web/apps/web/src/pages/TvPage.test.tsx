import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { StrictMode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { TvPage } from "./TvPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { getDevices: vi.fn().mockResolvedValue({ devices: [] }), confirmPairing: vi.fn() } };
});

// Each has its own suite; this one is about the page that gathers them.
vi.mock("../components/tv/TvOverview", () => ({ TvOverview: () => <p>tv overview body</p> }));
vi.mock("../components/tv/TvAddonsSettings", () => ({ TvAddonsSettings: () => <p>tv addons body</p> }));
vi.mock("../components/tv/HomeLayoutSettings", () => ({ HomeLayoutSettings: () => <p>home rows body</p> }));
vi.mock("../components/tv/TvSettingsForm", () => ({ TvSettingsForm: () => <p>tv settings body</p> }));
vi.mock("../components/tv/HomeFoldersSettings", () => ({ HomeFoldersSettings: () => <p>home folders body</p> }));

// #1051: the address a short name resolves to is asserted, so the tree
// reports its own location.
const locations: string[] = [];
function LocationSpy() {
  const { pathname, search } = useLocation();
  locations.push(`${pathname}${search}`);
  return null;
}
const lastLocation = () => locations[locations.length - 1];

const renderAt = (url = "/tv") =>
  render(
    <MemoryRouter initialEntries={[url]}>
      <LocationSpy />
      <ToastProvider>
        <TvPage />
      </ToastProvider>
    </MemoryRouter>
  );

describe("TvPage", () => {
  // #527: the empty state is where pairing happens.
  it("offers the pairing box in its empty state", async () => {
    renderAt();

    expect(screen.getByRole("heading", { level: 1, name: "TV" })).toBeInTheDocument();
    expect(await screen.findByText("No TV or computer is signed in yet")).toBeInTheDocument();
    expect(screen.getByLabelText("Code on the device")).toBeInTheDocument();
  });

  it("gathers every TV setting under one destination", () => {
    renderAt();

    for (const [name, section] of [
      ["Home rows", "tv-home"],
      ["Home folders", "home-folders"],
      ["Addons", "tv-addons"],
      ["Appearance", "tv-appearance"],
      ["Layout", "tv-layout"],
      ["Playback", "tv-settings"],
      ["Subtitles", "tv-subtitles"],
      ["Streams", "tv-streams"],
      ["Content and metadata", "tv-content"],
      ["Synced data", "tv-overview"],
    ]) {
      expect(screen.getByRole("link", { name: new RegExp(`^${name}`) })).toHaveAttribute("href", `/tv?section=${section}`);
    }
  });

  // #1045: the guided setup is offered above the tiles.
  it("offers the guided setup", () => {
    renderAt();

    expect(screen.getByRole("heading", { level: 2, name: "Set up your TV or computer" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /Start setup/ })).toHaveAttribute("href", "/tv/setup");
  });

  it("opens one section by its address, with the way back", () => {
    renderAt("/tv?section=home-folders");

    expect(screen.getByRole("region", { name: "Home folders" })).toHaveTextContent("home folders body");
    expect(screen.getByRole("link", { name: "TV" })).toHaveAttribute("href", "/tv");
  });

  // #1051: a short name or a prefix-less id opens the section, and the
  // address is replaced with the id.
  it("resolves short names and prefix-less ids, replacing the address", () => {
    renderAt("/tv?section=streams");
    expect(screen.getByRole("region", { name: "Streams" })).toBeInTheDocument();
    expect(lastLocation()).toBe("/tv?section=tv-streams");

    renderAt("/tv?section=playback");
    expect(screen.getByRole("region", { name: "Playback" })).toBeInTheDocument();
    expect(lastLocation()).toBe("/tv?section=tv-settings");
  });

  // #1051: an unknown section shows the hub with a notice, not silence.
  it("says when a section doesn't exist, and the notice can be closed", () => {
    renderAt("/tv?section=nope");

    expect(screen.getByText("That section doesn't exist.")).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "Dismiss notice" }));
    expect(screen.queryByText("That section doesn't exist.")).not.toBeInTheDocument();
  });

  it("shows no notice on a plain visit", () => {
    renderAt();

    expect(screen.queryByText("That section doesn't exist.")).not.toBeInTheDocument();
  });

  // #1052: the page never focuses its own heading on load, even when
  // StrictMode re-runs the effects.
  it("does not focus the heading on load, under StrictMode", () => {
    render(
      <StrictMode>
        <MemoryRouter>
          <ToastProvider>
            <TvPage />
          </ToastProvider>
        </MemoryRouter>
      </StrictMode>
    );

    expect(screen.getByRole("heading", { level: 1, name: "TV" })).not.toHaveFocus();
  });

  // #1052: coming back from a section focuses the title, without an outline.
  it("focuses the heading back from a section, with no focus outline", () => {
    renderAt("/tv?section=home-folders");

    fireEvent.click(screen.getByRole("link", { name: "TV" }));

    const title = screen.getByRole("heading", { level: 1, name: "TV" });
    expect(title).toHaveFocus();
    expect(title.className).toContain("focus:outline-none");
  });
});
