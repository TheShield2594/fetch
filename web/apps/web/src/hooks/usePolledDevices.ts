import { useCallback, useEffect, useRef, useState } from "react";
import { api, type Device } from "../api";

/** How often a page waiting for a device to check in asks the API again. */
export const DEVICE_POLL_MS = 5000;

export type DeviceCheckIn = "waiting" | "seen" | "synced" | "failed";

/** Where a device is in its first minutes: not heard from, heard from, synced, or its sync failed. */
export function deviceCheckIn(device: Pick<Device, "lastSeenAt" | "lastSyncOk">): DeviceCheckIn {
  if (device.lastSyncOk === true) return "synced";
  if (device.lastSyncOk === false) return "failed";
  return device.lastSeenAt ? "seen" : "waiting";
}

/**
 * The devices, asked again every few seconds while `active`, so a tick appears
 * when one checks in. Shared by `/tv/setup`'s Pair step and the `/tv` device
 * list's first minutes after a pairing.
 */
export function usePolledDevices(active: boolean, intervalMs: number = DEVICE_POLL_MS) {
  const [devices, setDevices] = useState<Device[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  // Polls and explicit reloads overlap, so each request takes a number and
  // only the latest one asked settles into state: an older poll answering
  // late can't put back a list a newer request has already replaced.
  const latestRequest = useRef(0);

  // Settles into state only while `live()` says the asker still wants it.
  const load = useCallback((live: () => boolean = () => true) => {
    const request = ++latestRequest.current;
    const current = () => live() && request === latestRequest.current;
    return api.getDevices().then(
      ({ devices: fetched }) => {
        if (!current()) return;
        setDevices(fetched);
        setError(null);
      },
      (err: unknown) => {
        if (current()) setError(err instanceof Error ? err.message : "Couldn't load your devices.");
      }
    );
  }, []);

  useEffect(() => {
    if (!active) return;
    let cancelled = false;
    const live = () => !cancelled;
    void load(live);
    // Modest, and not while the tab is hidden: a TV takes a few seconds to
    // finish signing in, and nobody is watching for its tick in the background.
    const timer = window.setInterval(() => {
      if (document.visibilityState !== "hidden") void load(live);
    }, intervalMs);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [active, load, intervalMs]);

  return { devices, error, reload: load };
}
