import { useState, useSyncExternalStore } from "react";
import { MOTION_CHANGE_EVENT, prefersReducedMotion, REDUCED_MOTION_QUERY } from "../utils/viewTransition";

/**
 * Reduce motion (#1327): Match system, On or Off, per browser — like higher
 * contrast it belongs to the person at this screen, not to a profile. Stored
 * as `fetch:motion` = "system" | "reduce" | "full" and applied as
 * `<html data-motion>` ("reduce" or "full"; absent for Match system), which
 * public/theme-init.js also sets before the first paint.
 *
 * useMotionPreference is Settings → Appearance's handle on it. What the rest
 * of the app reads is prefersReducedMotion() (utils/viewTransition.ts, on the
 * cold-start path) or, to re-render as it changes, useReducedMotion below —
 * which only lazily loaded pages use, so it stays off the app shell.
 */
export type MotionChoice = "system" | "reduce" | "full";

export const MOTION_OPTIONS: { value: MotionChoice; label: string }[] = [
  { value: "system", label: "Match system" },
  { value: "reduce", label: "On" },
  { value: "full", label: "Off" },
];

export const MOTION_STORAGE_KEY = "fetch:motion";

// The attribute rather than storage: it is what this visit is using, which
// holds even when the browser refused to save the choice.
function readChoice(): MotionChoice {
  const applied = document.documentElement.getAttribute("data-motion");
  return applied === "reduce" || applied === "full" ? applied : "system";
}

/** Applies a choice to `<html>` and tells useReducedMotion. Mirrored in public/theme-init.js. */
export function applyMotionChoice(choice: MotionChoice): void {
  if (choice === "system") document.documentElement.removeAttribute("data-motion");
  else document.documentElement.setAttribute("data-motion", choice);
  window.dispatchEvent(new Event(MOTION_CHANGE_EVENT));
}

export function useMotionPreference() {
  const [choice, setChoice] = useState<MotionChoice>(readChoice);

  const choose = (next: MotionChoice) => {
    setChoice(next);
    try {
      window.localStorage.setItem(MOTION_STORAGE_KEY, next);
    } catch {
      // Not persisted; it still applies for this visit.
    }
    applyMotionChoice(next);
  };

  return [choice, choose] as const;
}

function subscribe(onChange: () => void): () => void {
  const query = typeof window.matchMedia === "function" ? window.matchMedia(REDUCED_MOTION_QUERY) : null;
  window.addEventListener(MOTION_CHANGE_EVENT, onChange);
  query?.addEventListener?.("change", onChange);
  return () => {
    window.removeEventListener(MOTION_CHANGE_EVENT, onChange);
    query?.removeEventListener?.("change", onChange);
  };
}

/** `prefersReducedMotion()`, re-rendering when the choice or the device's setting changes. */
export function useReducedMotion(): boolean {
  return useSyncExternalStore(subscribe, prefersReducedMotion, () => false);
}
