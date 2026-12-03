import { useLayoutEffect, useRef } from "react";

const FOCUSABLE_SELECTOR =
  'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])';

/**
 * Marks everything outside `container` inert, and returns the undo.
 *
 * The Tab cycle below is only half of "modal". A screen reader in browse mode
 * moves by heading, landmark and line rather than by Tab, so every dialog in the
 * app used to sit on top of a page that could still be read straight through —
 * `aria-modal="true"` says otherwise, and `aria-modal` is a claim the browser does
 * not enforce. `inert` removes the background from the accessibility tree and from
 * hit-testing, which is the claim actually kept.
 *
 * It walks up from the container inerting siblings at each level rather than
 * inerting one root, because these overlays render inside the app tree: anything
 * containing the dialog cannot be inert, so only the things beside it on the way
 * up can be. That also handles a dialog opening over a dialog — the second
 * inerts the first, and closing it restores exactly what it changed and nothing a
 * layer below had already set.
 */
const inertBackground = (container: HTMLElement): (() => void) => {
  const undo: Array<() => void> = [];

  for (let node: HTMLElement = container; node !== document.body && node.parentElement; ) {
    const parent: HTMLElement = node.parentElement;
    for (const sibling of Array.from(parent.children)) {
      // Skipped deliberately: an already-inert sibling belongs to a layer below,
      // which will restore it itself, and an exempt one is a live region that has
      // to keep announcing from behind the dialog — see ToastContainer.
      if (
        sibling === node ||
        !(sibling instanceof HTMLElement) ||
        sibling.hasAttribute("inert") ||
        sibling.hasAttribute("data-overlay-exempt")
      ) {
        continue;
      }
      // The attribute rather than the IDL property. They drive the same
      // behaviour in a browser, but the attribute is the one that is actually
      // present in the DOM afterwards — so a layer above can see that a layer
      // below already inerted this element, and so the effect is observable to
      // tests rather than being an expando on an object jsdom doesn't implement.
      sibling.setAttribute("inert", "");
      undo.push(() => {
        sibling.removeAttribute("inert");
      });
    }
    node = parent;
  }

  return () => {
    for (const restore of undo) restore();
  };
};

/**
 * Where focus goes once the overlays over it close, if a route change wanted it
 * while they were open (#1061). Navigating from the More sheet or the palette
 * changes the route while the overlay is still sliding out over the page: the
 * page is inert then, so focusing it does nothing, and the overlay's close
 * would then hand focus back to the button that opened it, out in the shell,
 * a page away from where the reader now is.
 */
let pendingFocus: HTMLElement | null = null;

const isCovered = (el: HTMLElement) => el.closest("[inert]") !== null;

/**
 * Focuses `target` now, or, while an overlay has it inert, once the last
 * overlay over it closes, in place of that overlay's return to its opener.
 */
export function focusWhenUncovered(target: HTMLElement): void {
  if (isCovered(target)) {
    pendingFocus = target;
    return;
  }
  pendingFocus = null;
  target.focus({ preventScroll: true });
}

/** Whether a route change is waiting to move focus once the overlays close. */
export const hasPendingFocus = (): boolean => pendingFocus !== null && pendingFocus.isConnected;

/**
 * Traps Tab/Shift+Tab focus within the returned ref's subtree, makes everything
 * outside it inert, and restores focus to the previously focused element on
 * unmount — or to the new page, when the route changed while it was open (see
 * `focusWhenUncovered`). Intended for modal dialogs.
 */
export function useFocusTrap<T extends HTMLElement>(active = true) {
  const containerRef = useRef<T>(null);

  // A layout effect, so the background is inerted in the same commit the dialog
  // appears and handed back in the same commit it is removed. A passive effect's
  // cleanup can run after the dialog has already left the DOM, leaving the page
  // inert for a moment (and MobileTabBar's "hands the page back" test failing
  // when it looked in that gap).
  useLayoutEffect(() => {
    if (!active) return;
    const container = containerRef.current;
    if (!container) return;

    const previouslyFocused = document.activeElement as HTMLElement | null;
    const restoreBackground = inertBackground(container);

    const getFocusable = () =>
      Array.from(container.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
        (el) => el.offsetParent !== null || el === document.activeElement
      );

    if (!container.contains(document.activeElement)) {
      // A dialog can name the control that should take focus first — its
      // default action — with `data-autofocus`; otherwise the first in order,
      // which in a dialog is usually Close, so Enter would dismiss it.
      const preferred = container.querySelector<HTMLElement>("[data-autofocus]:not(:disabled)");
      const focusable = getFocusable();
      (preferred ?? focusable[0] ?? container).focus();
    }

    const handleKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Tab") return;
      const focusable = getFocusable();
      const first = focusable[0];
      const last = focusable.at(-1);
      // Nothing focusable inside: there is no cycle to wrap, so let Tab through.
      if (!first || !last) return;

      if (e.shiftKey && document.activeElement === first) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
      }
    };

    container.addEventListener("keydown", handleKeyDown);
    return () => {
      container.removeEventListener("keydown", handleKeyDown);
      // Before the focus restore, not after: an inert element cannot take focus,
      // and the trigger that opened this dialog is out in the background.
      restoreBackground();
      // A route change while this was open wants the new page focused, not the
      // opener; it waits on any overlay still open beneath this one.
      const pending = pendingFocus;
      if (pending?.isConnected && !isCovered(pending)) {
        pendingFocus = null;
        pending.focus({ preventScroll: true });
        return;
      }
      previouslyFocused?.focus();
    };
  }, [active]);

  return containerRef;
}
