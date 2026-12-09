import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { App } from "./App";
import { api, runtimeConfig } from "./api";
import { first } from "./test/present";

vi.mock("./api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./api")>();
  return {
    ...actual,
    api: {
      ...actual.api,
      getProfiles: vi.fn().mockResolvedValue({ profiles: [] }),
      updateProfile: vi.fn().mockResolvedValue({ profile: {} }),
      // The wizard asks the server which card to open. The shell suite never
      // stands up a server, so it always says "there is one to sign in to".
      getAuthStatus: vi.fn().mockResolvedValue({ setupRequired: false, sso: null }),
    },
  };
});

// The Shelf is the landing route and fires a page's worth of requests on
// mount; this suite is only about what the top bar renders around it.
vi.mock("./pages/ShelfPage", () => ({ ShelfPage: () => <p>shelf</p> }));

vi.mock("./utils/routePrefetch", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./utils/routePrefetch")>();
  return {
    ...actual,
    // Stands in for the real page's query field, which carries `autoFocus` —
    // the one bit of SearchPage the shell's focus move has to reckon with.
    loadSearchPage: () =>
      Promise.resolve({
        SearchPage: () => (
          <>
            <p>search page</p>
            {/* eslint-disable-next-line jsx-a11y/no-autofocus -- the point of the stand-in is that it claims focus, as the real field does */}
            <input aria-label="Search movies and TV shows" autoFocus />
          </>
        ),
      }),
    // #1067: the tab-title tests render `/lists/`; the real page fires a
    // page's worth of requests the shell suite has no stake in.
    loadListsPage: () =>
      Promise.resolve({
        ListsPage: () => <p>lists</p>,
      }),
    schedulePrefetchOnIdle: () => {},
  };
});

beforeEach(() => {
  // Past the setup wizard and the profile picker, which otherwise render
  // instead of the shell.
  window.localStorage.setItem(runtimeConfig.sessionIdKey, "session-test");
  window.localStorage.setItem(runtimeConfig.profileIdKey, "profile-1");
});

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>
  );
}

const headerSearch = () => screen.queryByRole("button", { name: "Search" });

describe("top bar search", () => {
  it("offers the palette trigger on a route with no search field of its own", async () => {
    renderAt("/");

    expect(await screen.findByText("shelf")).toBeInTheDocument();
    expect(headerSearch()).toBeInTheDocument();
  });

  it("stands down on the search page, which has its own field", async () => {
    renderAt("/search");

    expect(await screen.findByText("search page")).toBeInTheDocument();
    expect(headerSearch()).not.toBeInTheDocument();
  });
});

describe("empty banner (#1099)", () => {
  const wide = (query: string) => ({
    matches: query.includes("min-width: 640px"),
    media: query,
    onchange: null,
    addListener() {},
    removeListener() {},
    addEventListener() {},
    removeEventListener() {},
    dispatchEvent: () => false,
  });

  it("is no landmark on the search page from `sm` up, where the header holds nothing", async () => {
    vi.stubGlobal("matchMedia", wide);
    renderAt("/search");
    expect(await screen.findByText("search page")).toBeInTheDocument();
    expect(screen.queryByRole("banner")).not.toBeInTheDocument();
    vi.unstubAllGlobals();
  });

  it("stays a banner everywhere else", async () => {
    vi.stubGlobal("matchMedia", wide);
    renderAt("/");
    expect(await screen.findByRole("banner")).toBeInTheDocument();
    vi.unstubAllGlobals();
  });
});

/*
 * Client-side navigation leaves focus on whatever was clicked, so the shell
 * moves it into `<main>` to give a screen reader somewhere to start reading.
 * The exception is a route that focuses its own content — SearchPage's query
 * field — which used to race the shell and lose or win depending on whether its
 * chunk was warm.
 */
describe("focus on route change", () => {
  const mainEl = () => screen.getByRole("main", { name: "Main content" });
  const goToSearch = async (user: ReturnType<typeof userEvent.setup>) => {
    // The sidebar's own link, so focus starts where a real navigation leaves it.
    await user.click(first(screen.getAllByRole("link", { name: "Search" }), "Search link"));
  };

  it("moves focus into main on a route that claims none", async () => {
    const user = userEvent.setup();
    renderAt("/search");
    await screen.findByText("search page");

    await user.click(first(screen.getAllByRole("link", { name: "Shelf" }), "Shelf link"));

    await waitFor(() => expect(mainEl()).toHaveFocus());
  });

  it("leaves the landing route's focus alone on first render", async () => {
    renderAt("/");
    await screen.findByText("shelf");

    expect(mainEl()).not.toHaveFocus();
    expect(document.body).toHaveFocus();
  });

  it("yields to a route that focuses its own content", async () => {
    const user = userEvent.setup();
    renderAt("/");
    await screen.findByText("shelf");

    await goToSearch(user);

    const field = await screen.findByLabelText("Search movies and TV shows");
    await waitFor(() => expect(field).toHaveFocus());
    expect(mainEl()).not.toHaveFocus();
  });

  // The shell must not confuse "focus is still parked on `<main>` from the last
  // navigation" with "the new page claimed focus" — that would skip the move and
  // leave a screen reader with no announcement for the second page.
  it("re-focuses main when focus is already sitting on it", async () => {
    const user = userEvent.setup();
    renderAt("/search");
    await screen.findByText("search page");

    await user.click(first(screen.getAllByRole("link", { name: "Shelf" }), "Shelf link"));
    await waitFor(() => expect(mainEl()).toHaveFocus());

    const focusSpy = vi.spyOn(mainEl(), "focus");
    await user.click(first(screen.getAllByRole("link", { name: "Calendar" }), "Calendar link"));

    await waitFor(() => expect(focusSpy).toHaveBeenCalled());
  });
});

describe("the profile gate", () => {
  it("lets a TV's QR code sign the TV in without picking a profile first", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/pair?code=ABCD-EFGH");

    expect(await screen.findByRole("heading", { name: "Sign in a TV" })).toBeInTheDocument();
    expect(screen.getByLabelText("Code on the device")).toHaveValue("ABCD-EFGH");
    expect(screen.queryByText(/who's watching/i)).not.toBeInTheDocument();
  });

  it("goes back to choosing a new password after a reload on a page that makes no protected request", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    const getMe = vi.spyOn(api, "getMe").mockResolvedValue({
      account: { id: "a2", username: "friend", isAdmin: false, mustChangePassword: true },
      isAdmin: false,
    });
    renderAt("/pair?code=ABCD-EFGH");

    expect(await screen.findByRole("heading", { name: /choose a new password/i })).toBeInTheDocument();
    expect(screen.getByLabelText("New password")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Sign out" })).toBeInTheDocument();
    getMe.mockRestore();
  });

  it("lets a helper type a TV's help code without picking a profile first", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/help");

    expect(await screen.findByRole("heading", { name: "Help someone's TV" })).toBeInTheDocument();
    expect(screen.getByLabelText("Code on the TV")).toBeInTheDocument();
    expect(screen.queryByText(/who's watching/i)).not.toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe("Help someone's TV · Fetch"));
  });

  it("opens a shared setup's link signed out, without the sign-in screen", async () => {
    window.localStorage.removeItem(runtimeConfig.sessionIdKey);
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ label: "Sam", expiresAt: "2026-12-16T12:00:00.000Z", addons: [], settings: null }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    );
    vi.stubGlobal("fetch", fetchMock);
    try {
      renderAt("/shared/setup/ABCD-EFGH-JKMN");

      expect(await screen.findByRole("heading", { name: "Sam shared their Fetch setup with you" })).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: /sign in/i })).not.toBeInTheDocument();
      await waitFor(() => expect(document.title).toBe("Shared setup · Fetch"));
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it("still asks for a profile everywhere else", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/settings");

    expect(await screen.findByText(/create your first profile/i)).toBeInTheDocument();
  });
});

/*
 * The shell's profile and theme: the avatar the person chose is the one drawn
 * at the top, the header carries no theme or install control, and the theme is
 * the profile's — applied when it arrives, saved to it when picked.
 */
describe("the profile in the shell", () => {
  const alice = {
    id: "profile-1",
    name: "Alice",
    hasPin: false,
    avatarColorHex: "#1e88e5",
    avatarId: null,
    webTheme: "matinee",
  };

  beforeEach(() => {
    vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [alice] });
    vi.mocked(api.updateProfile).mockClear();
    document.documentElement.removeAttribute("data-theme");
  });

  it("puts no theme or install control in the top bar", async () => {
    renderAt("/");
    await screen.findByText("shelf");
    const header = first(document.querySelectorAll("header"), "header");
    expect(header.querySelector('[aria-label="Choose theme"]')).toBeNull();
    expect(header.querySelector('[aria-label="Install Fetch"]')).toBeNull();
  });

  // The rail's footer and the phone header each carry one; CSS shows one.
  const headerTrigger = async () => {
    await screen.findAllByRole("button", { name: "Profile menu, Alice" });
    const header = first(document.querySelectorAll("header"), "header");
    return within(header).getByRole("button", { name: "Profile menu, Alice" });
  };

  it("draws the profile's own avatar in the header and the rail, not an initial on the accent", async () => {
    renderAt("/");
    const trigger = await headerTrigger();
    // ProfileAvatar paints the profile's colour behind its initials.
    const avatar = first(trigger.querySelectorAll("span"), "avatar");
    // Stored in the old bright palette; drawn in its muted shade.
    expect(avatar).toHaveStyle({ backgroundColor: "#35577f" });
    expect(avatar).toHaveTextContent("A");
    const rail = within(first(document.querySelectorAll("aside"), "rail")).getByRole("button", {
      name: "Profile menu, Alice",
    });
    expect(first(rail.querySelectorAll("span"), "rail avatar")).toHaveStyle({ backgroundColor: "#35577f" });
  });

  it("applies the profile's saved theme when the profile arrives", async () => {
    renderAt("/");
    await waitFor(() => expect(document.documentElement).toHaveAttribute("data-theme", "matinee"));
  });

  // #1078: a webTheme this build does not know is Fetch, not this browser's last theme.
  it("renders Fetch for a saved theme it does not know", async () => {
    window.localStorage.setItem("fetch:theme", "glass");
    vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [{ ...alice, webTheme: "sepia" }] });
    renderAt("/");
    await screen.findByText("shelf");
    await waitFor(() => expect(document.documentElement).toHaveAttribute("data-theme", "fetch"));
  });

  it("follows a profile saved on Match system", async () => {
    vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [{ ...alice, webTheme: "system" }] });
    renderAt("/");
    // The shared setup's matchMedia matches nothing: a dark device, so Fetch.
    await waitFor(() => expect(window.localStorage.getItem("fetch:theme")).toBe("system"));
    expect(document.documentElement).toHaveAttribute("data-theme", "fetch");
  });

  it("saves a theme picked in the profile menu to the profile", async () => {
    const user = userEvent.setup();
    renderAt("/");
    await user.click(await headerTrigger());
    const menu = await screen.findByRole("dialog", { name: "Profile" });

    await user.click(within(menu).getByRole("radio", { name: "Glass" }));

    expect(document.documentElement).toHaveAttribute("data-theme", "glass");
    expect(api.updateProfile).toHaveBeenCalledWith("profile-1", { webTheme: "glass" });
  });

  it("sends the old profiles address to Settings → Profile", async () => {
    renderAt("/profiles");
    expect(await screen.findByRole("heading", { name: "Profiles" })).toBeInTheDocument();
  });

  // /collections opened the TV's Home folders while sounding like the
  // "Collection" list. Home folders have their own address now.
  it("no longer answers /collections", async () => {
    renderAt("/collections");
    expect(await screen.findByRole("heading", { level: 1, name: "Page not found" })).toBeInTheDocument();
  });
});

/*
 * #539: a kids profile is kept out of the account's settings and device
 * pairing on the website, and the shell says it is a kids profile.
 */
describe("a kids profile in the shell", () => {
  const kid = {
    id: "profile-1",
    name: "Robin",
    hasPin: false,
    avatarColorHex: "#43a047",
    parental: { isKidsProfile: true, maxRating: "PARENTAL_GUIDANCE" as const, allowUnrated: false },
  };

  beforeEach(() => {
    vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [kid] });
  });

  it.each([
    ["/settings", "Settings are for a grown-up's profile."],
    ["/pair", "Signing in a TV is for a grown-up's profile."],
    ["/help", "Helping with someone's TV is for a grown-up's profile."],
    ["/share-setup", "Sharing a setup is for a grown-up's profile."],
    ["/import-setup", "Managing the TV is for a grown-up's profile."],
  ])("keeps %s behind a grown-up's profile", async (path, reason) => {
    renderAt(path);

    expect(await screen.findByText("Ask a grown-up")).toBeInTheDocument();
    expect(screen.getByText(reason, { exact: false })).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: "Switch profile" }).length).toBeGreaterThan(0);
  });

  it("drops Settings from the rail and the phone header, and marks the profile as a kids one", async () => {
    renderAt("/");
    await screen.findAllByRole("button", { name: "Profile menu, Robin" });

    const rail = first(document.querySelectorAll("aside"), "rail");
    await waitFor(() => expect(within(rail).queryByRole("link", { name: /^Settings/ })).not.toBeInTheDocument());
    const header = first(document.querySelectorAll("header"), "header");
    expect(within(header).queryByRole("link", { name: /^Settings/ })).not.toBeInTheDocument();
    expect(within(rail).getByText("Kids")).toBeInTheDocument();
  });
});

describe("the kids gate before the profile is known", () => {
  it("stays shut while the profile loads, and offers a retry if it can't be read", async () => {
    vi.mocked(api.getProfiles).mockRejectedValueOnce(new Error("offline"));
    vi.mocked(api.getProfiles).mockResolvedValue({ profiles: [{ id: "profile-1", name: "Alice", hasPin: false }] });
    renderAt("/settings");

    expect(await screen.findByText("Couldn't check this profile")).toBeInTheDocument();
    expect(screen.queryAllByRole("textbox", { name: "Search settings" })).toHaveLength(0);

    await userEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect((await screen.findAllByRole("textbox", { name: "Search settings" })).length).toBeGreaterThan(0);
  });
});


/*
 * #1067: the tab title. The shell's provider titles its routes, but the
 * pre-shell branches return before that provider exists — so the wizard,
 * the picker, `/link` and the standalone `/pair` used to sit under a tab
 * that said "Fetch" (or whatever the last screen said). A trailing slash
 * was its own bug: a real route titled as a dead link.
 */
describe("the tab title", () => {
  it("titles a route with a trailing slash like its canonical form", async () => {
    renderAt("/lists/");

    // The provider writes the title as soon as it mounts — ahead of the
    // page's own data — so there is nothing page-shaped to wait for.
    await waitFor(() => expect(document.title).toBe("Lists · Fetch"));
  });

  it("still titles an unknown route as not found", async () => {
    renderAt("/nope");

    await waitFor(() => expect(document.title).toBe("Page not found · Fetch"));
  });

  it("titles the profile picker the shell has not appeared for yet", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/");

    await waitFor(() => expect(document.title).toBe("Who's watching? · Fetch"));
  });

  it("titles the setup wizard", async () => {
    window.localStorage.removeItem(runtimeConfig.sessionIdKey);
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/settings");

    await waitFor(() => expect(document.title).toBe("Sign in · Fetch"));
  });

  it("titles the TV sign-in landing at /link", async () => {
    renderAt("/link");

    await waitFor(() => expect(document.title).toBe("Sign in a TV · Fetch"));
  });

  it("titles the help page in the shell", async () => {
    renderAt("/help");

    await waitFor(() => expect(document.title).toBe("Help someone's TV · Fetch"));
  });

  it("titles the standalone /pair page before any profile exists", async () => {
    window.localStorage.removeItem(runtimeConfig.profileIdKey);
    renderAt("/pair");

    await waitFor(() => expect(document.title).toBe("Sign in a TV · Fetch"));
  });
});

describe("when a live session expires (#1142)", () => {
  it("opens the sign-in card with the reason, then gives the same account its page and profile back", async () => {
    const user = userEvent.setup();
    renderAt("/search");

    expect(await screen.findByText("search page")).toBeInTheDocument();
    // The 401's own moves, before it announced itself: note whose session
    // died and what it had picked, then drop the session (`api.test.ts` pins
    // the client making these moves).
    runtimeConfig.noteAccount("a1");
    runtimeConfig.rememberSessionEnded();
    window.localStorage.removeItem(runtimeConfig.sessionIdKey);
    // The next sign-in: the API's answer, through the real `api.login`. The
    // shell's own status requests share this stub, so only the login gets the
    // signed-in answer and every call a fresh body: one shared Response can be
    // read once, and on a slow runner a status request that read it first left
    // the login an already-used body. The rest get a plain 404, which the
    // shell's status reads already treat as nothing to show.
    const json = (status: number, body: unknown) =>
      new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
    vi.stubGlobal(
      "fetch",
      vi.fn((input: RequestInfo | URL) => {
        const url = input instanceof Request ? input.url : String(input);
        return Promise.resolve(
          url.endsWith("/api/auth/login")
            ? json(200, { account: { id: "a1", username: "ben", isAdmin: false }, sessionId: "session-2" })
            : json(404, { error: "Not found" })
        );
      })
    );
    act(() => {
      window.dispatchEvent(new CustomEvent("fetch:unauthorized", { detail: { reason: "expired" } }));
    });

    expect(await screen.findByText("Your session expired. Sign in again to pick up where you left off.")).toBeInTheDocument();
    await user.type(screen.getByLabelText("Username"), "ben");
    await user.type(screen.getByLabelText("Password"), "hunter22");
    await user.click(screen.getByRole("button", { name: "Sign in" }));

    // The same person, straight back where they were — no profile picker.
    // Signing in reloads the app shell and its lazy page, which on a busy CI
    // runner (the whole suite in parallel) can take past the default second.
    expect(await screen.findByText("search page", undefined, { timeout: 5000 })).toBeInTheDocument();
    expect(runtimeConfig.getSessionId()).toBe("session-2");
    expect(runtimeConfig.getProfileId()).toBe("profile-1");
    vi.unstubAllGlobals();
  }, 15_000);

  it("opens the sign-in card bare when no session ever expired", async () => {
    window.localStorage.removeItem(runtimeConfig.sessionIdKey);
    renderAt("/search");

    expect(await screen.findByLabelText("Username")).toBeInTheDocument();
    expect(screen.queryByText("Your session expired. Sign in again to pick up where you left off.")).not.toBeInTheDocument();
  });
});
