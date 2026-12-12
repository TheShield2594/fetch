import type { Prisma } from "@prisma/client";
import { isTvAppTooOld } from "./version.js";

/** A paired device as the pairing and rename replies give it. */
export const toDeviceView = (device: { id: string; name: string; createdAt: Date; lastSeenAt: Date | null }) => ({
  id: device.id,
  name: device.name,
  createdAt: device.createdAt.toISOString(),
  lastSeenAt: device.lastSeenAt?.toISOString() ?? null,
});

/** The columns `toDeviceSyncView` reads. */
export const DEVICE_SYNC_SELECT = {
  id: true,
  name: true,
  lastSeenAt: true,
  appVersion: true,
  flavor: true,
  lastSyncAt: true,
  lastSyncOk: true,
  lastSyncError: true,
} satisfies Prisma.DeviceSelect;

export type DeviceSyncRow = Prisma.DeviceGetPayload<{ select: typeof DEVICE_SYNC_SELECT }>;

/**
 * A device with the build it runs and how its last sync went (#1435): the one
 * shape `/devices` and `/sync/overview` both list devices in, so a field added
 * for one can't be missing from the other.
 */
export const toDeviceSyncView = (device: DeviceSyncRow) => ({
  id: device.id,
  name: device.name,
  lastSeenAt: device.lastSeenAt?.toISOString() ?? null,
  appVersion: device.appVersion,
  flavor: device.flavor,
  lastSyncAt: device.lastSyncAt?.toISOString() ?? null,
  lastSyncOk: device.lastSyncOk,
  lastSyncError: device.lastSyncError,
  // Below what this server serves: the TV is refused with a 426 until its app
  // is updated (#639). The replies carry the minimum as `minTvApp`.
  appTooOld: isTvAppTooOld(device.appVersion),
});
