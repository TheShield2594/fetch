import { useEffect, useRef } from "react";

/**
 * One focus ring for every card in the app, that travels from card to card as
 * the TV's focus does and as the front page's tiles' does, instead of each
 * card drawing its own and the ring jumping.
 *
 * It follows keyboard focus (`:focus-visible`) onto a card's hit area (the
 * `.card-hit` button every poster and landscape card is opened by) and hides
 * for a click, or when focus moves to anything that isn't a card: a card's
 * own small buttons keep their own rings. Fixed to the viewport, so a rail
 * scrolled sideways or the page scrolled moves it at once rather than
 * travelling. Under reduced motion it moves without travelling.
 *
 * While it is mounted the cards' own ring is switched off
 * (`data-card-ring` on the root; see `.card-focus-ring` in index.css).
 */
export function CardFocusRing() {
  const ringRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const ring = ringRef.current;
    if (!ring) return;
    const root = document.documentElement;
    root.dataset.cardRing = "travel";
    let current: HTMLElement | null = null;
    // When the ring last stepped aside. Tab passes through a card's own small
    // buttons on the way to the next card; coming back within a moment, the
    // ring travels on from where it was rather than reappearing in place.
    let hiddenAt = -Infinity;

    const place = (instant: boolean) => {
      if (!current || !current.isConnected) {
        if (ring.dataset.shown === "true") hiddenAt = performance.now();
        ring.dataset.shown = "false";
        return;
      }
      const r = current.getBoundingClientRect();
      const gap = 3;
      const radius = parseFloat(getComputedStyle(current).borderTopLeftRadius) || 0;
      if (instant) ring.dataset.instant = "true";
      ring.style.transform = `translate(${r.left - gap}px, ${r.top - gap}px)`;
      ring.style.width = `${r.width + gap * 2}px`;
      ring.style.height = `${r.height + gap * 2}px`;
      ring.style.borderRadius = `${radius + gap}px`;
      ring.dataset.shown = "true";
      if (instant) requestAnimationFrame(() => delete ring.dataset.instant);
    };

    const onFocusIn = (event: FocusEvent) => {
      const target = event.target instanceof HTMLElement ? event.target : null;
      const card = target?.classList.contains("card-hit") ? target : null;
      const keyboard = !!card && focusVisible(card);
      const recent = ring.dataset.shown === "true" || performance.now() - hiddenAt < 1000;
      current = keyboard ? card : null;
      // A first appearance doesn't fly in from wherever the ring was long ago.
      place(!recent);
    };
    const onFocusOut = (event: FocusEvent) => {
      if (!(event.relatedTarget instanceof HTMLElement) || !event.relatedTarget.classList.contains("card-hit")) {
        current = null;
        place(true);
      }
    };
    // Scrolling or resizing moves the card under a fixed ring: follow it at once.
    const onMove = () => place(true);

    document.addEventListener("focusin", onFocusIn);
    document.addEventListener("focusout", onFocusOut);
    document.addEventListener("scroll", onMove, true);
    window.addEventListener("resize", onMove);
    return () => {
      delete root.dataset.cardRing;
      document.removeEventListener("focusin", onFocusIn);
      document.removeEventListener("focusout", onFocusOut);
      document.removeEventListener("scroll", onMove, true);
      window.removeEventListener("resize", onMove);
    };
  }, []);
  return <div ref={ringRef} className="card-focus-ring" aria-hidden="true" data-shown="false" />;
}

function focusVisible(el: Element): boolean {
  try {
    return el.matches(":focus-visible");
  } catch {
    // A browser without :focus-visible: treat focus as keyboard focus.
    return true;
  }
}
