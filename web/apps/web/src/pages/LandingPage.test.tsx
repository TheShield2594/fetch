import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LandingPage, mailtoHref, RUN_YOUR_OWN_URL } from "./LandingPage";
import { api } from "../api";
import { ApiError } from "../api/client";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: { getAuthStatus: vi.fn(), login: vi.fn(), loginWithSecondFactor: vi.fn() },
  };
});

const getAuthStatus = vi.mocked(api.getAuthStatus);
const login = vi.mocked(api.login);
const FRIEND = { id: "a2", username: "friend", isAdmin: false };

function renderPage() {
  const onSignedIn = vi.fn();
  const onNeedsWizard = vi.fn();
  render(<LandingPage onSignedIn={onSignedIn} onNeedsWizard={onNeedsWizard} />);
  return { onSignedIn, onNeedsWizard };
}

beforeEach(() => {
  getAuthStatus.mockReset().mockResolvedValue({ setupRequired: false });
  login.mockReset().mockResolvedValue(FRIEND);
});

afterEach(() => {
  delete window.__FETCH_INVITE_EMAIL__;
  delete window.__FETCH_SENTRY_DSN__;
});

describe("the signed-out front page", () => {
  it("says what Fetch is and starts on the username, with both ways in for a stranger", () => {
    renderPage();
    expect(screen.getByRole("heading", { level: 1, name: "Fetch" })).toBeInTheDocument();
    expect(screen.getByText("Movies & shows, on your TV.")).toBeInTheDocument();
    expect(screen.getByLabelText("Username")).toHaveFocus();
    expect(screen.getAllByText("Request an invite").length).toBeGreaterThan(0);
    expect(screen.getAllByRole("link", { name: /Run your own/ })[0]).toHaveAttribute("href", RUN_YOUR_OWN_URL);
  });

  it("signs a friend in from the first row", async () => {
    const user = userEvent.setup();
    const { onSignedIn } = renderPage();
    await user.type(screen.getByLabelText("Username"), " friend ");
    await user.type(screen.getByLabelText("Password"), "hunter22{Enter}");
    expect(login).toHaveBeenCalledWith("friend", "hunter22");
    await waitFor(() => expect(onSignedIn).toHaveBeenCalled());
  });

  it("says what is missing inline, and puts the cursor there", async () => {
    const user = userEvent.setup();
    renderPage();
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Enter your username.");
    expect(screen.getByLabelText("Username")).toHaveFocus();
    expect(login).not.toHaveBeenCalled();
  });

  it("shows a refused sign-in as an alert under the row", async () => {
    login.mockRejectedValueOnce(new ApiError("Wrong username or password", 401));
    const user = userEvent.setup();
    const { onSignedIn } = renderPage();
    await user.type(screen.getByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "nope{Enter}");
    expect(await screen.findByRole("alert")).toHaveTextContent("Wrong username or password");
    expect(onSignedIn).not.toHaveBeenCalled();
  });

  it("hands a temporary password to the setup card, which asks for a new one", async () => {
    login.mockResolvedValueOnce({ ...FRIEND, mustChangePassword: true });
    const user = userEvent.setup();
    const { onSignedIn, onNeedsWizard } = renderPage();
    await user.type(screen.getByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "temp-pass{Enter}");
    await waitFor(() => expect(onNeedsWizard).toHaveBeenCalled());
    expect(onSignedIn).not.toHaveBeenCalled();
  });

  it("asks for the code on an account with two-factor sign-in", async () => {
    login.mockResolvedValueOnce({ totpRequired: true, challenge: "c1" } as never);
    const user = userEvent.setup();
    renderPage();
    await user.type(screen.getByLabelText("Username"), "friend");
    await user.type(screen.getByLabelText("Password"), "hunter22{Enter}");
    expect(await screen.findByRole("heading", { name: "Enter your code" })).toBeInTheDocument();
  });

  it("steps aside for a first run, when the server has no admin yet", async () => {
    getAuthStatus.mockResolvedValueOnce({ setupRequired: true });
    const { onNeedsWizard } = renderPage();
    await waitFor(() => expect(onNeedsWizard).toHaveBeenCalledTimes(1));
  });

  it("keeps the recovery advice behind Forgot password?", () => {
    renderPage();
    const summary = screen.getByText("Forgot password?");
    expect(summary.closest("details")).not.toHaveAttribute("open");
  });

  it("writes to the configured address for an invite", () => {
    window.__FETCH_INVITE_EMAIL__ = "household@example.com";
    renderPage();
    const [invite] = screen.getAllByRole("link", { name: /Request an invite/ });
    expect(invite?.getAttribute("href")).toMatch(/^mailto:household@example\.com\?/);
  });

  it("moves along the row with the arrow keys, and back to the tile it left", async () => {
    const user = userEvent.setup();
    renderPage();
    const username = screen.getByLabelText("Username");
    const password = screen.getByLabelText("Password");
    // An empty field: the caret is at its end, so the arrow leaves it.
    await user.keyboard("{ArrowRight}");
    expect(password).toHaveFocus();
    await user.keyboard("{ArrowRight}");
    expect(screen.getByRole("button", { name: "Sign in" })).toHaveFocus();
    await user.keyboard("{ArrowDown}");
    expect(screen.getByRole("button", { name: "Sign in" })).not.toHaveFocus();
    await user.keyboard("{ArrowUp}");
    expect(screen.getByRole("button", { name: "Sign in" })).toHaveFocus();
    await user.keyboard("{ArrowLeft}{ArrowLeft}");
    expect(username).toHaveFocus();
  });

  it("leaves the arrows to the caret while there is text on that side", async () => {
    const user = userEvent.setup();
    renderPage();
    const username = screen.getByLabelText("Username");
    await user.type(username, "fr");
    await user.keyboard("{ArrowLeft}");
    expect(username).toHaveFocus();
  });

  it("encodes an invite address so its characters can't start the query", () => {
    expect(mailtoHref("household@example.com", "A Fetch invite")).toBe(
      "mailto:household@example.com?subject=A%20Fetch%20invite"
    );
    expect(mailtoHref("invite?fetch@example.org", "Hi")).toBe("mailto:invite%3Ffetch@example.org?subject=Hi");
  });

  it("says who to ask when no invite address is set", () => {
    renderPage();
    expect(screen.getAllByText("Ask whoever runs this Fetch").length).toBeGreaterThan(0);
    expect(screen.queryByRole("link", { name: /Request an invite/ })).not.toBeInTheDocument();
  });

  it("takes over from index.html's static first screen as it mounts", () => {
    const boot = document.createElement("div");
    boot.id = "boot-landing";
    document.body.append(boot);
    document.documentElement.classList.add("boot-landing");
    renderPage();
    expect(document.getElementById("boot-landing")).toBeNull();
    expect(document.documentElement).not.toHaveClass("boot-landing");
  });

  it("reads the evening as listings, each row's time spoken with its title", () => {
    renderPage();
    expect(screen.getByRole("heading", { level: 2, name: "8:00 PM. Press Play" })).toBeInTheDocument();
    expect(screen.getByText("Your history lives on your own server.")).toBeInTheDocument();
  });

  it("says who sees what, addons and TMDB included", () => {
    renderPage();
    const sees = screen.getByText("Your addons and TMDB").closest("div");
    expect(sees).toHaveTextContent("Which titles you open.");
    expect(screen.getByText("Trakt, Simkl or an AI provider").closest("div")).toHaveTextContent("only if you connect them");
    expect(screen.getByText("Nothing about what you watch. No analytics, no crash reports.")).toBeInTheDocument();
    expect(screen.queryByText("No account to make.")).not.toBeInTheDocument();
  });

  it("doesn't promise no crash reports on a server that sends them", () => {
    window.__FETCH_SENTRY_DSN__ = "https://key@errors.example.com/1";
    renderPage();
    expect(screen.queryByText(/no crash reports/i)).not.toBeInTheDocument();
    expect(screen.getByText(/reports its own errors to whoever runs it/)).toBeInTheDocument();
  });

  // The stills are CC BY: the credit is a condition of using them.
  it("credits the film stills", () => {
    renderPage();
    expect(screen.getByRole("link", { name: "Film stills: Blender Foundation, CC BY" })).toHaveAttribute(
      "href",
      expect.stringContaining("docs/third-party/film-stills.md"),
    );
  });

  // WCAG 2.2.2: the one thing that loops can be stopped.
  it("has a pause button on the looping remote", async () => {
    const user = userEvent.setup();
    renderPage();
    await user.click(screen.getByRole("button", { name: "Pause the remote animation" }));
    expect(screen.getByRole("button", { name: "Play the remote animation" })).toBeInTheDocument();
  });
});
