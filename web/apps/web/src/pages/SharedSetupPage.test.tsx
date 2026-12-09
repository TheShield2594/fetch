import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SharedSetupPage, websiteOrigin } from "./SharedSetupPage";

vi.mock("../utils/setupShare", async (importOriginal) => ({
  ...(await importOriginal<typeof import("../utils/setupShare")>()),
  goToWebsite: vi.fn(),
}));

const { goToWebsite } = await import("../utils/setupShare");
const { runtimeConfig } = await import("../api");

const CODE = "ABCD-EFGH-JKMN";
const PATH = `/shared/setup/${CODE}?api=${encodeURIComponent("https://theirs.example/api")}`;
const SECRET_URL = "https://torrentio.strem.fun/realdebrid=SECRETKEY123/manifest.json";

const fetchMock = vi.fn();

function renderPage() {
  return render(
    <MemoryRouter initialEntries={[PATH]}>
      <Routes>
        <Route path="/shared/setup/:code" element={<SharedSetupPage />} />
        <Route path="/import-setup" element={<p>import page</p>} />
      </Routes>
    </MemoryRouter>
  );
}

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

beforeEach(() => {
  vi.clearAllMocks();
  window.history.replaceState(null, "", PATH);
  vi.stubGlobal("fetch", fetchMock);
  vi.spyOn(runtimeConfig, "hasSession").mockReturnValue(false);
  fetchMock.mockResolvedValue(
    json(200, {
      label: "Sam",
      expiresAt: "2026-12-16T12:00:00.000Z",
      addons: [
        { name: "Cinemeta", manifestUrl: "https://v3-cinemeta.strem.io/manifest.json" },
        { name: "Torrentio RD", manifestUrl: SECRET_URL },
      ],
      settings: { theme: "dark" },
    })
  );
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.history.replaceState(null, "", "/");
});

describe("SharedSetupPage", () => {
  it("shows who shared it and the addon names, never their addresses, without signing in", async () => {
    renderPage();

    expect(
      await screen.findByRole("heading", { level: 1, name: "Sam shared their Fetch setup with you" })
    ).toBeInTheDocument();
    expect(screen.getByRole("list", { name: "Addons" })).toHaveTextContent("Cinemeta");
    expect(screen.getByRole("list", { name: "Addons" })).toHaveTextContent("Torrentio RD");
    expect(screen.getByText("Their TV settings are included.")).toBeInTheDocument();
    expect(document.body.textContent).not.toContain("SECRETKEY123");
    expect(document.body.textContent).not.toContain("strem.io");

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toMatch(/\/shared\/setups\/ABCD-EFGH-JKMN$/);
    expect(init.credentials).toBe("omit");

    // The page's own address, to paste on their website.
    expect(screen.getByRole("textbox", { name: "This link" })).toHaveValue(window.location.href);
    // Signed out here: no button into this website's import.
    expect(screen.queryByRole("link", { name: /Add it to my profiles here/ })).toBeNull();
  });

  it("takes the visitor to Import a setup on the website they type, with this link", async () => {
    const user = userEvent.setup();
    renderPage();

    const field = await screen.findByRole("textbox", { name: /your Fetch website's address/ });
    await user.click(screen.getByRole("button", { name: /Go there/ }));
    expect(goToWebsite).not.toHaveBeenCalled();
    expect(screen.getByRole("alert")).toHaveTextContent("Type your Fetch website's address");

    await user.type(field, "my-fetch.example.org/");
    await user.click(screen.getByRole("button", { name: /Go there/ }));
    expect(goToWebsite).toHaveBeenCalledWith(
      `https://my-fetch.example.org/import-setup?link=${encodeURIComponent(window.location.href)}`
    );
  });

  it("offers this website's import when signed in here", async () => {
    vi.spyOn(runtimeConfig, "hasSession").mockReturnValue(true);
    const user = userEvent.setup();
    renderPage();

    const link = await screen.findByRole("link", { name: /Add it to my profiles here/ });
    expect(link).toHaveAttribute("href", `/import-setup?link=${encodeURIComponent(window.location.href)}`);
    await user.click(link);
    expect(await screen.findByText("import page")).toBeInTheDocument();
  });

  it("says plainly when the link was turned off or ran out", async () => {
    fetchMock.mockResolvedValue(json(404, { error: "Not found" }));
    renderPage();

    expect(await screen.findByRole("heading", { name: "This link doesn't work any more" })).toBeInTheDocument();
    expect(screen.getByText(/turned it off, or its week ran out/)).toBeInTheDocument();
  });

  it("says when the server couldn't be asked", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"));
    renderPage();

    await waitFor(() =>
      expect(screen.getByRole("heading", { name: "The shared setup couldn't be loaded" })).toBeInTheDocument()
    );
  });
});

describe("websiteOrigin", () => {
  it.each([
    ["fetch.example.com", "https://fetch.example.com"],
    ["https://fetch.example.com/tv", "https://fetch.example.com"],
    ["http://192.168.1.5:7002/", "http://192.168.1.5:7002"],
    ["http://localhost:7002", "http://localhost:7002"],
  ])("reads %s as %s", (typed, origin) => {
    expect(websiteOrigin(typed)).toBe(origin);
  });

  it.each(["", "   ", "fetch", "javascript:alert(1)", "ftp://fetch.example.com"])("refuses %j", (typed) => {
    expect(websiteOrigin(typed)).toBeNull();
  });
});
