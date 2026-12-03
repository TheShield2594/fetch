import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { SIGN_IN_POLL_LIMIT_MS, SIGN_IN_POLL_MS, TraktSettings } from "./TraktSettings";

const getTraktStatus = vi.fn();
const traktDisconnect = vi.fn();
const traktImport = vi.fn();
const traktSync = vi.fn();

vi.mock("../../api", () => ({
  api: {
    getTraktStatus: () => getTraktStatus(),
    getTraktOAuthUrl: () => Promise.resolve({ url: "https://trakt.tv/oauth" }),
    traktDisconnect: () => traktDisconnect(),
    traktImport: () => traktImport(),
    traktSync: () => traktSync(),
  },
}));

const connected = { connected: true, configured: true };

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

function returnToTab() {
  act(() => {
    document.dispatchEvent(new Event("visibilitychange"));
  });
}

beforeEach(() => {
  getTraktStatus.mockReset().mockResolvedValue(connected);
  traktDisconnect.mockReset().mockResolvedValue(undefined);
  traktImport.mockReset().mockResolvedValue({ imported: {} });
  traktSync.mockReset().mockResolvedValue({ importedWatchEvents: { movies: 0, episodes: 0 }, watchlist: { addedLocally: 0 } });
});

describe("TraktSettings", () => {
  // A check that read "connected" before the disconnect must not put the
  // panel back to Connected when it answers afterwards.
  it("ignores a status check that was in flight when disconnect succeeded", async () => {
    render(<TraktSettings />);
    await screen.findByText("Connected");

    const pending = deferred<typeof connected>();
    getTraktStatus.mockReturnValueOnce(pending.promise);
    returnToTab();

    await userEvent.click(screen.getByRole("button", { name: /disconnect/i }));
    // It asks first; nothing is sent until the second press.
    expect(traktDisconnect).not.toHaveBeenCalled();
    await userEvent.click(within(screen.getByRole("alertdialog", { name: "Disconnect Trakt" })).getByRole("button", { name: "Disconnect" }));
    expect(await screen.findByText("Not connected")).toBeInTheDocument();

    await act(async () => {
      pending.resolve(connected);
      await pending.promise;
    });
    expect(screen.getByText("Not connected")).toBeInTheDocument();
  });

  it("ignores an older status answer that lands after a newer one", async () => {
    const first = deferred<{ connected: boolean; configured: boolean }>();
    getTraktStatus.mockReturnValueOnce(first.promise);
    render(<TraktSettings />);

    returnToTab();
    expect(await screen.findByText("Connected")).toBeInTheDocument();

    await act(async () => {
      first.resolve({ connected: false, configured: true });
      await first.promise;
    });
    expect(screen.getByText("Connected")).toBeInTheDocument();
  });

  it("keeps an import failure when a status refresh succeeds", async () => {
    traktImport.mockRejectedValue(new Error("Import failed upstream"));
    render(<TraktSettings />);
    await screen.findByText("Connected");

    await userEvent.click(screen.getByRole("button", { name: /import everything again/i }));
    expect(await screen.findByText(/Import failed upstream/)).toBeInTheDocument();

    returnToTab();
    await waitFor(() => expect(getTraktStatus).toHaveBeenCalledTimes(2));
    expect(screen.getByText(/Import failed upstream/)).toBeInTheDocument();
  });

  it("offers the same two actions as the other trackers, in the same words", async () => {
    render(<TraktSettings />);
    await screen.findByText("Connected");

    expect(screen.getByRole("button", { name: "Sync now" })).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Import everything again" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /run full import/i })).not.toBeInTheDocument();
  });

  it("syncs what is new, and says what came in", async () => {
    traktSync.mockResolvedValue({ importedWatchEvents: { movies: 2, episodes: 5 }, watchlist: { addedLocally: 1 } });
    render(<TraktSettings />);
    await screen.findByText("Connected");

    await userEvent.click(screen.getByRole("button", { name: "Sync now" }));

    expect(await screen.findByText("Brought in 2 films, 5 episodes, 1 on the Watchlist.")).toBeInTheDocument();
    expect(traktImport).not.toHaveBeenCalled();
  });

  it("says when resume points didn't come in, though the rest of the sync did", async () => {
    traktSync.mockResolvedValue({
      importedWatchEvents: { movies: 1, episodes: 0 },
      watchlist: { addedLocally: 0 },
      playback: { error: "Trakt playback sync failed" },
    });
    render(<TraktSettings />);
    await screen.findByText("Connected");

    await userEvent.click(screen.getByRole("button", { name: "Sync now" }));

    expect(await screen.findByText("Brought in 1 film.")).toBeInTheDocument();
    const alert = screen.getByRole("alert");
    expect(alert).toHaveTextContent("Couldn't sync with Trakt: resume points didn't come in");
    expect(within(alert).getByRole("button", { name: "Retry" })).toBeInTheDocument();
  });

  it("drops a failed action's Retry once Trakt is disconnected", async () => {
    traktImport.mockRejectedValueOnce(new Error("Trakt is down"));
    render(<TraktSettings />);
    await screen.findByText("Connected");
    await userEvent.click(screen.getByRole("button", { name: "Import everything again" }));
    await screen.findByRole("button", { name: "Retry" });

    await userEvent.click(screen.getByRole("button", { name: /disconnect/i }));
    await userEvent.click(within(screen.getByRole("alertdialog", { name: "Disconnect Trakt" })).getByRole("button", { name: "Disconnect" }));

    expect(await screen.findByText("Not connected")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Retry" })).not.toBeInTheDocument();
  });

  it("says which action failed and why, and retries it", async () => {
    traktImport.mockRejectedValueOnce(new Error("Trakt is down for maintenance"));
    render(<TraktSettings />);
    await screen.findByText("Connected");

    await userEvent.click(screen.getByRole("button", { name: "Import everything again" }));
    const alert = await screen.findByRole("alert");
    expect(alert).toHaveTextContent("Couldn't import everything from Trakt: Trakt is down for maintenance");

    await userEvent.click(within(alert).getByRole("button", { name: "Retry" }));
    await waitFor(() => expect(traktImport).toHaveBeenCalledTimes(2));
    expect(await screen.findByText(/Already up to date/)).toBeInTheDocument();
    expect(screen.queryByRole("alert")).not.toBeInTheDocument();
  });

  // The callback opens in another tab with no opener, so the panel has to
  // notice the sign-in itself (#1156).
  it("notices a sign-in completed in another tab without a reload", async () => {
    const open = vi.spyOn(window, "open").mockReturnValue(null);
    getTraktStatus.mockResolvedValue({ connected: false, configured: true });
    render(<TraktSettings />);
    await userEvent.click(await screen.findByRole("button", { name: "Connect Trakt" }));
    expect(open).toHaveBeenCalled();
    expect(screen.getByText(/finish signing in on trakt\.tv/i)).toBeInTheDocument();

    getTraktStatus.mockResolvedValue(connected);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, SIGN_IN_POLL_MS + 100));
    });
    expect(await screen.findByText("Connected")).toBeInTheDocument();
    expect(screen.queryByText(/finish signing in/i)).not.toBeInTheDocument();
    open.mockRestore();
  }, 10_000);

  it("asks again on each Connect, even after an earlier attempt stopped asking", async () => {
    const open = vi.spyOn(window, "open").mockReturnValue(null);
    getTraktStatus.mockResolvedValue({ connected: false, configured: true });
    render(<TraktSettings />);
    await userEvent.click(await screen.findByRole("button", { name: "Connect Trakt" }));

    // The first attempt's window runs out: it stops promising to update itself.
    const realNow = Date.now.bind(Date);
    const now = vi.spyOn(Date, "now").mockImplementation(() => realNow() + SIGN_IN_POLL_LIMIT_MS);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, SIGN_IN_POLL_MS + 100));
    });
    expect(screen.getByText(/use check again/i)).toBeInTheDocument();

    // A second Connect asks again by itself, and sees the sign-in land.
    await userEvent.click(screen.getByRole("button", { name: "Connect Trakt" }));
    expect(screen.getByText(/updates by itself/i)).toBeInTheDocument();
    getTraktStatus.mockResolvedValue(connected);
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, SIGN_IN_POLL_MS + 100));
    });
    expect(await screen.findByText("Connected")).toBeInTheDocument();
    now.mockRestore();
    open.mockRestore();
  }, 15_000);

  it("keeps Sync for a token past its expiry: the server renews it on the next request", async () => {
    getTraktStatus.mockResolvedValue({ ...connected, expiresAt: "2020-01-01T00:00:00.000Z", needsReconnect: false });
    render(<TraktSettings />);
    expect(await screen.findByRole("button", { name: /sync now/i })).toBeInTheDocument();
    expect(screen.queryByText("Token expired")).not.toBeInTheDocument();
  });

  it("calls a refused sign-in what it is, and offers Reconnect instead of Sync", async () => {
    getTraktStatus.mockResolvedValue({ ...connected, expiresAt: "2020-01-01T00:00:00.000Z", needsReconnect: true });
    render(<TraktSettings />);
    expect(await screen.findByText("Token expired")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Reconnect Trakt" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: /sync now/i })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: /disconnect/i })).toBeInTheDocument();
  });
});
