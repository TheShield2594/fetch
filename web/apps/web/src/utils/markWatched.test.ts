import { beforeEach, describe, expect, it, type Mock, vi } from "vitest";
import type { ShowToast } from "../hooks/useToast";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return { ...actual, api: { logWatch: vi.fn(), deleteWatchEvent: vi.fn() } };
});

const { api } = await import("../api");
const { quickLogFilm, logFilmFromCard, CHANGE_DATE_LABEL } = await import("./markWatched");

const title = { imdbId: "tt0133093", name: "The Matrix" };

describe("a card's quick film log (#1213)", () => {
  let showToast: Mock<ShowToast>;
  let onWatched: { current: Mock<() => void> };
  let onUnwatched: { current: Mock<() => void> };

  beforeEach(() => {
    vi.clearAllMocks();
    showToast = vi.fn<ShowToast>();
    onWatched = { current: vi.fn<() => void>() };
    onUnwatched = { current: vi.fn<() => void>() };
  });

  const run = (askWhen = vi.fn()) =>
    quickLogFilm({ title, watchedAt: "2026-12-08T20:00:00.000Z", showToast, onWatched, onUnwatched, askWhen });

  it("logs the film and offers Undo and Change date", async () => {
    vi.mocked(api.logWatch).mockResolvedValue({ watchEvent: { id: "ev-1" } } as never);
    vi.mocked(api.deleteWatchEvent).mockResolvedValue(undefined as never);
    const askWhen = vi.fn();
    await run(askWhen);

    expect(api.logWatch).toHaveBeenCalledWith({ type: "movie", imdbId: title.imdbId, watchedAt: "2026-12-08T20:00:00.000Z" });
    expect(onWatched.current).toHaveBeenCalledOnce();
    const options = showToast.mock.calls[0]?.[2];
    expect(options?.action?.label).toBe("Undo");
    expect(options?.secondaryAction?.label).toBe(CHANGE_DATE_LABEL);

    options?.secondaryAction?.onAction();
    await vi.waitFor(() => expect(askWhen).toHaveBeenCalledOnce());
    expect(api.deleteWatchEvent).toHaveBeenCalledWith("ev-1");
    expect(onUnwatched.current).toHaveBeenCalledOnce();
  });

  it("does not reopen the dialog when the Undo fails", async () => {
    vi.mocked(api.logWatch).mockResolvedValue({ watchEvent: { id: "ev-1" } } as never);
    vi.mocked(api.deleteWatchEvent).mockRejectedValue(new Error("offline"));
    const askWhen = vi.fn();
    await run(askWhen);

    showToast.mock.calls[0]?.[2]?.secondaryAction?.onAction();
    await vi.waitFor(() => expect(showToast).toHaveBeenCalledTimes(2));
    expect(showToast.mock.calls[1]?.[1]).toBe("error");
    expect(askWhen).not.toHaveBeenCalled();
  });

  it("says so when the log fails, and marks nothing", async () => {
    vi.mocked(api.logWatch).mockRejectedValue(new Error("server down"));
    await run();

    expect(showToast).toHaveBeenCalledWith(expect.any(String), "error");
    expect(onWatched.current).not.toHaveBeenCalled();
  });

  it("lets the dialog show a failed log from the dialog", async () => {
    vi.mocked(api.logWatch).mockRejectedValue(new Error("server down"));
    await expect(
      logFilmFromCard({ title, when: { watchedAt: "2026-12-08T20:00:00.000Z" }, showToast, onWatched, onUnwatched })
    ).rejects.toThrow("server down");
  });
});
