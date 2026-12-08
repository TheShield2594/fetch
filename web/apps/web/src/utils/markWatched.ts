import { api, OfflineWriteQueuedError, runtimeConfig } from "../api";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "./userMessage";

/*
 * The writes and toasts behind the Shelf's Mark watched buttons: a card's
 * (CardQuickActions) and an Up next row's (useMarkNextEpisode). A module of
 * its own, loaded on the click: drawn on every Shelf card, this would
 * otherwise sit in the app's first load (its bundle budget is checked in CI).
 */

/** The second toast action after a mark that skipped the "When did you watch?" dialog (#1213). */
export const CHANGE_DATE_LABEL = "Change date";

/** The card's own callbacks, by ref: read when the mark (or its Undo) lands. */
type Callback = { readonly current: (() => void) | undefined };

type CardMark = {
  title: { imdbId: string; name: string };
  showToast: ShowToast;
  onWatched: Callback;
  onUnwatched: Callback;
};

/**
 * A show's next episode, marked now. A card knows nothing of how far into a
 * show you are, so there is no episode for the watch dialog to name — the
 * server picks it (the one after your latest, or S1 E1) and says which, and
 * the toast names it with an Undo that takes exactly that one back.
 */
export async function markNextEpisodeFromCard({ title, showToast, onWatched, onUnwatched }: CardMark): Promise<void> {
  const profileId = runtimeConfig.getProfileId();
  try {
    const marked = await api.markNextEpisodeWatched(title.imdbId);
    onWatched.current?.();
    if (!marked) {
      showToast(`Marked the next episode of ${title.name}`, "success");
      return;
    }
    const episode = `S${marked.season} E${marked.episode}`;
    showToast(`Marked ${episode} of ${title.name}`, "success", {
      action: {
        label: "Undo",
        onAction: () => {
          if (runtimeConfig.getProfileId() !== profileId) {
            showToast(`Couldn't undo: ${episode} of ${title.name} was marked on another profile`, "error");
            return;
          }
          void api
            .unmarkEpisodeWatched(title.imdbId, marked.season, marked.episode)
            .then(() => onUnwatched.current?.())
            .catch((err: unknown) => showToast(userMessage(err, `Couldn't unmark ${episode}`), "error"));
        },
      },
    });
  } catch (err) {
    if (err instanceof OfflineWriteQueuedError) {
      showToast(err.message, "info");
      // Queued is as good as written for the card, as it is for a film.
      onWatched.current?.();
      return;
    }
    showToast(userMessage(err, "Couldn't mark that episode"), "error");
  }
}

/** A film logged from the watch dialog. Throws what the dialog should show; a write queued offline is not a failure. */
export async function logFilmFromCard({
  title,
  when,
  showToast,
  onWatched,
}: CardMark & { when: { watchedAt: string; dateUnknown?: boolean | undefined } }): Promise<void> {
  try {
    await api.logWatch({ type: "movie", imdbId: title.imdbId, watchedAt: when.watchedAt, dateUnknown: when.dateUnknown });
  } catch (err) {
    if (!(err instanceof OfflineWriteQueuedError)) throw err;
    showToast(err.message, "info");
    onWatched.current?.();
    return;
  }
  showToast(`Marked ${title.name} watched`, "success");
  onWatched.current?.();
}

/** A film logged at `watchedAt` without the dialog, with Undo and Change date on the toast (#1213). */
export async function quickLogFilm({
  title,
  watchedAt,
  showToast,
  onWatched,
  onUnwatched,
  askWhen,
}: CardMark & {
  watchedAt: string;
  /** Opens the dialog, after Change date has taken the quick log back. */
  askWhen: () => void;
}): Promise<void> {
  let id: string | undefined;
  try {
    id = (await api.logWatch({ type: "movie", imdbId: title.imdbId, watchedAt }))?.watchEvent?.id;
  } catch (err) {
    if (err instanceof OfflineWriteQueuedError) {
      showToast(err.message, "info");
      onWatched.current?.();
    } else {
      showToast(userMessage(err, "Couldn't mark it watched"), "error");
    }
    return;
  }
  const undo = (eventId: string) =>
    api.deleteWatchEvent(eventId).then(
      () => {
        onUnwatched.current?.();
        return true;
      },
      (err: unknown) => {
        showToast(userMessage(err, "Couldn't undo that watch"), "error");
        return false;
      }
    );
  showToast(
    `Marked ${title.name} watched`,
    "success",
    id
      ? {
          action: { label: "Undo", onAction: () => void undo(id) },
          secondaryAction: {
            label: CHANGE_DATE_LABEL,
            onAction: () => void undo(id).then((undone) => undone && askWhen()),
          },
        }
      : undefined
  );
  onWatched.current?.();
}

/**
 * A show's next episode marked at `when`, for an Up next row, with a toast
 * naming what the server marked and an Undo for exactly that; and, after a
 * mark that skipped the dialog (#1213), Change date. Throws when the mark
 * fails.
 */
export async function markNextEpisodeAt({
  imdbId,
  name,
  when,
  profileId,
  showToast,
  changed,
  onChangeDate,
}: {
  imdbId: string;
  name: string;
  when: { watchedAt: string; dateUnknown?: boolean | undefined };
  /** The profile the mark is recorded against, which the Undo must match. */
  profileId: ReturnType<typeof runtimeConfig.getProfileId>;
  showToast: ShowToast;
  changed: () => Promise<unknown>;
  /** Given for a mark that skipped the dialog: opens it for that episode. */
  onChangeDate?: ((season: number, episode: number) => void) | undefined;
}): Promise<void> {
  // What the server marked, which is not always what the card showed: a card
  // can be stale if another device moved the show on. An API from before the
  // answer had a body (204) can't say, so that toast names no episode and
  // offers no Undo — one aimed at the card's guess could take back the wrong
  // episode.
  const marked = await api.markNextEpisodeWatched(imdbId, { watchedAt: when.watchedAt, dateUnknown: when.dateUnknown });
  if (!marked) {
    showToast(`Marked the next episode of ${name}`, "success");
    return;
  }
  const { season, episode: episodeNumber } = marked;
  const episode = `S${season} E${episodeNumber}`;
  // Resolves true once the mark is taken back.
  const undo = (): Promise<boolean> => {
    if (runtimeConfig.getProfileId() !== profileId) {
      showToast(`Couldn't undo: ${episode} of ${name} was marked on another profile`, "error");
      return Promise.resolve(false);
    }
    return api
      .unmarkEpisodeWatched(imdbId, season, episodeNumber)
      .then(changed)
      .then(() => true)
      .catch((err: unknown) => {
        showToast(userMessage(err, `Couldn't unmark ${episode}`), "error");
        return false;
      });
  };
  showToast(`Marked ${episode} of ${name}`, "success", {
    action: { label: "Undo", onAction: () => void undo() },
    secondaryAction: onChangeDate
      ? {
          label: CHANGE_DATE_LABEL,
          onAction: () => void undo().then((undone) => undone && onChangeDate(season, episodeNumber)),
        }
      : undefined,
  });
}
