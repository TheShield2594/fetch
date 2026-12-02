import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { TraktSettings } from "./TraktSettings";

const getTraktStatus = vi.fn();
const traktDisconnect = vi.fn();
const traktImport = vi.fn();

vi.mock("../../api", () => ({
  api: {
    getTraktStatus: () => getTraktStatus(),
    getTraktOAuthUrl: () => Promise.resolve({ url: "https://trakt.tv/oauth" }),
    traktDisconnect: () => traktDisconnect(),
    traktImport: () => traktImport(),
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

    await userEvent.click(screen.getByRole("button", { name: /run full import/i }));
    expect(await screen.findByText("Import failed upstream")).toBeInTheDocument();

    returnToTab();
    await waitFor(() => expect(getTraktStatus).toHaveBeenCalledTimes(2));
    expect(screen.getByText("Import failed upstream")).toBeInTheDocument();
  });
});
