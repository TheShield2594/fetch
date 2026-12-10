import { act, fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { StrictMode } from "react";
import { MemoryRouter, useLocation } from "react-router";
import { ToastProvider } from "../hooks/useToast";
import { ProfileContext } from "../hooks/useProfile";
import { TvPage } from "./TvPage";

const { api } = await import("../api");
const JO = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const KID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const GROWN_UP = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
const LOCKED_KID = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const withKids = () =>
  vi.mocked(api.getProfiles).mockResolvedValue({
    profiles: [
      { id: JO, name: "Jo", hasPin: false },
      { id: GROWN_UP, name: "Dana", hasPin: false },
      { id: KID, name: "Mia", hasPin: false, parental: { isKidsProfile: true, maxRating: "OLDER_KIDS", allowUnrated: false } },
      { id: LOCKED_KID, name: "Ben", hasPin: true, parental: { isKidsProfile: true, maxRating: "ALL_AGES", allowUnrated: false } },
    ],
  });

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: { getDevices: vi.fn().mockResolvedValue({ devices: [] }), confirmPairing: vi.fn(), getProfiles: vi.fn().mockResolvedValue({ profiles: [] }) },
  };
});

// The sections ask whose TV they set up; the page itself reads the open profile from context.
vi.mock("../hooks/useProfile", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../hooks/useProfile")>()),
  useProfile: () => ({ profile: null }),
}));

// Each has its own suite; this one is about the page that gathers them.
vi.mock("../components/tv/TvOverview", () => ({ TvOverview: () => <p>tv overview body</p> }));
vi.mock("../components/tv/TvAddonsSettings", () => ({ TvAddonsSettings: () => <p>tv addons body</p> }));
vi.mock("../components/tv/HomeLayoutSettings", () => ({ HomeLayoutSettings: () => <p>home rows body</p> }));
vi.mock("../components/tv/TvSettingsForm", () => ({ TvSettingsForm: () => <p>tv settings body</p> }));
vi.mock("../components/tv/HomeFoldersSettings", async () => {
  const { useTvProfile } = await import("../components/tv/TvProfileContext");
  return {
    HomeFoldersSettings: function HomeFoldersBody() {
      const { profile, isActive } = useTvProfile();
      return <p>home folders body for {isActive ? "the open profile" : profile?.name}</p>;
    },
  };
});

// #1051: the address a short name resolves to is asserted, so the tree
// reports its own location.
const locations: string[] = [];
function LocationSpy() {
  const { pathname, search } = useLocation();
  locations.push(`${pathname}${search}`);
  return null;
}
const lastLocation = () => locations[locations.length - 1];

/** `openAs`: the profile this browser is open as; none by default. */
const renderAt = (url = "/tv", openAs?: { id: string; name: string }) => {
  const page = (
    <MemoryRouter initialEntries={[url]}>
      <LocationSpy />
      <ToastProvider>
        <TvPage />
      </ToastProvider>
    </MemoryRouter>
  );
  if (!openAs) return render(page);
  const value = { profile: { ...openAs, hasPin: false } } as unknown as NonNullable<React.ContextType<typeof ProfileContext>>;
  return render(<ProfileContext.Provider value={value}>{page}</ProfileContext.Provider>);
};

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

  describe("setting up another profile's TV", () => {
    beforeEach(() => {
      vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [] });
    });

    it("picks a kids profile on the hub, and its sections open for that profile", async () => {
      const user = userEvent.setup();
      withKids();
      renderAt();

      const picker = await screen.findByRole("combobox", { name: "Setting up" });
      expect(within(picker).getByRole("option", { name: "Ben (kids profile, has a PIN)" })).toBeDisabled();
      await user.selectOptions(picker, KID);

      expect(lastLocation()).toBe(`/tv?profile=${KID}`);
      expect(screen.getByRole("heading", { name: "Mia on the TV" })).toBeInTheDocument();
      expect(screen.getByText(/setting up Mia's TV/)).toBeInTheDocument();

      await user.click(screen.getByRole("link", { name: /Home folders/ }));
      expect(lastLocation()).toBe(`/tv?section=home-folders&profile=${KID}`);
      expect(screen.getByText("home folders body for Mia")).toBeInTheDocument();
      // Back keeps the choice.
      expect(screen.getByRole("link", { name: "TV" })).toHaveAttribute("href", `/tv?profile=${KID}`);
    });

    it("switches back to the open profile from a section's Applies to", async () => {
      const user = userEvent.setup();
      withKids();
      renderAt(`/tv?section=home-folders&profile=${KID}`);

      expect(await screen.findByText("home folders body for Mia")).toBeInTheDocument();
      await user.selectOptions(screen.getByRole("combobox", { name: "Applies to:" }), "");
      expect(lastLocation()).toBe("/tv?section=home-folders");
      expect(screen.getByText("home folders body for the open profile")).toBeInTheDocument();
    });

    it("ignores a profile in the address this browser can't open", async () => {
      withKids();
      renderAt(`/tv?section=home-folders&profile=${LOCKED_KID}`);
      expect(await screen.findByRole("combobox", { name: "Applies to:" })).toHaveValue("");
      expect(screen.getByText("home folders body for the open profile")).toBeInTheDocument();
    });

    it("sets up a grown-up's profile the same way, without the parental note", async () => {
      const user = userEvent.setup();
      withKids();
      renderAt();

      await user.selectOptions(await screen.findByRole("combobox", { name: "Setting up" }), GROWN_UP);
      expect(screen.getByRole("heading", { name: "Dana on the TV" })).toBeInTheDocument();
      expect(screen.getByText(/setting up Dana's TV/)).not.toHaveTextContent(/parental limits/);
      await user.click(screen.getByRole("link", { name: /Home folders/ }));
      expect(screen.getByText("home folders body for Dana")).toBeInTheDocument();
    });

    it("shows no picker on an account with one profile", async () => {
      vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [{ id: JO, name: "Jo", hasPin: false }] });
      renderAt("/tv", { id: JO, name: "Jo" });
      // Settled: the profiles were read and the open one left out of the others.
      await vi.waitFor(() => expect(api.getProfiles).toHaveBeenCalled());
      await act(async () => {});
      expect(screen.getByRole("heading", { name: "Jo on the TV" })).toBeInTheDocument();
      expect(screen.queryByRole("combobox", { name: "Setting up" })).not.toBeInTheDocument();
    });

    it("lists the others beside the open profile, which is the one marked you", async () => {
      withKids();
      renderAt("/tv", { id: JO, name: "Jo" });
      const picker = await screen.findByRole("combobox", { name: "Setting up" });
      expect(within(picker).getAllByRole("option").map((o) => o.textContent)).toEqual([
        "Jo (you)",
        "Dana",
        "Mia (kids profile)",
        "Ben (kids profile, has a PIN)",
      ]);
    });

    it("waits for the profiles before opening a section for the one in the address", async () => {
      let resolve!: (value: Awaited<ReturnType<typeof api.getProfiles>>) => void;
      vi.mocked(api.getProfiles).mockReturnValueOnce(new Promise((r) => (resolve = r)));
      renderAt(`/tv?section=home-folders&profile=${KID}`, { id: JO, name: "Jo" });

      expect(screen.getByText("Loading profiles…")).toHaveAttribute("role", "status");
      expect(screen.queryByText(/home folders body/)).not.toBeInTheDocument();
      expect(screen.getByRole("link", { name: "TV" })).toHaveAttribute("href", `/tv?profile=${KID}`);

      await act(async () => {
        resolve({ profiles: [{ id: JO, name: "Jo", hasPin: false }, { id: KID, name: "Mia", hasPin: false }] });
      });
      expect(screen.getByText("home folders body for Mia")).toBeInTheDocument();
    });

    it("says so, and tries again, when the profiles can't be read", async () => {
      const user = userEvent.setup();
      vi.mocked(api.getProfiles).mockRejectedValueOnce(new Error("offline"));
      renderAt(`/tv?section=home-folders&profile=${KID}`, { id: JO, name: "Jo" });

      expect(await screen.findByText("Couldn't load this account's profiles.")).toBeInTheDocument();
      expect(screen.queryByText(/home folders body/)).not.toBeInTheDocument();

      vi.mocked(api.getProfiles).mockResolvedValueOnce({ profiles: [{ id: KID, name: "Mia", hasPin: false }] });
      await user.click(screen.getByRole("button", { name: "Try again" }));
      expect(await screen.findByText("home folders body for Mia")).toBeInTheDocument();
    });
  });
});
