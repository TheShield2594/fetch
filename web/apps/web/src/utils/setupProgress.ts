import { runtimeConfig } from "../api";
import { storageKeys } from "./cacheKeys";

/**
 * How far the admin's first run got, so a reload, a crash or a closed tab
 * brings the wizard back at the step that was left rather than dropping the
 * rest of it for good (#979). Kept per browser and tied to the session that
 * wrote it: signing out, or someone else signing in, leaves it behind.
 *
 * `dismissed` is "Finish later": the wizard stays closed and the Shelf offers
 * a card to pick it up again.
 */
export type SetupProgressStep = "profile" | "tmdb" | "history" | "tv" | "done";

export type SetupProgress = { step: SetupProgressStep; dismissed: boolean };

const KEY = storageKeys.setupProgress;
const STEPS: readonly SetupProgressStep[] = ["profile", "tmdb", "history", "tv", "done"];

/** Raised on `window` when the Shelf's card asks for the wizard back. */
export const RESUME_SETUP_EVENT = "fetch:resume-setup";

type Stored = SetupProgress & { session: string };

export function readSetupProgress(): SetupProgress | null {
  let raw: string | null;
  try {
    raw = window.localStorage.getItem(KEY);
  } catch {
    return null;
  }
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as Partial<Stored>;
    if (!parsed || typeof parsed !== "object") return null;
    if (!STEPS.includes(parsed.step as SetupProgressStep)) return null;
    // Another session's run (signed out since, or someone else signed in).
    if (parsed.session !== runtimeConfig.getSessionId() || !parsed.session) return null;
    return { step: parsed.step as SetupProgressStep, dismissed: parsed.dismissed === true };
  } catch {
    return null;
  }
}

export function writeSetupProgress(progress: SetupProgress) {
  const session = runtimeConfig.getSessionId();
  if (!session) return;
  try {
    window.localStorage.setItem(KEY, JSON.stringify({ ...progress, session } satisfies Stored));
  } catch {
    // Storage unavailable: the run just can't be resumed.
  }
}

export function clearSetupProgress() {
  try {
    window.localStorage.removeItem(KEY);
  } catch {
    // Nothing was stored either.
  }
}

/** The wizard should open on load: a run was left part-way and not put off. */
export function shouldResumeSetup(): boolean {
  const progress = readSetupProgress();
  return progress !== null && !progress.dismissed;
}
