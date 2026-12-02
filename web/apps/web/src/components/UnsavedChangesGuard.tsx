import { useContext, useEffect, useId } from "react";
import { UNSAFE_DataRouterContext, useBlocker, type BlockerFunction } from "react-router";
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
 */
export function UnsavedChangesGuard({ when }: { when: boolean }) {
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

  // Blocking a navigation needs a data router (main.tsx has one). A test
  // rendering a form under a plain MemoryRouter still gets the rest.
  const dataRouter = useContext(UNSAFE_DataRouterContext);
  return dataRouter ? <RouteBlocker when={when} /> : null;
}

function RouteBlocker({ when }: { when: boolean }) {
  const shouldBlock: BlockerFunction = ({ currentLocation, nextLocation }) =>
    when && (currentLocation.pathname !== nextLocation.pathname || currentLocation.search !== nextLocation.search);
  const blocker = useBlocker(shouldBlock);

  // The edits were saved or dropped while the question was up: nothing left to lose.
  useEffect(() => {
    if (blocker.state === "blocked" && !when) blocker.proceed();
  }, [blocker, when]);

  if (blocker.state !== "blocked") return null;
  return <DiscardChangesDialog onDiscard={() => blocker.proceed()} onKeep={() => blocker.reset()} />;
}

/**
 * "Discard changes?", over the page (and over a sheet: the profile sheet asks
 * with it too). Keep editing is the safe choice and has the focus.
 */
export function DiscardChangesDialog({ onDiscard, onKeep }: { onDiscard: () => void; onKeep: () => void }) {
  const titleId = useId();
  const messageId = useId();
  const dialogRef = useFocusTrap<HTMLDivElement>();
  useScrollLock();
  useEscapeKey(onKeep);

  return (
    <div className="fixed inset-0 z-[200] flex items-center justify-center p-4">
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
          Discard changes?
        </h2>
        <p id={messageId} className="text-sm" style={{ color: "var(--text-dim)" }}>
          You have changes here that aren&apos;t saved. Leave and they&apos;re lost.
        </p>
        <div className="flex flex-wrap justify-end gap-2">
          {/* First, so the focus trap lands on the choice that loses nothing. */}
          <button type="button" onClick={onKeep} data-autofocus className="btn-secondary btn-sm">
            Keep editing
          </button>
          <button type="button" onClick={onDiscard} className="btn-danger btn-sm">
            Discard changes
          </button>
        </div>
      </div>
    </div>
  );
}
