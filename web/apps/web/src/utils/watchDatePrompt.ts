import { useSyncExternalStore } from "react";

/*
 * Whether Mark watched asks "When did you watch?" (#1213).
 *
 * Per browser rather than per account: it is about how this device is used
 * (a phone on the sofa marks things as they finish), and needs no request.
 * Off by default, which is to say the dialog asks, as it always has. With it
 * on, a single film or episode is logged as watched just now, and the toast
 * offers Undo and Change date; a whole season still asks.
 */
const KEY = "fetch:skipWatchDate";
const listeners = new Set<() => void>();

/** True unless the reader has chosen to skip the dialog. */
export function shouldAskWatchDate(): boolean {
  try {
    return localStorage.getItem(KEY) !== "1";
  } catch {
    return true;
  }
}

export function setAskWatchDate(ask: boolean): void {
  try {
    if (ask) localStorage.removeItem(KEY);
    else localStorage.setItem(KEY, "1");
  } catch {
    // Storage refused (a private window): the preference lasts this page only.
  }
  listeners.forEach((listener) => listener());
}

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  const onStorage = (event: StorageEvent) => {
    if (event.key === KEY) listener();
  };
  window.addEventListener("storage", onStorage);
  return () => {
    listeners.delete(listener);
    window.removeEventListener("storage", onStorage);
  };
};

/** The preference, kept current across tabs, for the Settings switch. */
export function useAskWatchDate(): [boolean, (ask: boolean) => void] {
  return [useSyncExternalStore(subscribe, shouldAskWatchDate, () => true), setAskWatchDate];
}

/**
 * The one way every single-title Mark watched decides: open the dialog, or
 * log the watch as just now.
 */
export function askOrLogNow(ask: () => void, logNow: (when: { watchedAt: string }) => void): void {
  if (shouldAskWatchDate()) ask();
  else logNow({ watchedAt: new Date().toISOString() });
}

/** The second toast action after a mark that skipped the dialog. */
export const CHANGE_DATE_LABEL = "Change date";
