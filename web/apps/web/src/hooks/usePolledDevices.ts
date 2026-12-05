import { useCallback, useEffect, useState } from "react";
import { api, type Device } from "../api";

/** How often a page waiting for a device to check in asks the API again. */
export const DEVICE_POLL_MS = 5000;

/**
 * What kind of device it is, from the build it last reported: the desktop app
 * reports `desktop`, the TV app its `full` or `playstore` build. Null until it
 * has reported once.
 */
export function deviceKind(device: Pick<Device, "flavor">): "tv" | "computer" | null {
  if (!device.flavor) return null;
  return device.flavor === "desktop" ? "computer" : "tv";
}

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
export function usePolledDevices(active: boolean) {
  const [devices, setDevices] = useState<Device[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  // Settles into state only while `live()` says the asker still wants it.
  const load = useCallback((live: () => boolean = () => true) => {
    return api.getDevices().then(
      ({ devices: fetched }) => {
        if (!live()) return;
        setDevices(fetched);
        setError(null);
      },
      (err: unknown) => {
        if (live()) setError(err instanceof Error ? err.message : "Couldn't load your devices.");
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
    }, DEVICE_POLL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [active, load]);

  return { devices, error, reload: load };
}
