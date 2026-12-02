import { useEffect, type RefObject } from "react";

/**
 * One Tab stop for a whole row or grid of cards, as a TV rail is one stop: the card
 * last focused in the row keeps `tabIndex` 0, every other card and every
 * button inside the cards is -1. The arrow keys move along it (utils/cardShortcuts),
 * and a card's own actions are its keys (M, W, 1–5) or a click. Without it a
 * rail of eleven cards was twenty-two Tab presses to get past.
 *
 * Re-applied whenever the row's contents change. `present` re-runs it when a
 * row that renders conditionally comes and goes.
 */
export function useRovingRow(rowRef: RefObject<HTMLElement | null>, present = true): void {
  useEffect(() => {
    const row = rowRef.current;
    if (!row) return;
    let current: HTMLElement | null = null;

    const apply = () => {
      const cards = [...row.querySelectorAll<HTMLElement>(".card-hit")];
      // A row of something other than cards (a timeline of links) is left to
      // the ordinary Tab order: with no card to hold the stop, roving would
      // take every control out of it.
      if (cards.length === 0) return;
      if (!current || !current.isConnected) current = cards[0] ?? null;
      for (const el of row.querySelectorAll<HTMLElement>("button, a[href]")) {
        el.tabIndex = el === current ? 0 : -1;
      }
    };
    const onFocusIn = (event: FocusEvent) => {
      const target = event.target instanceof HTMLElement ? event.target : null;
      if (target?.classList.contains("card-hit") && target !== current) {
        current = target;
        apply();
      }
    };

    apply();
    const observer = new MutationObserver(apply);
    observer.observe(row, { childList: true, subtree: true });
    row.addEventListener("focusin", onFocusIn);
    return () => {
      observer.disconnect();
      row.removeEventListener("focusin", onFocusIn);
    };
  }, [rowRef, present]);
}
