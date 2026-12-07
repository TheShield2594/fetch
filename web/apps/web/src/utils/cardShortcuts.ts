import { api, ApiError, type MediaType } from "../api";
import type { ShowToast } from "../hooks/useToast";
import { userMessage } from "./userMessage";
import { STARS_MAX } from "./rating";

/**
 * Keyboard shortcuts on a focused card: W adds or removes it from the
 * Watchlist, M marks it watched, 1–5 rate it in stars.
 *
 * Each card's quick actions register their handlers against the card's root
 * element; one listener on the document (`installCardShortcuts` in
 * utils/cardKeys, fetched by the app shell once it has mounted, since nothing
 * is typed before the first paint) acts for whichever card's hit area has
 * focus. A card with no quick actions registers nothing and the keys do
 * nothing there.
 */

export type CardShortcutHandlers = {
  /** W: null where the profile has no watchlist. */
  watchlist: (() => void) | null;
  /** M. */
  markWatched: () => void;
  /** 1–5: stars, which the caller stores as 2–10. */
  rate: (stars: number) => void;
};

const registry = new WeakMap<Element, CardShortcutHandlers>();

/**
 * The card an element belongs to: the nearest ancestor with a `.card-hit`
 * child, which is how every poster and landscape card is built.
 */
export function cardRootOf(el: Element | null): Element | null {
  for (let node = el; node; node = node.parentElement) {
    for (const child of node.children) if (child.classList.contains("card-hit")) return node;
  }
  return null;
}

/** The handlers registered for a card's root, if any (utils/cardKeys). */
export const cardShortcutHandlers = (card: Element): CardShortcutHandlers | undefined => registry.get(card);

/** Registers a card's handlers; returns the undo. */
export function registerCardShortcuts(card: Element, handlers: CardShortcutHandlers): () => void {
  registry.set(card, handlers);
  return () => {
    if (registry.get(card) === handlers) registry.delete(card);
  };
}

/**
 * Rates a title from a card key, with Undo that puts back exactly what was
 * there before: the previous rating, or none.
 */
export async function rateFromCard(
  title: { imdbId: string; type: MediaType; name: string },
  stars: number,
  showToast: ShowToast | null,
): Promise<void> {
  let previous: number | null = null;
  try {
    previous = (await api.getRating(title.type, title.imdbId)).rating?.rating ?? null;
  } catch (err) {
    if (!(err instanceof ApiError && err.status === 404)) previous = null;
  }
  try {
    await api.setRating(title.imdbId, title.type, stars * 2);
  } catch (err) {
    showToast?.(userMessage(err, "Couldn't save the rating."), "error");
    return;
  }
  showToast?.(`Rated ${title.name} ${stars} out of ${STARS_MAX}`, "success", {
    action: {
      label: "Undo",
      onAction: () => {
        const undo =
          previous === null
            ? api.deleteRating(title.type, title.imdbId)
            : api.setRating(title.imdbId, title.type, previous);
        void undo.catch((err: unknown) => showToast?.(userMessage(err, "Couldn't undo the rating."), "error"));
      },
    },
  });
}
