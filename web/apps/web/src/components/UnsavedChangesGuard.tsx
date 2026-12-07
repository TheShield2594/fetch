import { useContext, useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import { UNSAFE_NavigationContext, useInRouterContext, useLocation } from "react-router";
import { addNavigationGuard, guardNavigator } from "../utils/navigationGuard";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { useFocusTrap } from "../hooks/useFocusTrap";
import { useScrollLock } from "../hooks/useScrollLock";

/**
 * Keeps a form with a Save button from losing its edits without a word: while
 * `when` is true, leaving for another page in the app (a link, the tab bar,
 * Back) asks "Discard changes?" first, and closing or reloading the tab gets
 * the browser's own "Leave site?".
 *
 * A link to the same page with only a `#hash` (the skip link) isn't leaving,
 * and doesn't ask.
 *
 * `copy` words the question for something other than an edit: recovery codes
 * shown once, say (#1147).
 */
export function UnsavedChangesGuard({ when, copy }: { when: boolean; copy?: LeaveCopy | undefined }) {
  useEffect(() => {
    if (!when) return;
    const onBeforeUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      // Older browsers want a value here before they'll ask.
      event.returnValue = "";
    };
    window.addEventListener("beforeunload", onBeforeUnload);
    return () => window.removeEventListener("beforeunload", onBeforeUnload);
  }, [when]);

  // A form rendered outside a router (a test) still gets the tab-close prompt.
  return useInRouterContext() ? <RouteBlocker when={when} copy={copy} /> : null;
}

/** What the "leave?" dialog says, and its two buttons. */
export type LeaveCopy = { title: string; message: string; keepLabel: string; leaveLabel: string };

const DISCARD_COPY: LeaveCopy = {
  title: "Discard changes?",
  message: "You have changes here that aren't saved. Leave and they're lost.",
  keepLabel: "Keep editing",
  leaveLabel: "Discard changes",
};

function RouteBlocker({ when, copy }: { when: boolean; copy: LeaveCopy | undefined }) {
  const { navigator } = useContext(UNSAFE_NavigationContext);
  const location = useLocation();
  /** The navigation waiting on an answer. */
  const [pending, setPending] = useState<(() => void) | null>(null);
  const latest = useRef({ when, pathname: location.pathname, search: location.search });
  useLayoutEffect(() => {
    latest.current = { when, pathname: location.pathname, search: location.search };
  });

  useEffect(() => {
    guardNavigator(navigator as unknown as Parameters<typeof guardNavigator>[0]);
    return addNavigationGuard({
      shouldBlock: (next) =>
        latest.current.when && (next.pathname !== latest.current.pathname || next.search !== latest.current.search),
      onBlocked: (proceed) => setPending(() => proceed),
    });
  }, [navigator]);

  if (!pending) return null;
  return (
    <DiscardChangesDialog
      copy={copy}
      onDiscard={() => {
        setPending(null);
        pending();
      }}
      onKeep={() => setPending(null)}
    />
  );
}

/**
 * "Discard changes?", over the page (and over a sheet: the profile sheet asks
 * with it too). Keep editing is the safe choice and has the focus.
 */
export function DiscardChangesDialog({
  onDiscard,
  onKeep,
  copy = DISCARD_COPY,
}: {
  onDiscard: () => void;
  onKeep: () => void;
  copy?: LeaveCopy | undefined;
}) {
  const titleId = useId();
  const messageId = useId();
  const dialogRef = useFocusTrap<HTMLDivElement>();
  useScrollLock();
  useEscapeKey(onKeep);

  return (
    <div className="fixed inset-0 z-blocking flex items-center justify-center p-4">
      {/* Out of the tab order: Escape and Keep editing are the ways back for a keyboard. */}
      <button
        type="button"
        aria-hidden="true"
        tabIndex={-1}
        onClick={onKeep}
        className="overlay-scrim overlay-fade absolute inset-0 h-full w-full"
      />
      <div
        ref={dialogRef}
        role="alertdialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={messageId}
        className="overlay-dialog relative w-full max-w-sm space-y-4 rounded-3xl border p-5 shadow-e3"
        style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
      >
        <h2 id={titleId} className="text-base font-semibold" style={{ color: "var(--text)" }}>
          {copy.title}
        </h2>
        <p id={messageId} className="text-sm" style={{ color: "var(--text-dim)" }}>
          {copy.message}
        </p>
        <div className="flex flex-wrap justify-end gap-2">
          {/* First, so the focus trap lands on the choice that loses nothing. */}
          <button type="button" onClick={onKeep} data-autofocus className="btn-secondary btn-sm">
            {copy.keepLabel}
          </button>
          <button type="button" onClick={onDiscard} className="btn-danger btn-sm">
            {copy.leaveLabel}
          </button>
        </div>
      </div>
    </div>
  );
}
