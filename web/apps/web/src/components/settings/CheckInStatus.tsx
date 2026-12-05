import { AlertCircle, CheckCircle2 } from "lucide-react";
import { DotSpinner } from "../DotSpinner";
import { type Device } from "../../api";
import { deviceCheckIn } from "../../hooks/usePolledDevices";
import { timeAgo } from "../../utils/timeAgo";

/**
 * Where a device is in its first minutes, live: the tick a pairing watches
 * for. Shared by `/tv/setup`'s Pair step and the `/tv` device list, which both
 * ask for the devices again while it settles (#1044).
 */
export function CheckInStatus({ device }: { device: Device }) {
  const checkIn = deviceCheckIn(device);
  if (checkIn === "synced") {
    return (
      <span className="flex items-center gap-1.5 text-xs font-medium text-success">
        <CheckCircle2 size={14} aria-hidden="true" /> Seen and synced
        {device.lastSyncAt ? ` ${timeAgo(device.lastSyncAt)}` : ""}
      </span>
    );
  }
  if (checkIn === "failed") {
    return (
      <span className="flex items-center gap-1.5 text-xs text-danger">
        <AlertCircle size={14} aria-hidden="true" /> Its last sync failed{device.lastSyncError ? `: ${device.lastSyncError}` : ""}
      </span>
    );
  }
  return (
    <span className="flex items-center gap-1.5 text-xs" style={{ color: "var(--text-mute)" }}>
      <DotSpinner size={14} />
      {checkIn === "seen" && device.lastSeenAt ? `Seen ${timeAgo(device.lastSeenAt)}, syncing…` : "Waiting for it to check in…"}
    </span>
  );
}
