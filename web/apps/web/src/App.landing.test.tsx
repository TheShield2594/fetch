import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { App } from "./App";
import { api, runtimeConfig } from "./api";

/*
 * Signed out at `/`, the front page; anywhere the front page would be in the
 * way, the setup card as before. Its own file for the same reason as
 * App.invite.test.tsx: the wizard is a lazy chunk, and here it is a stand-in.
 */

vi.mock("./api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./api")>();
  return {
    ...actual,
    api: {
      ...actual.api,
      getAuthStatus: vi.fn(),
      login: vi.fn(),
      getProfiles: vi.fn().mockResolvedValue({ profiles: [] }),
      getMe: vi.fn().mockResolvedValue({ account: null }),
    },
  };
});

vi.mock("./pages/ShelfPage", () => ({ ShelfPage: () => <p>shelf</p> }));

vi.mock("./utils/routePrefetch", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./utils/routePrefetch")>();
  return {
    ...actual,
    schedulePrefetchOnIdle: () => {},
    loadSetupWizard: () =>
      Promise.resolve({
        SetupWizard: ({ onComplete }: { onComplete: () => void }) => (
          <button type="button" onClick={onComplete}>
            setup card
          </button>
        ),
      }),
  };
});

const renderAt = (path: string) =>
  render(
    <MemoryRouter initialEntries={[path]}>
      <App />
    </MemoryRouter>
  );

beforeEach(() => {
  window.localStorage.clear();
  vi.mocked(api.getAuthStatus).mockResolvedValue({ setupRequired: false });
  // A real sign-in records the session and, with one profile, picks it.
  vi.mocked(api.login).mockImplementation(async () => {
    window.localStorage.setItem(runtimeConfig.sessionIdKey, "session-test");
    window.localStorage.setItem(runtimeConfig.profileIdKey, "profile-1");
    return { id: "a2", username: "friend", isAdmin: false };
  });
});

describe("signed out", () => {
  it("opens the front page at /, and signs in from it to the Shelf", async () => {
    const user = userEvent.setup();
    renderAt("/");

    const username = await screen.findByLabelText("Username");
    expect(screen.queryByRole("button", { name: "setup card" })).not.toBeInTheDocument();
    await user.type(username, "friend");
    await user.type(screen.getByLabelText("Password"), "hunter22{Enter}");

    expect(await screen.findByText("shelf")).toBeInTheDocument();
  });

  it("opens an invite link straight on the setup card, with no front page in the way", async () => {
    renderAt("/invite/abc_DEF-123");
    expect(await screen.findByRole("button", { name: "setup card" })).toBeInTheDocument();
    expect(screen.queryByLabelText("Username")).not.toBeInTheDocument();
    expect(api.getAuthStatus).not.toHaveBeenCalled();
  });

  it("keeps the plain sign-in card at /signin, and goes to the Shelf from it", async () => {
    const user = userEvent.setup();
    renderAt("/signin");
    const card = await screen.findByRole("button", { name: "setup card" });
    window.localStorage.setItem(runtimeConfig.sessionIdKey, "session-test");
    window.localStorage.setItem(runtimeConfig.profileIdKey, "profile-1");
    await user.click(card);
    expect(await screen.findByText("shelf")).toBeInTheDocument();
    expect(screen.queryByText("Page not found")).not.toBeInTheDocument();
  });

  it("goes to the setup card on a first run, when the server has no admin yet", async () => {
    vi.mocked(api.getAuthStatus).mockResolvedValue({ setupRequired: true });
    renderAt("/");
    expect(await screen.findByRole("button", { name: "setup card" })).toBeInTheDocument();
  });
});
