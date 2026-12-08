import { useSyncExternalStore } from "react";
import { shouldAskWatchDate, SKIP_WATCH_DATE_KEY } from "./watchDatePrompt";

/*
 * Changing whether Mark watched asks "When did you watch?" (#1213): the
 * Settings switch, kept apart from the read so it stays out of the first load.
 */
const listeners = new Set<() => void>();

export function setAskWatchDate(ask: boolean): void {
  try {
    if (ask) localStorage.removeItem(SKIP_WATCH_DATE_KEY);
    else localStorage.setItem(SKIP_WATCH_DATE_KEY, "1");
  } catch {
    // Storage refused (a private window): the preference lasts this page only.
  }
  listeners.forEach((listener) => listener());
}

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  const onStorage = (event: StorageEvent) => {
    if (event.key === SKIP_WATCH_DATE_KEY) listener();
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
