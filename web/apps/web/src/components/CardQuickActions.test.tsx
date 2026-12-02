import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ToastProvider } from "../hooks/useToast";
import { LONG_PRESS_MS } from "../hooks/useLongPress";
import { type CardActionsConfig, useCardActions } from "./CardQuickActions";
import { PosterCard } from "./PosterCard";

vi.mock("../api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("../api")>();
  return {
    ...actual,
    api: {
      addToList: vi.fn(),
      removeFromList: vi.fn(),
      logWatch: vi.fn(),
      markNextEpisodeWatched: vi.fn(),
      unmarkEpisodeWatched: vi.fn(),
      getRating: vi.fn(),
      setRating: vi.fn(),
      deleteRating: vi.fn(),
      getMeta: vi.fn(),
    },
  };
});

const { api, ApiError } = await import("../api");

function Card({ config, onOpen }: { config: CardActionsConfig; onOpen: () => void }) {
  const quick = useCardActions(config);
  return (
    <PosterCard
      poster={null}
      name={config.title.name}
      onOpen={onOpen}
      watched={config.watched}
      actions={quick.cluster}
      onLongPress={quick.onLongPress}
    >
      {quick.overlays}
    </PosterCard>
  );
}

const config = (over: Partial<CardActionsConfig> = {}): CardActionsConfig => ({
  title: { type: "series", imdbId: "tt9", name: "The Long Shore" },
  watchlist: { list: { id: "wl", name: "Watchlist" }, member: false, onChange: vi.fn() },
  watched: false,
  ...over,
});

function renderCard(cfg: CardActionsConfig, onOpen = vi.fn()) {
  render(
    <ToastProvider>
      <Card config={cfg} onOpen={onOpen} />
    </ToastProvider>
  );
  return onOpen;
}

beforeEach(() => {
  vi.mocked(api.addToList).mockResolvedValue(undefined);
  vi.mocked(api.markNextEpisodeWatched).mockResolvedValue({ season: 1, episode: 1 });
  vi.mocked(api.getRating).mockRejectedValue(new ApiError("Not found", 404));
});

afterEach(() => {
  vi.useRealTimers();
});

describe("CardQuickActions", () => {
  it("offers the watchlist, a watch and a rating as named buttons on the card", async () => {
    const user = userEvent.setup();
    const cfg = config();
    renderCard(cfg);

    const group = screen.getByRole("group", { name: "Quick actions for The Long Shore" });
    await user.click(within(group).getByRole("button", { name: "Add The Long Shore to Watchlist" }));
    await waitFor(() =>
      expect(api.addToList).toHaveBeenCalledWith("wl", { type: "series", imdbId: "tt9", title: "The Long Shore" })
    );
    expect(cfg.watchlist?.onChange).toHaveBeenCalledWith(true);
    expect(within(group).getByRole("button", { name: "Rate The Long Shore" })).toBeInTheDocument();
  });

  it("marks a show's next episode from the card, and says which one", async () => {
    const user = userEvent.setup();
    const onWatched = vi.fn();
    renderCard(config({ onWatched }));

    await user.click(screen.getByRole("button", { name: "Mark the next episode of The Long Shore watched" }));

    await waitFor(() => expect(api.markNextEpisodeWatched).toHaveBeenCalledWith("tt9"));
    expect(await screen.findByText("Marked S1 E1 of The Long Shore")).toBeInTheDocument();
    expect(onWatched).toHaveBeenCalled();
  });

  it("tells the page when a show's next episode is queued offline", async () => {
    const user = userEvent.setup();
    const { OfflineWriteQueuedError } = await import("../api");
    vi.mocked(api.markNextEpisodeWatched).mockRejectedValueOnce(new OfflineWriteQueuedError());
    const onWatched = vi.fn();
    renderCard(config({ onWatched }));

    await user.click(screen.getByRole("button", { name: "Mark the next episode of The Long Shore watched" }));

    expect(await screen.findByText(/saved offline/i)).toBeInTheDocument();
    expect(onWatched).toHaveBeenCalledTimes(1);
  });

  // Whether the show is still watched after the Undo depends on its other
  // plays, so the page is told the watch went, not that one came in.
  it("reports an undone episode as unwatched, not watched", async () => {
    const user = userEvent.setup();
    vi.mocked(api.unmarkEpisodeWatched).mockResolvedValue(undefined);
    const onWatched = vi.fn();
    const onUnwatched = vi.fn();
    renderCard(config({ onWatched, onUnwatched }));

    await user.click(screen.getByRole("button", { name: "Mark the next episode of The Long Shore watched" }));
    await user.click(await screen.findByRole("button", { name: "Undo" }));

    await waitFor(() => expect(onUnwatched).toHaveBeenCalledTimes(1));
    expect(api.unmarkEpisodeWatched).toHaveBeenCalledWith("tt9", 1, 1);
    expect(onWatched).toHaveBeenCalledTimes(1);
  });

  it("tells the page once its watchlist write has stuck", async () => {
    const user = userEvent.setup();
    const onSaved = vi.fn();
    renderCard(config({ watchlist: { list: { id: "wl", name: "Watchlist" }, member: false, onChange: vi.fn(), onSaved } }));

    await user.click(screen.getByRole("button", { name: "Add The Long Shore to Watchlist" }));

    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(true));
  });

  it("asks when a film was watched before logging it", async () => {
    const user = userEvent.setup();
    vi.mocked(api.logWatch).mockResolvedValue({ watchEvent: { id: "w1" } });
    renderCard(config({ title: { type: "movie", imdbId: "tt1", name: "Understudy" }, watched: true }));

    await user.click(screen.getByRole("button", { name: "Mark Understudy watched again" }));
    await user.click(await screen.findByRole("button", { name: "Just now" }));

    await waitFor(() => expect(api.logWatch).toHaveBeenCalledWith(expect.objectContaining({ type: "movie", imdbId: "tt1" })));
  });

  it("opens the sheet on a long touch, and the tap that ends it does not also open the title", async () => {
    vi.useFakeTimers();
    const onOpen = renderCard(config());
    const card = screen.getByRole("button", { name: "Open details for The Long Shore" });

    fireEvent.pointerDown(card, { pointerType: "touch", clientX: 10, clientY: 10 });
    act(() => {
      vi.advanceTimersByTime(LONG_PRESS_MS);
    });
    fireEvent.pointerUp(card, { pointerType: "touch" });
    fireEvent.click(card);

    // The sheet loads on first use, so it is waited for (on real timers).
    vi.useRealTimers();
    const sheet = await screen.findByRole("dialog", { name: "The Long Shore" });
    expect(within(sheet).getByRole("button", { name: "Add to Watchlist" })).toBeInTheDocument();
    expect(within(sheet).getByRole("button", { name: "Mark next episode watched" })).toBeInTheDocument();
    expect(onOpen).not.toHaveBeenCalled();
  });

  it("treats a touch that moves as a scroll, not a press", () => {
    vi.useFakeTimers();
    renderCard(config());
    const card = screen.getByRole("button", { name: "Open details for The Long Shore" });

    fireEvent.pointerDown(card, { pointerType: "touch", clientX: 10, clientY: 10 });
    fireEvent.pointerMove(card, { pointerType: "touch", clientX: 10, clientY: 60 });
    act(() => {
      vi.advanceTimersByTime(LONG_PRESS_MS);
    });

    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("leaves a mouse's press alone: it has hover and a right-click of its own", () => {
    vi.useFakeTimers();
    const onOpen = renderCard(config());
    const card = screen.getByRole("button", { name: "Open details for The Long Shore" });

    fireEvent.pointerDown(card, { pointerType: "mouse" });
    act(() => {
      vi.advanceTimersByTime(LONG_PRESS_MS);
    });
    fireEvent.click(card);

    expect(screen.queryByRole("dialog")).toBeNull();
    expect(onOpen).toHaveBeenCalled();
  });
});
