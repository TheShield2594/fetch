import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TmdbSettings } from "./TmdbSettings";

const getTmdbStatus = vi.fn();
const setTmdbKey = vi.fn();
const removeTmdbKey = vi.fn();

vi.mock("../../api", () => ({
  api: {
    getTmdbStatus: () => getTmdbStatus(),
    setTmdbKey: (apiKey: string) => setTmdbKey(apiKey),
    removeTmdbKey: () => removeTmdbKey(),
  },
}));

beforeEach(() => {
  getTmdbStatus.mockReset().mockResolvedValue({ configured: false, source: null });
  setTmdbKey.mockReset().mockResolvedValue({ configured: true, source: "db" });
  removeTmdbKey.mockReset().mockResolvedValue({ configured: false, source: null });
});

async function renderLoaded() {
  render(<TmdbSettings />);
  await screen.findByLabelText("TMDB API key");
}

describe("TmdbSettings", () => {
  it("saves a pasted key and reports it active", async () => {
    await renderLoaded();

    await userEvent.type(screen.getByLabelText("TMDB API key"), "  a-key  ");
    await userEvent.click(screen.getByRole("button", { name: /save tmdb key/i }));

    await waitFor(() => expect(setTmdbKey).toHaveBeenCalledWith("a-key"));
    expect(await screen.findByText("Active")).toBeInTheDocument();
    // Cleared, so the next paste isn't appended to the key just saved.
    expect(screen.getByLabelText("TMDB API key")).toHaveValue("");
  });

  it("says why the status couldn't be read, and still offers the form", async () => {
    getTmdbStatus.mockRejectedValue(new Error("Server unreachable"));
    render(<TmdbSettings />);

    expect(await screen.findByRole("alert")).toHaveTextContent("Server unreachable");
    expect(screen.getByLabelText("TMDB API key")).toBeInTheDocument();
    expect(screen.getByText("Not configured")).toBeInTheDocument();
  });

  it("surfaces the reason a key was rejected", async () => {
    setTmdbKey.mockRejectedValue(new Error("TMDB rejected that API key"));
    await renderLoaded();

    await userEvent.type(screen.getByLabelText("TMDB API key"), "wrong");
    await userEvent.click(screen.getByRole("button", { name: /save tmdb key/i }));

    expect(await screen.findByText(/tmdb rejected that api key/i)).toBeInTheDocument();
  });

  // Removing can only clear a key this app saved, so offering it against an
  // environment-provided key would be a button that does nothing.
  it("offers no removal for a key that comes from the environment", async () => {
    getTmdbStatus.mockResolvedValue({ configured: true, source: "env" });
    await renderLoaded();

    expect(screen.getByText(/active \(environment\)/i)).toBeInTheDocument();
    expect(screen.getByText(/TMDB_API_KEY/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /remove key/i })).not.toBeInTheDocument();
  });

  it("keeps the form available so a saved key can be replaced in one step", async () => {
    getTmdbStatus.mockResolvedValue({ configured: true, source: "db" });
    await renderLoaded();

    expect(screen.getByRole("button", { name: /replace tmdb key/i })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: /remove key/i })).toBeInTheDocument();
  });

  it("shows the environment key that removal falls back to", async () => {
    getTmdbStatus.mockResolvedValue({ configured: true, source: "db" });
    removeTmdbKey.mockResolvedValue({ configured: true, source: "env" });
    await renderLoaded();

    await userEvent.click(screen.getByRole("button", { name: /remove key/i }));
    // It asks first, naming what stops.
    expect(removeTmdbKey).not.toHaveBeenCalled();
    const confirm = screen.getByRole("alertdialog", { name: "Remove the TMDB key" });
    expect(confirm).toHaveTextContent("Search, posters and metadata refreshes stop working");
    await userEvent.click(within(confirm).getByRole("button", { name: "Remove key" }));

    expect(await screen.findByText(/active \(environment\)/i)).toBeInTheDocument();
  });

  // #1138: in Settings the panel is on its own, so it keeps the intro that says
  // what TMDB provides and where a free key comes from.
  it("keeps the intro paragraph in Settings", async () => {
    await renderLoaded();

    expect(screen.getByText(/without a key, searching and metadata refreshes stop working/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "themoviedb.org" })).toHaveAttribute(
      "href",
      "https://www.themoviedb.org/settings/api",
    );
  });

  // The wizard's step heading already says those two things; the panel would
  // repeat them a second time on the same card.
  it("drops the intro paragraph when embedded", async () => {
    render(<TmdbSettings embedded />);
    await screen.findByLabelText("TMDB API key");

    expect(screen.queryByText(/without a key, searching and metadata refreshes stop working/i)).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "themoviedb.org" })).not.toBeInTheDocument();
  });
});
