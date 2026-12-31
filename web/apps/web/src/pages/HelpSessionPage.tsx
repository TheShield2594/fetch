import { type ReactNode, useCallback, useEffect, useId, useRef, useState } from "react";
import { Link, useParams } from "react-router";
import { AlertCircle, LogOut } from "lucide-react";
import type { TvSettingSectionId } from "@fetch/shared/tv-settings";
import { ApiError } from "../api";
import { helpApi, type HelperSession } from "../api/help";
import { DotSpinner } from "../components/DotSpinner";
import { PageFrame, PageHeader } from "../components/PageFrame";
import { SelectField } from "../components/SelectField";
import { SECTION_TITLE } from "../components/typography";
import { ConfirmReview } from "../components/ConfirmReview";
import { CopySetupSection } from "../components/help/CopySetupSection";
import { HelpAddonsSection } from "../components/help/HelpAddonsSection";
import { HelpReportSection } from "../components/help/HelpReportSection";
import { TvSettingsForm } from "../components/tv/TvSettingsForm";
import { useCountdown } from "../hooks/useCountdown";
import { userMessage } from "../utils/userMessage";

/** How often the page asks for the session: a new report, or the TV pressing Stop. */
export const HELP_POLL_MS = 10_000;

/**
 * Sessions whose page has gone, waiting to be left: a moment at first, so the
 * page coming straight back for the same session (React remounting it) keeps
 * it, and then between tries of a leave that failed in passing.
 */
type PendingLeave = { timer: ReturnType<typeof setTimeout> | null; cancelled: boolean };
const pendingLeaves = new Map<string, PendingLeave>();

/** Waits before a leave that failed in passing is sent again. */
export const LEAVE_RETRY_DELAYS_MS = [2_000, 5_000, 15_000] as const;

/**
 * Leaves the session once the page has gone, trying a passing failure again:
 * nothing else would, and the TV would show a helper until Stop or the hour.
 * Kept here, outside the page, so a retry outlives it; the page coming back
 * for the session calls it off ({@link cancelLeave}), even mid-request.
 */
function scheduleLeave(sessionId: string): void {
  cancelLeave(sessionId);
  const pending: PendingLeave = { timer: null, cancelled: false };
  pendingLeaves.set(sessionId, pending);
  const attempt = (tries: number, delayMs: number) => {
    pending.timer = setTimeout(() => {
      pending.timer = null;
      Promise.resolve()
        .then(() => helpApi.leaveHelpSession(sessionId))
        .then(
          () => undefined,
          (err: unknown) => {
            // Ended already, or not this helper's to leave: trying again can't help.
            const final = err instanceof ApiError && err.status >= 400 && err.status < 500 && err.status !== 429;
            const delay = LEAVE_RETRY_DELAYS_MS[tries];
            if (!final && delay !== undefined && !pending.cancelled) {
              attempt(tries + 1, delay);
              return true;
            }
            return undefined;
          },
        )
        .then((retrying) => {
          if (!retrying && pendingLeaves.get(sessionId) === pending) pendingLeaves.delete(sessionId);
        });
    }, delayMs);
  };
  attempt(0, 0);
}

/** The page is (back) on this session: any leave still waiting for it is called off. */
function cancelLeave(sessionId: string): void {
  const pending = pendingLeaves.get(sessionId);
  if (pending === undefined) return;
  pending.cancelled = true;
  if (pending.timer !== null) clearTimeout(pending.timer);
  pendingLeaves.delete(sessionId);
}

const SETTINGS_SECTIONS: { id: TvSettingSectionId; label: string }[] = [
  { id: "playback", label: "Playback" },
  { id: "streams", label: "Streams" },
  { id: "subtitles", label: "Subtitles" },
  { id: "appearance", label: "Appearance" },
  { id: "layout", label: "Layout" },
  { id: "content", label: "Content and metadata" },
];

function timeLeftText(seconds: number): string {
  if (seconds <= 0) return "Time's up";
  if (seconds < 60) return "Less than a minute left";
  const minutes = Math.ceil(seconds / 60);
  return `${minutes} minute${minutes === 1 ? "" : "s"} left`;
}

function TimeLeft({ expiresAt }: { expiresAt: string }) {
  const seconds = useCountdown(Date.parse(expiresAt));
  return <>{timeLeftText(seconds)}</>;
}

function HelpSection({ id, title, children }: { id: string; title: string; children: ReactNode }) {
  return (
    <section
      aria-labelledby={id}
      className="glass-panel space-y-4 rounded-2xl border p-5 sm:p-6 border-line bg-surface"
    >
      <h2 id={id} className={`${SECTION_TITLE} text-ink`}>
        {title}
      </h2>
      {children}
    </section>
  );
}

/** Why the session is over, in the helper's words. */
function endedMessage(session: HelperSession, left: boolean): string {
  if (left) return `You stopped helping ${session.deviceName}.`;
  if (Date.parse(session.expiresAt) <= Date.now()) return `The hour is up: help on ${session.deviceName} has ended.`;
  return `${session.deviceName} ended help. Ask them to press Get help again if there's more to fix.`;
}

/**
 * `/help/:sessionId`: the helped TV's report, its addons, its settings and
 * Copy my setup, for as long as the TV keeps the session open.
 */
export function HelpSessionPage() {
  const { sessionId = "" } = useParams();
  const [session, setSession] = useState<HelperSession | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [left, setLeft] = useState(false);
  const [confirmingLeave, setConfirmingLeave] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [leaveError, setLeaveError] = useState<string | null>(null);
  const [settingsSection, setSettingsSection] = useState<TvSettingSectionId>("playback");
  // Bumped after Copy my setup, so the lists below read what it wrote.
  const [copiedAt, setCopiedAt] = useState(0);
  const settingsSelectId = useId();
  const endedRef = useRef<HTMLParagraphElement>(null);

  const open = session?.open === true && !left;
  // Read by the leave-on-leaving timer below: false once it ended some other way.
  const openRef = useRef(open);
  openRef.current = open;

  const fetchSession = useCallback(
    (signal?: AbortSignal) =>
      helpApi.getHelpSession(sessionId, signal).then(
        (result) => {
          if (signal?.aborted) return;
          const next = result.session;
          // Over: the server says only that. What was on screen stays to read.
          if (!("report" in next)) setSession((shown) => shown && { ...shown, open: false });
          else setSession(next);
          setLoadError("report" in next ? null : "This help session has ended.");
        },
        (err: unknown) => {
          if (signal?.aborted) return;
          // Only shown while there is nothing on screen; a failed poll keeps what is.
          setLoadError(
            err instanceof ApiError && err.status === 404
              ? "This help session isn't there. The code may be for someone else, or it ended a while ago."
              : userMessage(err, "Couldn't load this help session."),
          );
        },
      ),
    [sessionId],
  );

  useEffect(() => {
    const controller = new AbortController();
    void fetchSession(controller.signal);
    return () => controller.abort();
  }, [fetchSession]);

  // Asks again every few seconds while the session is open; stops for good
  // once the TV (or the hour, or this helper) has ended it.
  useEffect(() => {
    if (!open) return;
    const controller = new AbortController();
    const id = setInterval(() => void fetchSession(controller.signal), HELP_POLL_MS);
    return () => {
      clearInterval(id);
      controller.abort();
    };
  }, [open, fetchSession]);

  // The page is on this session again (React remounting it, or the shell
  // swapping the page around it): whatever was waiting to leave it is called
  // off before anything is loaded, since a new page starts not knowing it is
  // open.
  useEffect(() => {
    cancelLeave(sessionId);
  }, [sessionId]);

  // Going to another page ends the session, as Leave does: the TV is told no
  // one is helping. Closing the tab doesn't (a reload would end it too); the
  // TV's Stop and the hour still do.
  useEffect(() => {
    if (!open) return;
    return () => {
      // Ended already (Stop, the hour, or Leave): nothing to leave.
      if (openRef.current) scheduleLeave(sessionId);
    };
  }, [open, sessionId]);

  const ended = session !== null && !open;
  useEffect(() => {
    if (ended) endedRef.current?.focus();
  }, [ended]);

  const leave = async () => {
    setLeaving(true);
    setLeaveError(null);
    try {
      await helpApi.leaveHelpSession(sessionId);
      setLeft(true);
      setConfirmingLeave(false);
    } catch (err) {
      setLeaveError(userMessage(err, "Couldn't stop helping. Try again."));
    } finally {
      setLeaving(false);
    }
  };

  if (!session) {
    return (
      <PageFrame className="space-y-4">
        <PageHeader title="Help someone's TV" className="" />
        {loadError ? (
          <div className="space-y-3">
            <p role="alert" className="flex items-center gap-2 text-sm text-danger">
              <AlertCircle size={16} aria-hidden="true" /> {loadError}
            </p>
            <Link to="/help" className="btn-secondary">
              Type a code
            </Link>
          </div>
        ) : (
          <div className="flex items-center gap-2 text-sm text-ink-dim">
            <DotSpinner size={16} /> Loading…
          </div>
        )}
      </PageFrame>
    );
  }

  const { profile, deviceName } = session;

  return (
    <PageFrame className="space-y-6">
      <PageHeader
        title={`Helping ${deviceName} · ${profile.name}`}
        className=""
        summary={
          open ? (
            <p>
              <TimeLeft key={session.expiresAt} expiresAt={session.expiresAt} />. Changes reach the TV within a few
              seconds.
            </p>
          ) : undefined
        }
        actions={
          open && !confirmingLeave ? (
            <button type="button" className="btn-secondary" onClick={() => setConfirmingLeave(true)}>
              <LogOut size={16} aria-hidden="true" /> Leave
            </button>
          ) : undefined
        }
      />

      {open && confirmingLeave && (
        <ConfirmReview
          className="max-w-xl space-y-3 rounded-xl border p-3"
          label="Stop helping?"
          message={
            <>
              Stop helping {deviceName}? The code stops working, and they&apos;d need to press Get help again for you to
              come back.
            </>
          }
          confirmLabel="Stop helping"
          icon={<LogOut size={14} />}
          onConfirm={() => void leave()}
          onCancel={() => setConfirmingLeave(false)}
          busy={leaving}
          error={leaveError}
        />
      )}

      {ended && (
        <div
          className="space-y-3 rounded-2xl border px-4 py-3 border-line-strong bg-surface-strong"
        >
          <p
            ref={endedRef}
            tabIndex={-1}
            role="status"
            className="text-sm font-medium focus:outline-none text-ink"
          >
            {endedMessage(session, left)}
          </p>
          <Link to="/help" className="btn-secondary btn-sm">
            Help with another code
          </Link>
        </div>
      )}

      <HelpSection id="help-check" title="Check everything">
        <HelpReportSection report={session.report} reportAt={session.reportAt} deviceName={deviceName} />
      </HelpSection>

      {open && (
        <>
          <HelpSection id="help-addons" title="Addons">
            {session.addonsLocked ? (
              <p className="max-w-prose text-sm leading-relaxed text-ink-dim">
                {profile.name} uses the main profile&apos;s addons, and the main profile has a PIN, so they can&apos;t be
                seen or changed from here. Someone at the TV can start Ask a helper from the main profile instead.
              </p>
            ) : (
              <HelpAddonsSection
                profile={profile}
                addonsProfileId={session.addonsProfileId}
                report={session.report}
                disabled={!open}
                reloadKey={copiedAt}
              />
            )}
          </HelpSection>

          <HelpSection id="help-settings" title="Settings">
            <div className="flex max-w-xs flex-col gap-1">
              <label htmlFor={settingsSelectId} className="text-xs font-semibold text-ink-dim">
                Which settings
              </label>
              <SelectField
                id={settingsSelectId}
                value={settingsSection}
                onChange={(event) => setSettingsSection(event.target.value as TvSettingSectionId)}
                className="w-full rounded-xl px-4 py-2.5 text-sm"
                wrapperClassName="w-full"
                chevronSize={16}
              >
                {SETTINGS_SECTIONS.map((s) => (
                  <option key={s.id} value={s.id}>
                    {s.label}
                  </option>
                ))}
              </SelectField>
            </div>
            {/* Switching sections keeps unsaved edits: the form holds the whole document. */}
            <TvSettingsForm
              key={copiedAt}
              section={settingsSection}
              profile={profile}
              addonsProfileId={session.addonsProfileId}
            />
          </HelpSection>

          <HelpSection id="help-copy" title="Copy my setup">
            {session.addonsLocked ? (
              <p className="max-w-prose text-sm leading-relaxed text-ink-dim">
                This replaces the addons too, so it isn&apos;t available while the main profile&apos;s PIN protects them.
              </p>
            ) : (
              <CopySetupSection
                profile={profile}
                addonsProfileId={session.addonsProfileId}
                deviceName={deviceName}
                disabled={!open}
                onCopied={() => setCopiedAt((n) => n + 1)}
              />
            )}
          </HelpSection>
        </>
      )}
    </PageFrame>
  );
}
