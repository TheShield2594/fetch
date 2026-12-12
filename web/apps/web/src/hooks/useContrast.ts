import { useEffect, useState } from "react";
import { storageKeys } from "../utils/cacheKeys";

/**
 * Higher contrast (#1326): Off, On, or Match system (the device's
 * `prefers-contrast: more`). Stored per browser rather than on the profile:
 * like the week's first day, it belongs to the person at this screen, not to
 * a media profile two people might share.
 *
 * On, it is `<html data-contrast="more">`, which index.css answers with
 * stronger text and border tokens in every theme. public/theme-init.js sets
 * that before the first paint and follows the device's setting on every page;
 * this hook is Settings → Appearance's handle on it.
 */
export type ContrastChoice = "off" | "on" | "system";

export const CONTRAST_OPTIONS: { value: ContrastChoice; label: string }[] = [
  { value: "off", label: "Off" },
  { value: "on", label: "On" },
  { value: "system", label: "Match system" },
];

const STORAGE_KEY = storageKeys.contrast;
const QUERY = "(prefers-contrast: more)";

type LiveWindow = Window & { __fetchContrast?: ContrastChoice };

function readChoice(): ContrastChoice {
  // This visit's choice first: it holds even when the browser refused to save it.
  const live = (window as LiveWindow).__fetchContrast;
  if (live) return live;
  try {
    const stored = window.localStorage.getItem(STORAGE_KEY);
    return stored === "on" || stored === "system" ? stored : "off";
  } catch {
    return "off";
  }
}

/** Whether a choice turns the stronger tokens on. Mirrored in public/theme-init.js. */
export function contrastIsMore(choice: ContrastChoice, deviceAsksForMore: boolean): boolean {
  return choice === "on" || (choice === "system" && deviceAsksForMore);
}

export function useContrast() {
  const [choice, setChoice] = useState<ContrastChoice>(readChoice);

  useEffect(() => {
    // Read by public/theme-init.js when the device's setting changes, so the
    // choice holds for this visit even if it can't be saved below.
    (window as LiveWindow).__fetchContrast = choice;
    try {
      window.localStorage.setItem(STORAGE_KEY, choice);
    } catch {
      // Not persisted; it still applies for this visit.
    }
    const query = window.matchMedia(QUERY);
    const apply = () => {
      if (contrastIsMore(choice, query.matches)) document.documentElement.setAttribute("data-contrast", "more");
      else document.documentElement.removeAttribute("data-contrast");
    };
    apply();
    if (choice !== "system") return;
    query.addEventListener("change", apply);
    return () => query.removeEventListener("change", apply);
  }, [choice]);

  return [choice, setChoice] as const;
}
