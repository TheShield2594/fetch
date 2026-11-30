import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { MemoryRouter } from "react-router";
import { App } from "./App";
import { runtimeConfig } from "./api";

/*
 * An invite link opens the setup wizard over `/invite/<code>`. Once it is done
 * the app's own routes take over at `/`: through the router, which a bare
 * history.replaceState left on the invite path, so the first screen a newly
 * invited user saw was "Page not found" (#978). Its own file because the
 * wizard is a lazy component, cached for the module's lifetime, and here it
 * has to be a stand-in that just finishes.
 */

vi.mock("./api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("./api")>();
  return {
    ...actual,
    api: {
      ...actual.api,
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
            finish setup
          </button>
        ),
      }),
  };
});

beforeEach(() => {
  // The invited account is signed in with a profile by the time it finishes.
  window.localStorage.setItem(runtimeConfig.sessionIdKey, "session-test");
  window.localStorage.setItem(runtimeConfig.profileIdKey, "profile-1");
});

describe("an invite link", () => {
  it("lands on the Shelf once the invited account is set up, not on Page not found", async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={["/invite/abc_DEF-123"]}>
        <App />
      </MemoryRouter>
    );

    await user.click(await screen.findByRole("button", { name: "finish setup" }));

    expect(await screen.findByText("shelf")).toBeInTheDocument();
    expect(screen.queryByText("Page not found")).not.toBeInTheDocument();
    expect(document.title).not.toMatch(/Page not found/);
  });
});
