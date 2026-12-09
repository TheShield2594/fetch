import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { formatHelpCodeInput, HelpPage } from "./HelpPage";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual };
});
vi.mock("../api/help", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../api/help")>()),
  helpApi: { joinHelpSession: vi.fn() },
}));

const { ApiError } = await import("../api");
const { helpApi } = await import("../api/help");
const joinHelpSession = vi.mocked(helpApi.joinHelpSession);

const SESSION = {
  id: "5b0e7f43-1b9e-4a39-9f43-0a3c55c6b0a1",
  deviceName: "Mum's TV",
  profile: { id: "p-mum", name: "Mum" },
  addonsProfileId: "p-mum",
  expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
  open: true,
  report: null,
  reportAt: null,
};

function renderPage(path = "/help") {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/help" element={<HelpPage />} />
        <Route path="/help/:sessionId" element={<p>session page</p>} />
      </Routes>
    </MemoryRouter>
  );
}

const codeField = () => screen.getByLabelText("Code on the TV");

beforeEach(() => {
  joinHelpSession.mockReset();
});

describe("formatHelpCodeInput", () => {
  it.each([
    ["abc def", "ABC-DEF"],
    ["ABC-DEF", "ABC-DEF"],
    ["abcdef", "ABC-DEF"],
    [" a b c - d e f ", "ABC-DEF"],
    ["ab", "AB"],
    ["abcd", "ABC-D"],
    ["abcdefgh", "ABC-DEF"],
  ])("reads %j as %j", (typed, shown) => {
    expect(formatHelpCodeInput(typed)).toBe(shown);
  });
});

describe("HelpPage", () => {
  it("tidies the code as it is typed, joins with it, and opens the session", async () => {
    const user = userEvent.setup();
    joinHelpSession.mockResolvedValue({ session: SESSION });
    renderPage();

    await user.type(codeField(), "abc def");
    expect(codeField()).toHaveValue("ABC-DEF");
    await user.click(screen.getByRole("button", { name: "Start helping" }));

    await waitFor(() => expect(joinHelpSession).toHaveBeenCalledWith("ABC-DEF"));
    expect(await screen.findByText("session page")).toBeInTheDocument();
  });

  it("fills the code in from the link", () => {
    renderPage("/help?code=xyz-234");
    expect(codeField()).toHaveValue("XYZ-234");
  });

  it("says what's missing instead of sending a short code", async () => {
    const user = userEvent.setup();
    renderPage();

    await user.click(screen.getByRole("button", { name: "Start helping" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Type the code the TV shows.");

    await user.type(codeField(), "abcd");
    await user.click(screen.getByRole("button", { name: "Start helping" }));
    expect(screen.getByRole("alert")).toHaveTextContent("The code has 6 letters and numbers; this has 4.");
    expect(codeField()).toHaveAttribute("aria-invalid", "true");
    expect(joinHelpSession).not.toHaveBeenCalled();
  });

  it("says a wrong or expired code plainly", async () => {
    const user = userEvent.setup();
    joinHelpSession.mockRejectedValue(new ApiError("Not found", 404));
    renderPage();

    await user.type(codeField(), "ABCDEF");
    await user.click(screen.getByRole("button", { name: "Start helping" }));

    expect(await screen.findByRole("alert")).toHaveTextContent(
      "That code is wrong or has expired. Ask for the code on the TV again."
    );
    expect(screen.queryByText("session page")).not.toBeInTheDocument();
  });

  it("says how long to wait after too many wrong codes", async () => {
    const user = userEvent.setup();
    joinHelpSession.mockRejectedValue(new ApiError("Slow down", 429, undefined, 290));
    renderPage();

    await user.type(codeField(), "ABCDEF");
    await user.click(screen.getByRole("button", { name: "Start helping" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Too many wrong codes. Wait 5 minutes and try again.");
  });

  it("asks for a website sign-in when the server wants one", async () => {
    const user = userEvent.setup();
    joinHelpSession.mockRejectedValue(new ApiError("Forbidden", 403, "session_required"));
    renderPage();

    await user.type(codeField(), "ABCDEF");
    await user.click(screen.getByRole("button", { name: "Start helping" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Sign in to the Fetch website to help.");
  });
});
