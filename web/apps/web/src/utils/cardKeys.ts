import { cardShortcutHandlers } from "./cardShortcuts";

/*
 * The keys on a focused card (utils/cardShortcuts): the arrows, Home and End
 * move between cards, W, M and 1–5 call the handlers the card registered.
 * Only a key press needs any of it, so it is a chunk of its own, fetched by
 * the app shell once it has mounted, rather than part of the cold start.
 */

/** The shortcuts, for the ⌘K palette's list of them. */
export const CARD_SHORTCUTS: readonly { keys: string; does: string }[] = [
  { keys: "← →", does: "Move along a row" },
  { keys: "↑ ↓", does: "Move up or down a grid" },
  { keys: "Home End", does: "Jump to the first or last" },
  { keys: "W", does: "Add to or remove from your Watchlist" },
  { keys: "M", does: "Mark watched" },
  { keys: "1–5", does: "Rate in stars" },
];

/**
 * The card beside this one, as the TV's remote moves: the previous or next
 * card in the same row (the nearest ancestor holding more than one card), in
 * document order. Null at either end, where focus stays put.
 */
export function neighbourCard(card: HTMLElement, step: -1 | 1): HTMLElement | null {
  for (let row = card.parentElement; row; row = row.parentElement) {
    const cards = [...row.querySelectorAll<HTMLElement>(".card-hit")];
    if (cards.length < 2) continue;
    return cards[cards.indexOf(card) + step] ?? null;
  }
  return null;
}

/**
 * The card above or below `card` in a grid: in the nearest row that way, the
 * one whose centre is closest to this one's. Null in a single-row rail, so Up
 * and Down there still scroll the page.
 */
export function cardBelowOrAbove(card: HTMLElement, step: -1 | 1): HTMLElement | null {
  for (let group = card.parentElement; group; group = group.parentElement) {
    const cards = [...group.querySelectorAll<HTMLElement>(".card-hit")];
    if (cards.length < 2) continue;
    const here = card.getBoundingClientRect();
    const centre = (r: DOMRect) => r.left + r.width / 2;
    const others = cards
      .filter((c) => c !== card)
      .map((c) => ({ c, r: c.getBoundingClientRect() }))
      // Another row: past this card's middle, that way.
      .filter(({ r }) => (step === 1 ? r.top > here.top + here.height / 2 : r.bottom < here.bottom - here.height / 2));
    if (others.length === 0) return null;
    const rowTop = step === 1 ? Math.min(...others.map(({ r }) => r.top)) : Math.max(...others.map(({ r }) => r.top));
    const row = others.filter(({ r }) => Math.abs(r.top - rowTop) < here.height / 2);
    row.sort((a, b) => Math.abs(centre(a.r) - centre(here)) - Math.abs(centre(b.r) - centre(here)));
    return row[0]?.c ?? null;
  }
  return null;
}

/** The first or last card in the row or grid `card` belongs to. */
export function endCard(card: HTMLElement, which: "first" | "last"): HTMLElement | null {
  for (let group = card.parentElement; group; group = group.parentElement) {
    const cards = [...group.querySelectorAll<HTMLElement>(".card-hit")];
    if (cards.length < 2) continue;
    return (which === "first" ? cards[0] : cards.at(-1)) ?? null;
  }
  return null;
}

/**
 * If `card` leaves the page in the next moment while it has focus, focus the
 * card that took its place in the row, or the one before it at the end.
 */
function keepFocusNear(card: HTMLElement): void {
  const after = neighbourCard(card, 1);
  const before = neighbourCard(card, -1);
  const check = () => {
    // The later checks can outlive the page they were set on (a test's DOM torn down after it ends).
    if (typeof document === "undefined") return;
    if (card.isConnected) return;
    const active = document.activeElement;
    if (active && active !== document.body) return;
    (after?.isConnected ? after : before?.isConnected ? before : null)?.focus();
  };
  // The card leaves on the optimistic update, a render or two later.
  for (const ms of [0, 50, 250]) window.setTimeout(check, ms);
}

let lastWatchlistKey = 0;

/** For tests: forget the last W, so one test's key doesn't swallow the next's. */
export function resetCardShortcutsForTests(): void {
  lastWatchlistKey = 0;
}

/** Acts on a key pressed while a card's hit area has focus. True if it did. */
export function handleCardShortcut(event: KeyboardEvent): boolean {
  if (event.defaultPrevented || event.metaKey || event.ctrlKey || event.altKey) return false;
  const target = event.target instanceof HTMLElement ? event.target : null;
  if (!target?.classList.contains("card-hit")) return false;
  if (event.key === "Home" || event.key === "End") {
    const next = endCard(target, event.key === "Home" ? "first" : "last");
    if (!next || next === target) return false;
    event.preventDefault();
    next.focus();
    next.scrollIntoView?.({ block: "nearest", inline: "nearest" });
    return true;
  }
  if (event.key === "ArrowUp" || event.key === "ArrowDown") {
    const next = cardBelowOrAbove(target, event.key === "ArrowUp" ? -1 : 1);
    if (!next) return false;
    event.preventDefault();
    next.focus();
    next.scrollIntoView?.({ block: "nearest", inline: "nearest" });
    return true;
  }
  if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
    const next = neighbourCard(target, event.key === "ArrowLeft" ? -1 : 1);
    if (!next) return false;
    event.preventDefault();
    next.focus();
    next.scrollIntoView?.({ block: "nearest", inline: "nearest" });
    return true;
  }
  const handlers = target.parentElement ? cardShortcutHandlers(target.parentElement) : undefined;
  if (!handlers) return false;
  const key = event.key.toLowerCase();
  if (key === "w" && handlers.watchlist) {
    // W takes a title out and focus moves on to the next card, so a second W
    // straight after (a double tap, a held key) would take that one too. A
    // moment's pause before W acts again; Undo is there for the first.
    if (event.repeat || Date.now() - lastWatchlistKey < 600) {
      event.preventDefault();
      return true;
    }
    lastWatchlistKey = Date.now();
    // Taking a title off the Watchlist can take its card out of the grid
    // (a list's own view): focus moves on to the card beside it rather than
    // falling to the page.
    keepFocusNear(target);
    handlers.watchlist();
  }
  else if (key === "m") handlers.markWatched();
  else if (/^[1-5]$/.test(key)) handlers.rate(Number(key));
  else return false;
  event.preventDefault();
  return true;
}

/** The one listener, for the app shell. Returns the undo. */
export function installCardShortcuts(): () => void {
  document.addEventListener("keydown", handleCardShortcut);
  return () => document.removeEventListener("keydown", handleCardShortcut);
}
