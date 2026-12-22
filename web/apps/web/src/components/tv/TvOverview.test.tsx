import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { TvOverview } from "./TvOverview";
import type { SyncOverview } from "../../api";

vi.mock("../../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../../api")>();
  return { ...actual, api: { getSyncOverview: vi.fn() } };
});

const { api } = await import("../../api");
const getSyncOverview = vi.mocked(api.getSyncOverview);

const OVERVIEW: SyncOverview = {
  profiles: [
    {
      id: "p1",
      name: "Alex",
      addonsFromPrimary: false,
      counts: { addons: 3, enabledAddons: 2, lists: 4, resumePoints: 1, watchedItems: 120 },
      tvSettingsUpdatedAt: null,
      homeLayoutUpdatedAt: null,
    },
  ],
  // #1050: still sent by the API, but the TVs are listed on the TV page.
  devices: [
    {
      id: "d1",
      name: "Living room",
      lastSeenAt: new Date().toISOString(),
      appVersion: "1.4.0",
      flavor: "playstore",
      lastSyncAt: new Date().toISOString(),
      lastSyncOk: false,
      lastSyncError: "The Fetch website answered 500",
    },
    {
      id: "d2",
      name: "Bedroom",
      lastSeenAt: null,
      appVersion: null,
      flavor: null,
      lastSyncAt: null,
      lastSyncOk: null,
      lastSyncError: null,
    },
  ],
  server: { database: { ok: true, latencyMs: 4 }, jobs: [] },
};

describe("TvOverview", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    getSyncOverview.mockResolvedValue(OVERVIEW);
  });

  // #1050: the overview no longer repeats the device rows the TV page shows.
  it("no longer lists the TVs, and links to the one device list", async () => {
    render(
      <MemoryRouter>
        <TvOverview />
      </MemoryRouter>
    );
    expect(await screen.findByText("Alex")).toBeInTheDocument();
    expect(screen.queryByText("Living room")).not.toBeInTheDocument();
    expect(screen.queryByText("v1.4.0 · Play Store")).not.toBeInTheDocument();
    const link = screen.getByRole("link", { name: "Your TVs" });
    expect(link).toHaveAttribute("href", "/tv");
  });

  it("shows per-profile counts, enabled of installed for addons", async () => {
    render(
      <MemoryRouter>
        <TvOverview />
      </MemoryRouter>
    );
    expect(await screen.findByText("Alex")).toBeInTheDocument();
    expect(screen.getByText("2/3")).toBeInTheDocument();
    expect(screen.getByText("120")).toBeInTheDocument();
  });

  it("lets a keyboard reach the table's sideways scroll", async () => {
    render(
      <MemoryRouter>
        <TvOverview />
      </MemoryRouter>
    );
    expect(await screen.findByRole("region", { name: "What each profile has" })).toHaveAttribute("tabindex", "0");
  });
});
