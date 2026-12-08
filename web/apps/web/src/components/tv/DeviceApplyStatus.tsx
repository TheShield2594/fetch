import { useEffect, useRef } from "react";
import { AlertCircle, Check, Clock } from "lucide-react";
import type { Device } from "../../api";
import { usePolledDevices } from "../../hooks/usePolledDevices";
import { timeAgo } from "../../utils/timeAgo";

/** How often the apply line asks for the devices again while it's on screen. */
export const APPLY_POLL_MS = 10_000;

export type DeviceApplyState =
  | { state: "applied" }
  /** `open`: this profile is the one open on the device, so it syncs within a minute. */
  | { state: "waiting"; open: boolean }
  | { state: "failed"; at: string | null };

/** Whether the device has this profile at all: on its list, or the one it last said it was using. */
export const deviceHasProfile = (device: Device, profileId: string): boolean =>
  device.currentProfile?.id === profileId || (device.profiles ?? []).some((p) => p.id === profileId);

/**
 * Whether a device has applied a document stored at `updatedAt` (#1028). A
 * device's `lastSyncAt` is device-wide, so "applied" is only claimed while
 * this profile is the one open on it: a sync of another profile says nothing
 * about this one.
 */
export function deviceApplyState(device: Device, profileId: string, updatedAt: string): DeviceApplyState {
  if (device.lastSyncOk === false) return { state: "failed", at: device.lastSyncAt ?? null };
  const open = device.currentProfile?.id === profileId;
  const syncedAt = device.lastSyncAt ? Date.parse(device.lastSyncAt) : NaN;
  if (open && device.lastSyncOk === true && syncedAt >= Date.parse(updatedAt)) return { state: "applied" };
  return { state: "waiting", open };
}

/**
 * Under a TV settings form's save bar: per paired device that has this
 * profile, whether it has picked up the saved document yet. Asks for the
 * devices on each save and every few seconds while the tab is visible.
 * Nothing shows until the document has been saved once, or when no device
 * has this profile.
 */
export function DeviceApplyStatus({ profileId, updatedAt }: { profileId: string; updatedAt: string | null }) {
  const { devices, reload } = usePolledDevices(updatedAt !== null, APPLY_POLL_MS);

  // A new save: ask again at once rather than wait for the next poll.
  const seen = useRef(updatedAt);
  useEffect(() => {
    if (seen.current === updatedAt) return;
    seen.current = updatedAt;
    if (updatedAt !== null) void reload();
  }, [updatedAt, reload]);

  if (updatedAt === null || !devices) return null;
  const relevant = devices.filter((device) => deviceHasProfile(device, profileId));
  if (relevant.length === 0) return null;

  return (
    <ul aria-label="On your devices" aria-live="polite" className="space-y-1 text-xs">
      {relevant.map((device) => {
        const status = deviceApplyState(device, profileId, updatedAt);
        if (status.state === "applied") {
          return (
            <li key={device.id} className="flex items-center gap-1.5 text-success">
              <Check size={13} aria-hidden="true" /> Applied on {device.name}
            </li>
          );
        }
        if (status.state === "failed") {
          return (
            <li key={device.id} className="flex items-center gap-1.5 text-danger">
              <AlertCircle size={13} aria-hidden="true" /> Last sync failed on {device.name}
              {status.at ? ` ${timeAgo(status.at)}` : ""}
              {device.lastSyncError ? `: ${device.lastSyncError}` : ""}
            </li>
          );
        }
        return (
          <li key={device.id} className="flex items-center gap-1.5" style={{ color: "var(--text-mute)" }}>
            <Clock size={13} aria-hidden="true" /> Waiting on {device.name}:{" "}
            {status.open
              ? "picks this up within a minute while this profile is open on it"
              : "picks this up next time this profile is opened on it"}
          </li>
        );
      })}
    </ul>
  );
}
