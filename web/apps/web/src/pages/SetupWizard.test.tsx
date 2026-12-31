import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SetupWizard, TV_SETUP_AFTER_WIZARD, WIZARD_STEPS, PROGRESS_STEPS, previousStep } from "./SetupWizard";
import { ApiError } from "../api/client";
import { readSetupProgress, shouldResumeSetup } from "../utils/setupProgress";

/** The lockout countdown, whose digits and colon are separate spans (tabular digits). */
const countdownText = (time: string) => (_: string, el: Element | null) =>
  el?.classList.contains("font-semibold") === true && el.textContent === time;

vi.mock("../api/sso", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/sso")>()),
  ssoApi: { startSsoSignIn: vi.fn() },
}));

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      getAuthStatus: vi.fn(),
      getMe: vi.fn(),
      bootstrapAdmin: vi.fn(),
      login: vi.fn(),
      loginWithSecondFactor: vi.fn(),
      register: vi.fn(),
      checkInvite: vi.fn(),
      changePassword: vi.fn(),
      getTmdbStatus: vi.fn(),
      setTmdbKey: vi.fn(),
      removeTmdbKey: vi.fn(),
      getProfiles: vi.fn(),
      updateProfile: vi.fn(),
      verifyProfile: vi.fn(),
      getTraktStatus: vi.fn(),
      getSimklStatus: vi.fn(),
      getMdbListStatus: vi.fn(),
      getMediaServers: vi.fn(),
      confirmPairing: vi.fn(),
      logout: vi.fn(),
    },
  };
});

// Each talks to the server and opens a sign-in flow; the wizard only places them.
vi.mock("../components/settings/TraktSettings", () => ({ TraktSettings: () => <p>trakt settings</p> }));
vi.mock("../components/settings/TrackerSignInSettings", () => ({
  SimklSettings: () => <p>simkl settings</p>,
  MdbListSettings: () => <p>mdblist settings</p>,
}));
vi.mock("../components/settings/MediaServersSettings", () => ({ MediaServersSettings: () => <p>media server settings</p> }));

const { api } = await import("../api");
const { ssoApi } = await import("../api/sso");
const getAuthStatus = vi.mocked(api.getAuthStatus);
const getMe = vi.mocked(api.getMe);
const bootstrapAdmin = vi.mocked(api.bootstrapAdmin);
const login = vi.mocked(api.login);
const loginWithSecondFactor = vi.mocked(api.loginWithSecondFactor);
const register = vi.mocked(api.register);
const checkInvite = vi.mocked(api.checkInvite);
const changePassword = vi.mocked(api.changePassword);
const getTmdbStatus = vi.mocked(api.getTmdbStatus);
const setTmdbKey = vi.mocked(api.setTmdbKey);
const getProfiles = vi.mocked(api.getProfiles);
const updateProfile = vi.mocked(api.updateProfile);
const verifyProfile = vi.mocked(api.verifyProfile);
const getTraktStatus = vi.mocked(api.getTraktStatus);
const getSimklStatus = vi.mocked(api.getSimklStatus);
const getMdbListStatus = vi.mocked(api.getMdbListStatus);
const getMediaServers = vi.mocked(api.getMediaServers);
const confirmPairing = vi.mocked(api.confirmPairing);
const logout = vi.mocked(api.logout);

const DEFAULT_PROFILE = { id: "p1", name: "Default", hasPin: false };

const ADMIN = { id: "a1", username: "owner", isAdmin: true };
const FRIEND = { id: "a2", username: "friend", isAdmin: false };

beforeEach(() => {
  getAuthStatus.mockReset().mockResolvedValue({ setupRequired: true });
  getMe.mockReset().mockResolvedValue({ account: ADMIN, isAdmin: true } as never);
  bootstrapAdmin.mockReset().mockResolvedValue(ADMIN);
  login.mockReset().mockResolvedValue(FRIEND);
  loginWithSecondFactor.mockReset().mockResolvedValue(FRIEND);
  register.mockReset().mockResolvedValue(FRIEND);
  checkInvite.mockReset().mockResolvedValue({ valid: true, expiresAt: "2099-01-01T00:00:00.000Z" });
  changePassword.mockReset().mockResolvedValue(undefined);
  getTmdbStatus.mockReset().mockResolvedValue({ configured: true, source: "env" });
  setTmdbKey.mockReset().mockResolvedValue({ configured: true, source: "db" });
  getProfiles.mockReset().mockResolvedValue({ profiles: [DEFAULT_PROFILE] });
  updateProfile.mockReset().mockImplementation((id, payload) =>
    Promise.resolve({ profile: { ...DEFAULT_PROFILE, id, name: payload.name ?? DEFAULT_PROFILE.name } })
  );
  verifyProfile.mockReset().mockImplementation((id) => Promise.resolve({ id, name: "Owner" }));
  // A server with Simkl's client id and Plex/Jellyfin, but none for Trakt or MDBList.
  getTraktStatus.mockReset().mockResolvedValue({ connected: false, configured: false, expiresAt: null, redirectUri: "" });
  getSimklStatus.mockReset().mockResolvedValue({ configured: true, connected: false, lastSyncedAt: null } as never);
  getMdbListStatus.mockReset().mockResolvedValue({ configured: false, connected: false, lastSyncedAt: null } as never);
  getMediaServers.mockReset().mockResolvedValue({
    providers: [{ id: "plex", name: "Plex", signIn: "link" }],
    servers: [],
    plexLink: null,
  } as never);
  confirmPairing.mockReset().mockResolvedValue({ deviceName: "Living room" } as never);
  logout.mockReset().mockResolvedValue(undefined);
});

afterEach(() => {
  window.history.replaceState(null, "", "/");
  window.localStorage.removeItem("fetch_session_id");
  window.localStorage.removeItem("fetch_setup_progress");
  // #1159: the profile step opens a profile for single-profile installs, and
  // the history step branches on it; each test starts with none.
  window.localStorage.removeItem("fetch_profile_id");
});

type User = ReturnType<typeof userEvent.setup>;

async function fillNewAccount(user: User, password = "a-good-password", confirm = password) {
  await user.type(screen.getByLabelText("Username"), "Owner");
  await user.type(screen.getByLabelText("Password"), password);
  await user.type(screen.getByLabelText("Confirm password"), confirm);
}

/** Creates the admin and lands on the profile step. */
async function createAdmin(user: User) {
  await user.type(await screen.findByLabelText("API token"), "secret-token");
  await fillNewAccount(user);
  await user.click(screen.getByRole("button", { name: /create account/i }));
  expect(await screen.findByRole("heading", { name: "Who's watching?" })).toBeInTheDocument();
}

/** Keeps the suggested name and lands on the TMDB step. */
async function nameProfile(user: User) {
  await screen.findByDisplayValue("owner");
  await user.click(screen.getByRole("button", { name: /continue/i }));
  expect(await screen.findByRole("heading", { name: "Artwork and search" })).toBeInTheDocument();
}

describe("previousStep", () => {
  it("has no step before the entry point", () => {
    expect(previousStep("account")).toBeNull();
  });

  it("walks back one step at a time", () => {
    expect(WIZARD_STEPS.map(previousStep)).toEqual([null, "account", "profile", "tmdb", "history", "tv"]);
  });
});

describe("SetupWizard, first run", () => {
  it("creates the admin with the API token and the chosen name and password", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByText(/create the admin account/i)).toBeInTheDocument();
    await createAdmin(user);

    expect(bootstrapAdmin).toHaveBeenCalledWith("secret-token", "Owner", "a-good-password");
  });

  // #1136: the one thing a first-run admin doesn't have in hand is the token;
  // the form says where it comes from instead of only naming the field.
  it("focuses the token field first and says where the token comes from", async () => {
    render(<SetupWizard onComplete={vi.fn()} />);

    const token = await screen.findByLabelText("API token");
    expect(token).toHaveFocus();
    expect(screen.getByText(/API_TOKEN/)).toBeInTheDocument();
    expect(token).toHaveAccessibleDescription(/API_TOKEN/);
    expect(token).toHaveAccessibleDescription(/\.env file next to your docker-compose\.yml/);
    expect(screen.getByRole("link", { name: "Setup guide" })).toHaveAttribute(
      "href",
      "https://github.com/TheShield2594/fetch/blob/main/web/README.md#docker-compose-install-recommended",
    );
  });

  it("labels the progress indicator with the step it is on", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    const progress = await screen.findByRole("progressbar", { name: /setup progress/i });
    expect(progress).toHaveAttribute("aria-valuenow", "1");
    expect(progress).toHaveAttribute("aria-valuemax", String(PROGRESS_STEPS.length));
    // #1139: the count is of the work, not of the closing "You're all set" card.
    expect(PROGRESS_STEPS).toHaveLength(5);
    expect(screen.getByText("Step 1 of 5")).toBeInTheDocument();

    await createAdmin(user);

    expect(screen.getByRole("progressbar")).toHaveAttribute("aria-valuenow", "2");
    expect(screen.getByText(`Step 2 of ${PROGRESS_STEPS.length}`)).toBeInTheDocument();
  });

  // #1139: the wizard ends on a summary, not on a sixth step of work.
  it("drops the progress bar on \"You're all set\"", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);

    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: /have a fetch tv/i })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /skip/i }));
    expect(await screen.findByText(/you're all set/i)).toBeInTheDocument();

    expect(screen.queryByRole("progressbar")).not.toBeInTheDocument();
    expect(screen.queryByText(/step \d+ of \d+/i)).not.toBeInTheDocument();
  });

  // #1139: Settings → Data could import a history all along; the step never
  // said so, and its links open in a new tab so the wizard keeps its place.
  it("offers file and Stremio imports on the history step", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();

    const file = screen.getByRole("link", { name: "Import a file (Letterboxd, IMDb, Simkl export, Fetch backup)" });
    expect(file).toHaveAttribute("href", "/settings?section=data");
    expect(file).toHaveAttribute("target", "_blank");
    const stremio = screen.getByRole("link", { name: "Import from your Stremio account" });
    expect(stremio).toHaveAttribute("href", "/settings?section=data");
    expect(stremio).toHaveAttribute("target", "_blank");
    expect(screen.getByRole("link", { name: "Stremio addon" })).toHaveAttribute("href", "/settings?section=addon");
    // A profile is open (the wizard's own), so the per-profile checks ran.
    expect(await screen.findByRole("button", { name: /plex, jellyfin or emby/i })).toBeInTheDocument();
    expect(getTraktStatus).toHaveBeenCalled();
  });

  it("still offers the imports when no live source is set up", async () => {
    getTraktStatus.mockResolvedValue({ connected: false, configured: false, expiresAt: null, redirectUri: "" });
    getSimklStatus.mockResolvedValue({ configured: false, connected: false, lastSyncedAt: null } as never);
    getMdbListStatus.mockResolvedValue({ configured: false, connected: false, lastSyncedAt: null } as never);
    getMediaServers.mockResolvedValue({ providers: [], servers: [], plexLink: null } as never);

    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();

    expect(await screen.findByText(/isn't set up for any history sources yet/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Import a file (Letterboxd, IMDb, Simkl export, Fetch backup)" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Import from your Stremio account" })).toBeInTheDocument();
  });

  // #1159: several profiles leave no profile open, and every source check is
  // per profile — the step would sit on "Couldn't check every source" forever.
  it("makes no per-profile checks without an open profile, and says where history goes", async () => {
    getProfiles.mockResolvedValue({
      profiles: [
        { ...DEFAULT_PROFILE, id: "p1", name: "One" },
        { ...DEFAULT_PROFILE, id: "p2", name: "Two" },
      ],
    });

    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    expect(await screen.findByText(/this server already has 2 profiles/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /continue/i }));
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();

    expect(screen.getByText(/history is kept per profile/i)).toBeInTheDocument();
    expect(getTraktStatus).not.toHaveBeenCalled();
    expect(getSimklStatus).not.toHaveBeenCalled();
    expect(getMdbListStatus).not.toHaveBeenCalled();
    expect(getMediaServers).not.toHaveBeenCalled();
    expect(screen.queryByText(/couldn't check every source/i)).toBeNull();

    // And it moves on as usual.
    await user.click(screen.getByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: /have a fetch tv/i })).toBeInTheDocument();
  });

  it("does the same for a single profile with a PIN", async () => {
    getProfiles.mockResolvedValue({ profiles: [{ ...DEFAULT_PROFILE, hasPin: true }] });

    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    expect(await screen.findByText(/has a pin/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /continue/i }));
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();

    expect(screen.getByText(/history is kept per profile/i)).toBeInTheDocument();
    expect(getTraktStatus).not.toHaveBeenCalled();
  });

  // #1139: the pairing instructions assumed the app was already on the TV.
  it("links to the TV app install instructions on the TV step", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: /have a fetch tv/i })).toBeInTheDocument();

    expect(screen.getByText(/don't have fetch on your tv yet\?/i)).toBeInTheDocument();
    const link = screen.getByRole("link", { name: "Get the TV app" });
    expect(link).toHaveAttribute("href", "https://github.com/TheShield2594/fetch#supported-devices-and-installing");
    expect(link).toHaveAttribute("target", "_blank");
  });

  it("refuses passwords that don't match without asking the server", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await user.type(await screen.findByLabelText("API token"), "secret-token");
    await fillNewAccount(user, "a-good-password", "a-different-one");

    await user.click(screen.getByRole("button", { name: /create account/i }));

    const confirm = screen.getByLabelText("Confirm password");
    expect(confirm).toHaveAccessibleDescription(/don't match/i);
    expect(confirm).toHaveAttribute("aria-invalid", "true");
    expect(confirm).toHaveFocus();
    expect(bootstrapAdmin).not.toHaveBeenCalled();
  });

  // The button used to stay disabled until every field was filled, without
  // saying which one it was waiting for.
  it("names the missing field next to it and focuses it", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await screen.findByLabelText("API token");
    await fillNewAccount(user, "a-good-password", "a-good-password");

    const submit = screen.getByRole("button", { name: /create account/i });
    expect(submit).toBeEnabled();
    await user.click(submit);

    const token = screen.getByLabelText("API token");
    expect(token).toHaveAccessibleDescription(/api token/i);
    expect(token).toHaveAttribute("aria-invalid", "true");
    expect(token).toHaveFocus();
    expect(bootstrapAdmin).not.toHaveBeenCalled();
  });

  // Onboarding used to dead-end here on a server without a key: it named the
  // environment variable to set and told you to restart.
  it("takes a TMDB key without leaving setup", async () => {
    getTmdbStatus.mockResolvedValue({ configured: false, source: null });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);

    // #1138: the step heading says what TMDB is and links to where a free key
    // comes from; the embedded panel no longer repeats its own intro.
    expect(screen.getByRole("link", { name: "themoviedb.org" })).toHaveAttribute(
      "href",
      "https://www.themoviedb.org/settings/api",
    );
    expect(screen.queryByText(/without a key, searching and metadata refreshes stop working/i)).not.toBeInTheDocument();

    await user.type(await screen.findByLabelText("TMDB API key"), "tmdb-key");
    await user.click(screen.getByRole("button", { name: /save tmdb key/i }));

    await waitFor(() => expect(setTmdbKey).toHaveBeenCalledWith("tmdb-key"));
    expect(await screen.findByText("Active")).toBeInTheDocument();
  });

  it("offers no way back from the entry step", async () => {
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByText(/create the admin account/i)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /back/i })).not.toBeInTheDocument();
  });

  it("steps back to the account step as signed in, not as a second sign-up", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    await user.click(screen.getByRole("button", { name: /back/i }));

    expect(await screen.findByText(/signed in as/i)).toHaveTextContent("owner");
    await user.click(screen.getByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Who's watching?" })).toBeInTheDocument();
  });

  it("walks back through every step after the first", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);

    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    expect(await screen.findByRole("heading", { name: /have a fetch tv/i })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /skip/i }));
    expect(await screen.findByText(/you're all set/i)).toBeInTheDocument();

    for (const heading of [/have a fetch tv/i, /bring your history/i, /artwork and search/i, /who's watching/i]) {
      await user.click(screen.getByRole("button", { name: /back/i }));
      expect(await screen.findByRole("heading", { name: heading })).toBeInTheDocument();
    }

    await user.click(screen.getByRole("button", { name: /back/i }));
    await waitFor(() => expect(screen.getByRole("progressbar")).toHaveAttribute("aria-valuenow", "1"));
  });

  // #533: nobody was asked their name; the first profile was "Default".
  it("names the first profile after the person, and opens it", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    const name = await screen.findByLabelText("Your name");
    expect(name).toHaveValue("owner");
    await user.clear(name);
    await user.type(name, "Sam");
    await user.click(screen.getByRole("button", { name: /continue/i }));

    await screen.findByRole("heading", { name: "Artwork and search" });
    expect(updateProfile).toHaveBeenCalledWith("p1", { name: "Sam", avatarId: null, avatarColorHex: null });
    expect(verifyProfile).toHaveBeenCalledWith("p1");
  });

  it("says what is lost before going on without a TMDB key", async () => {
    getTmdbStatus.mockResolvedValue({ configured: false, source: null });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);

    await user.click(await screen.findByRole("button", { name: /skip for now/i }));
    expect(screen.getByRole("alert")).toHaveTextContent(/search finds nothing/i);
    await user.click(screen.getByRole("button", { name: /go on without artwork/i }));

    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
  });

  // No step offers what the server can't do.
  it("lists only the history sources this server can offer", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));

    expect(await screen.findByRole("button", { name: /simkl/i })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /plex, jellyfin or emby/i })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /trakt/i })).toBeNull();
    expect(screen.queryByRole("button", { name: /mdblist/i })).toBeNull();

    await user.click(screen.getByRole("button", { name: /simkl/i }));
    expect(screen.getByText("simkl settings")).toBeInTheDocument();
  });

  it("leaves a profile with a PIN as it is, rather than editing it without the PIN", async () => {
    getProfiles.mockResolvedValue({ profiles: [{ ...DEFAULT_PROFILE, name: "Sam", hasPin: true }] });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    expect(await screen.findByText(/has a PIN/i)).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /continue/i }));

    expect(await screen.findByRole("heading", { name: "Artwork and search" })).toBeInTheDocument();
    expect(updateProfile).not.toHaveBeenCalled();
  });

  it("says a source check failed, rather than that the server offers none, and retries", async () => {
    getSimklStatus.mockRejectedValueOnce(new Error("timeout"));
    getMediaServers.mockRejectedValueOnce(new Error("timeout"));
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));

    expect(await screen.findByText(/couldn't check every source/i)).toBeInTheDocument();
    expect(screen.queryByText(/isn't set up for any history sources/i)).toBeNull();
    await user.click(screen.getByRole("button", { name: /try again/i }));

    expect(await screen.findByRole("button", { name: /simkl/i })).toBeInTheDocument();
    expect(screen.queryByText(/couldn't check every source/i)).toBeNull();
  });

  it("signs in a TV during setup", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    await user.click(await screen.findByRole("button", { name: /continue/i }));

    await user.type(await screen.findByLabelText("Code on the device"), "abcdefgh");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /sign in device/i }));

    expect(await screen.findByText("Living room is signed in.")).toBeInTheDocument();
    expect(confirmPairing).toHaveBeenCalledWith({ code: "ABCD-EFGH", name: undefined, currentPassword: "my-password" });
  });

  it("lists two TVs with the same name as two (#1162)", async () => {
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    await user.click(await screen.findByRole("button", { name: /continue/i }));

    for (const code of ["abcdefgh", "hgfedcba"]) {
      await user.type(await screen.findByLabelText("Code on the device"), code);
      await user.type(screen.getByLabelText("Your password"), "my-password");
      await user.click(screen.getByRole("button", { name: /sign in device/i }));
      await waitFor(() => expect(screen.getByLabelText("Code on the device")).toHaveValue(""));
    }

    expect(await screen.findAllByText("Living room is signed in.")).toHaveLength(2);
  });

  // #1045: pairing is only the first of the TV's steps; the rest are offered next.
  it("hands a paired TV on to the guided TV setup", async () => {
    const user = userEvent.setup();
    const onComplete = vi.fn();
    render(<SetupWizard onComplete={onComplete} />);
    await createAdmin(user);
    await nameProfile(user);
    await user.click(await screen.findByRole("button", { name: /continue/i }));
    await user.click(await screen.findByRole("button", { name: /continue/i }));

    expect(screen.queryByRole("button", { name: /set up its sources and look/i })).toBeNull();
    await user.type(await screen.findByLabelText("Code on the device"), "abcdefgh");
    await user.type(screen.getByLabelText("Your password"), "my-password");
    await user.click(screen.getByRole("button", { name: /sign in device/i }));
    await user.click(await screen.findByRole("button", { name: /set up its sources and look/i }));

    expect(onComplete).toHaveBeenCalledWith(TV_SETUP_AFTER_WIZARD);
    expect(TV_SETUP_AFTER_WIZARD).toBe("/tv/setup?step=sources");
  });
});

// A reload, a crash or a closed tab used to drop the rest of the first run
// for good once the admin existed (#979).
describe("SetupWizard, resuming a first run", () => {
  const signIn = (session = "s1") => window.localStorage.setItem("fetch_session_id", session);
  const storeProgress = (progress: object) =>
    window.localStorage.setItem("fetch_setup_progress", JSON.stringify(progress));

  it("writes down each step it reaches", async () => {
    signIn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await createAdmin(user);

    await waitFor(() => expect(readSetupProgress()).toEqual({ step: "profile", dismissed: false }));
    await nameProfile(user);
    await waitFor(() => expect(readSetupProgress()?.step).toBe("tmdb"));
  });

  it("opens at the step it was left on, with the progress shown", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    signIn();
    storeProgress({ step: "history", dismissed: false, session: "s1" });
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
    expect(screen.getByRole("progressbar")).toHaveAttribute("aria-valuenow", "4");
  });

  it("ignores a run another session left", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    signIn("s2");
    storeProgress({ step: "history", dismissed: false, session: "s1" });
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByRole("heading", { name: /sign in/i })).toBeInTheDocument();
    expect(shouldResumeSetup()).toBe(false);
  });

  it("puts the rest off with Finish later, and the next load stays closed", async () => {
    signIn();
    storeProgress({ step: "tv", dismissed: false, session: "s1" });
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    await user.click(await screen.findByRole("button", { name: "Finish later" }));

    expect(onComplete).toHaveBeenCalled();
    expect(readSetupProgress()).toEqual({ step: "tv", dismissed: true });
    expect(shouldResumeSetup()).toBe(false);
  });

  it("stands down on a kids profile, and the run waits for a grown-up's", async () => {
    signIn();
    window.localStorage.setItem("fetch_profile_id", "p2");
    getProfiles.mockResolvedValue({
      profiles: [DEFAULT_PROFILE, { id: "p2", name: "Kid", hasPin: false, parental: { isKidsProfile: true } }],
    } as never);
    storeProgress({ step: "tmdb", dismissed: false, session: "s1" });
    const onComplete = vi.fn();
    render(<SetupWizard onComplete={onComplete} />);

    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(screen.queryByRole("heading", { name: "Artwork and search" })).not.toBeInTheDocument();
    expect(readSetupProgress()).toEqual({ step: "tmdb", dismissed: true });
    window.localStorage.removeItem("fetch_profile_id");
  });

  it("goes back to its step after a required password change", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    getMe.mockResolvedValue({ account: { ...ADMIN, mustChangePassword: true }, isAdmin: true } as never);
    changePassword.mockResolvedValue({ ...ADMIN, mustChangePassword: false } as never);
    signIn();
    storeProgress({ step: "history", dismissed: false, session: "s1" });
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    // Not asked for again after the reload (#1143).
    await user.type(await screen.findByLabelText("New password"), "a-good-password");
    expect(screen.queryByLabelText("Temporary password")).toBeNull();
    await user.type(screen.getByLabelText("Confirm new password"), "a-good-password");
    await user.click(screen.getByRole("button", { name: /save and continue/i }));

    expect(await screen.findByRole("heading", { name: "Bring your history" })).toBeInTheDocument();
    expect(onComplete).not.toHaveBeenCalled();
  });

  it("offers a way out of choosing a new password, and no sign-in form before it (#1143)", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    let answer: (value: unknown) => void = () => {};
    getMe.mockReturnValue(new Promise((resolve) => (answer = resolve)) as never);
    signIn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    // While the account is still being asked for, the sign-in form must not flash up.
    await waitFor(() => expect(getAuthStatus).toHaveBeenCalled());
    expect(screen.queryByLabelText("Username")).toBeNull();
    answer({ account: { ...FRIEND, mustChangePassword: true }, isAdmin: false });

    await user.click(await screen.findByRole("button", { name: "Sign out" }));

    expect(logout).toHaveBeenCalled();
    expect(await screen.findByLabelText("Username")).toBeInTheDocument();
    expect(screen.queryByRole("heading", { name: /choose a new password/i })).toBeNull();
  });

  it("stops writing the run down once another tab signs in as someone else", async () => {
    signIn();
    storeProgress({ step: "history", dismissed: false, session: "s1" });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);
    await screen.findByRole("heading", { name: "Bring your history" });

    signIn("s2");
    await user.click(screen.getByRole("button", { name: /continue/i }));
    await screen.findByRole("heading", { name: /sign it in/i });

    expect(JSON.parse(window.localStorage.getItem("fetch_setup_progress") ?? "{}")).toMatchObject({ step: "history", session: "s1" });
  });

  it("forgets the run once it is finished", async () => {
    signIn();
    storeProgress({ step: "done", dismissed: false, session: "s1" });
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    await user.click(await screen.findByRole("button", { name: "Open my shelf" }));

    expect(onComplete).toHaveBeenCalled();
    expect(readSetupProgress()).toBeNull();
  });
});

describe("SetupWizard, an install that is already set up", () => {
  it("signs in and goes straight into the app", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    expect(await screen.findByRole("heading", { name: /sign in/i })).toBeInTheDocument();
    expect(screen.queryByRole("progressbar")).not.toBeInTheDocument();
    expect(screen.queryByLabelText("API token")).not.toBeInTheDocument();

    await user.type(screen.getByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "friend-password");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(login).toHaveBeenCalledWith("friend", "friend-password");
  });

  // #1136: only the first-run token takes the focus; signing in still starts at the username.
  it("keeps the username first in focus on the sign-in card", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByLabelText("Username")).toHaveFocus();
  });

  it("counts down a sign-in lockout instead of saying \"try again in a moment\"", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    login.mockRejectedValueOnce(new ApiError("Too many incorrect attempts. Try again later.", 429, undefined, 300));
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.type(await screen.findByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "wrong");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    expect(await screen.findByText(countdownText("5:00"))).toBeInTheDocument();
    expect(screen.getByText(/too many tries/i)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /sign in/i })).toBeDisabled();
  });

  it("asks for a code after the password when two-factor sign-in is on", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    login.mockResolvedValue({ totpRequired: true, challenge: "the-challenge" });
    loginWithSecondFactor
      .mockRejectedValueOnce(new ApiError("That code isn't right", 401, "totp_incorrect"))
      .mockResolvedValueOnce(FRIEND);
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    await user.type(await screen.findByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "friend-password");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    expect(await screen.findByRole("heading", { name: "Enter your code" })).toBeInTheDocument();
    expect(onComplete).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText("Code"), "111111");
    await user.click(screen.getByRole("button", { name: /sign in/i }));
    expect(await screen.findByText("That code isn't right")).toBeInTheDocument();

    await user.type(screen.getByLabelText("Code"), "123456");
    await user.click(screen.getByRole("button", { name: /sign in/i }));
    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(loginWithSecondFactor).toHaveBeenLastCalledWith("the-challenge", { code: "123456" });
  });

  it("takes a recovery code in place of the app's code", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    login.mockResolvedValue({ totpRequired: true, challenge: "the-challenge" });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.type(await screen.findByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "friend-password");
    await user.click(screen.getByRole("button", { name: /sign in/i }));
    await user.click(await screen.findByRole("button", { name: /use a recovery code/i }));

    // #1144: with no codes left, the reset-2fa command is right there.
    expect(screen.getByText(/^docker compose exec api fetch reset-2fa <username>$/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /^copy "docker compose exec api fetch reset-2fa/i })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /recovery guide/i })).toBeInTheDocument();

    await user.type(screen.getByLabelText("Recovery code"), "abcde-fghjk");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() =>
      expect(loginWithSecondFactor).toHaveBeenCalledWith("the-challenge", { recoveryCode: "abcde-fghjk" })
    );
  });

  it("goes back to the password when the code step times out", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    login.mockResolvedValue({ totpRequired: true, challenge: "the-challenge" });
    loginWithSecondFactor.mockRejectedValue(new ApiError("Sign-in timed out", 401, "totp_challenge_invalid"));
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.type(await screen.findByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "friend-password");
    await user.click(screen.getByRole("button", { name: /sign in/i }));
    await user.type(await screen.findByLabelText("Code"), "123456");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    expect(await screen.findByText(/sign-in timed out\. enter your password again/i)).toBeInTheDocument();
    expect(screen.getByLabelText("Password")).toBeInTheDocument();
  });

  it("says where to go when the password is forgotten, behind a disclosure", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    const summary = await screen.findByText("Forgot password?");
    expect(summary.closest("details")).not.toHaveAttribute("open");
    await user.click(summary);
    expect(summary.closest("details")).toHaveAttribute("open");
    expect(screen.getByText(/ask whoever invited you/i)).toBeInTheDocument();

    // #1144: the command itself, with the typed username, ready to copy.
    expect(screen.getByText(/^docker compose exec api fetch reset-password <username>$/)).toBeInTheDocument();
    await user.type(screen.getByLabelText("Username"), "owner");
    expect(screen.getByText(/^docker compose exec api fetch reset-password owner$/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /^copy "docker compose exec api fetch reset-password owner"$/i })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /recovery guide/i })).toHaveAttribute(
      "href",
      expect.stringContaining("troubleshooting.md")
    );
  });

  it("asks for a new password after signing in with a temporary one", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false });
    login.mockResolvedValue({ ...FRIEND, mustChangePassword: true });
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    await user.type(await screen.findByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "temp-pass-123");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    expect(await screen.findByRole("heading", { name: /choose a new password/i })).toBeInTheDocument();
    expect(onComplete).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText("New password"), "short");
    await user.type(screen.getByLabelText("Confirm new password"), "short");
    await user.click(screen.getByRole("button", { name: /save and continue/i }));
    // #1217: the rule line is the complaint, once, in the error style.
    expect(await screen.findByText("At least 8 characters")).toHaveClass("text-danger");
    expect(changePassword).not.toHaveBeenCalled();

    await user.clear(screen.getByLabelText("New password"));
    await user.clear(screen.getByLabelText("Confirm new password"));
    await user.type(screen.getByLabelText("New password"), "my-own-password");
    await user.type(screen.getByLabelText("Confirm new password"), "my-own-password");
    await user.click(screen.getByRole("button", { name: /save and continue/i }));

    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(changePassword).toHaveBeenCalledWith("temp-pass-123", "my-own-password");
  });

  it("shows what went wrong when the server can't be reached, and retries", async () => {
    getAuthStatus.mockRejectedValueOnce(new Error("Network error")).mockResolvedValueOnce({ setupRequired: false });
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Network error");
    await user.click(screen.getByRole("button", { name: /try again/i }));

    expect(await screen.findByRole("heading", { name: /sign in/i })).toBeInTheDocument();
  });
});

describe("SetupWizard, choosing a password", () => {
  it("states the length rule up front and refuses a short password without asking the server", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByText("At least 8 characters")).toBeInTheDocument();
    await fillNewAccount(user, "short", "short");
    await user.click(screen.getByRole("button", { name: /create account/i }));

    // #1217: the rule line is the complaint — once, in the error style — not a
    // second line under the field saying the same thing.
    const rule = screen.getByText("At least 8 characters");
    expect(rule).toHaveClass("text-danger");
    expect(screen.queryByText(/use at least 8 characters/i)).not.toBeInTheDocument();
    const password = screen.getByLabelText("Password");
    expect(password).toHaveAttribute("aria-invalid", "true");
    expect(password.getAttribute("aria-describedby")).toContain(rule.id);
    expect(register).not.toHaveBeenCalled();

    // Meeting the rule turns it green and clears the invalid state.
    await user.type(password, "-but-longer");
    const ticked = screen.getByText("At least 8 characters");
    expect(ticked).toHaveClass("text-success");
    expect(ticked).not.toHaveClass("text-danger");
    expect(password).not.toHaveAttribute("aria-invalid");
    expect(screen.queryByText(/use at least 8 characters/i)).not.toBeInTheDocument();
  });
});

describe("SetupWizard, an invite link", () => {
  it("creates the invited account from the code in the link", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    expect(await screen.findByText(/you've been invited/i)).toBeInTheDocument();
    expect(getAuthStatus).not.toHaveBeenCalled();
    await fillNewAccount(user);
    await user.click(screen.getByRole("button", { name: /create account/i }));

    // #1141: the invite made a profile named for the account; naming it is the
    // invited user's whole setup, and there is no account step behind it.
    expect(await screen.findByRole("heading", { name: "Who's watching?" })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByLabelText("Your name")).toHaveValue("friend"));
    expect(screen.queryByRole("button", { name: /back/i })).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /continue/i }));

    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(register).toHaveBeenCalledWith("abc_DEF-123", "Owner", "a-good-password");
    expect(checkInvite).toHaveBeenCalledWith("abc_DEF-123");
    expect(updateProfile).toHaveBeenCalledWith("p1", { name: "friend", avatarId: null, avatarColorHex: null });
    expect(verifyProfile).toHaveBeenCalledWith("p1");
    // Leaving the link is App's job, through the router (App.test.tsx).
  });

  // #1141: the invite's card has the other one behind it, and the link is not
  // consumed by looking at it.
  it("offers the sign-in card on the invite, and the way back", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    expect(await screen.findByText(/you've been invited/i)).toBeInTheDocument();
    await fillNewAccount(user);
    await user.click(screen.getByRole("button", { name: /already have an account\? sign in/i }));

    // The login card: no confirm field, no invite copy, and the typed username
    // carried over.
    expect(await screen.findByLabelText("Username")).toBeInTheDocument();
    expect(screen.getByLabelText("Username")).toHaveValue("Owner");
    expect(screen.queryByLabelText("Confirm password")).not.toBeInTheDocument();
    expect(screen.queryByText(/you've been invited/i)).not.toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: /^use invite$/i }));

    expect(await screen.findByLabelText("Confirm password")).toBeInTheDocument();
    expect(screen.getByLabelText("Username")).toHaveValue("Owner");
    expect(register).not.toHaveBeenCalled();
    expect(onComplete).not.toHaveBeenCalled();
  });

  // #1137: the username rule is the server's, and the wizard states it up
  // front instead of sending a name off to be rejected.
  it("states the username rule under the invite card's username field", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    render(<SetupWizard onComplete={vi.fn()} />);

    const username = await screen.findByLabelText("Username");
    expect(screen.getByText("3–32 characters: letters, numbers, dots, dashes or underscores.")).toBeInTheDocument();
    expect(username).toHaveAccessibleDescription("3–32 characters: letters, numbers, dots, dashes or underscores.");
  });

  it("refuses a name the server would reject, without calling register", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.type(await screen.findByLabelText("Username"), "Alex Smith");
    await user.type(screen.getByLabelText("Password"), "a-good-password");
    await user.type(screen.getByLabelText("Confirm password"), "a-good-password");
    await user.click(screen.getByRole("button", { name: /create account/i }));

    // The rule is the error: it shows once as help and once in the danger colour,
    // and the input says it is invalid and points at the error.
    expect(screen.getAllByText("3–32 characters: letters, numbers, dots, dashes or underscores.")).toHaveLength(2);
    const username = screen.getByLabelText("Username");
    expect(username).toHaveAttribute("aria-invalid", "true");
    const errorId = (username.getAttribute("aria-describedby") ?? "").split(" ").pop();
    const error = errorId ? document.getElementById(errorId) : null;
    expect(error).toHaveTextContent("3–32 characters: letters, numbers, dots, dashes or underscores.");
    expect(error?.className).toContain("text-danger");
    expect(register).not.toHaveBeenCalled();
  });

  it("accepts a mixed-case name with a dot, and sends it to the server as typed", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.type(await screen.findByLabelText("Username"), "Alex.Smith");
    await user.type(screen.getByLabelText("Password"), "a-good-password");
    await user.type(screen.getByLabelText("Confirm password"), "a-good-password");
    await user.click(screen.getByRole("button", { name: /create account/i }));

    // The server lower-cases it; the form doesn't decide that on its behalf.
    await waitFor(() => expect(register).toHaveBeenCalledWith("abc_DEF-123", "Alex.Smith", "a-good-password"));
  });

  // #1140: a dead link is said before a username and two passwords are typed.
  it.each([
    ["expired", /has expired/i],
    ["used", /already been used/i],
    ["unknown", /isn't valid/i],
  ] as const)("says a link that is %s can't be used, instead of showing the form", async (reason, text) => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    checkInvite.mockResolvedValue({ valid: false, reason });
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByRole("heading", { name: /this invite can't be used/i })).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent(text);
    expect(screen.queryByLabelText(/^username/i)).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: /sign in/i })).toHaveAttribute("href", "/signin");
  });

  it("shows the form when the check can't reach the server, leaving the verdict to registering", async () => {
    window.history.replaceState(null, "", "/invite/abc_DEF-123");
    checkInvite.mockRejectedValue(new Error("Network error"));
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByText(/you've been invited/i)).toBeInTheDocument();
  });
});

describe("SetupWizard, single sign-on", () => {
  const startSsoSignIn = vi.mocked(ssoApi.startSsoSignIn);

  beforeEach(() => {
    getAuthStatus.mockResolvedValue({ setupRequired: false, sso: { providerName: "Authentik" } });
    startSsoSignIn.mockReset();
  });

  it("offers no provider button when the server has none", async () => {
    getAuthStatus.mockResolvedValue({ setupRequired: false, sso: null });
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByLabelText("Username")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /authentik/i })).not.toBeInTheDocument();
  });

  it("sends the browser to the provider", async () => {
    startSsoSignIn.mockResolvedValue({ url: "https://id.example/authorize?state=x" });
    const assign = vi.fn();
    vi.spyOn(window, "location", "get").mockReturnValue({ ...window.location, assign } as Location);
    const user = userEvent.setup();
    render(<SetupWizard onComplete={vi.fn()} />);

    await user.click(await screen.findByRole("button", { name: "Sign in with Authentik" }));

    await waitFor(() => expect(assign).toHaveBeenCalledWith("https://id.example/authorize?state=x"));
    vi.restoreAllMocks();
  });

  it("asks for the two-factor code when the provider sent the browser back with a challenge", async () => {
    window.history.replaceState(null, "", "/#sso-totp=the-challenge");
    const onComplete = vi.fn();
    const user = userEvent.setup();
    render(<SetupWizard onComplete={onComplete} />);

    expect(await screen.findByRole("heading", { name: "Enter your code" })).toBeInTheDocument();
    // Out of the address, so the history doesn't keep it.
    expect(window.location.hash).toBe("");

    await user.type(screen.getByLabelText("Code"), "123456");
    await user.click(screen.getByRole("button", { name: /^sign in/i }));
    await waitFor(() => expect(onComplete).toHaveBeenCalled());
    expect(loginWithSecondFactor).toHaveBeenCalledWith("the-challenge", { code: "123456" });
  });

  it("says why single sign-on didn't sign anyone in", async () => {
    window.history.replaceState(null, "", "/#sso-error=not_linked");
    render(<SetupWizard onComplete={vi.fn()} />);

    expect(await screen.findByRole("alert")).toHaveTextContent(/isn't linked to a Fetch account/);
    expect(window.location.hash).toBe("");
  });
});
