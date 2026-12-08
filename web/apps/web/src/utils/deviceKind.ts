import type { Device } from "../api";

export type DeviceKind = "tv" | "computer";

/**
 * What kind of device it is, from the build it last reported: the desktop app
 * reports `desktop`, the TV app its `full` or `playstore` build. Null until it
 * has reported once. The `Device` model has no kind of its own (#1043).
 */
export function deviceKind(device: Pick<Device, "flavor">): DeviceKind | null {
  if (!device.flavor) return null;
  return device.flavor === "desktop" ? "computer" : "tv";
}

/** A device kind as a row says it; "TV or computer" while the kind isn't known yet. */
export const DEVICE_KIND_LABEL: Record<DeviceKind, string> = { tv: "TV", computer: "Computer" };

/** How a device is referred to in a sentence: "this TV", "this computer", or "this device" while unknown. */
export function deviceNoun(device: Pick<Device, "flavor">): string {
  const kind = deviceKind(device);
  return kind === "computer" ? "computer" : kind === "tv" ? "TV" : "device";
}

/** How a build's flavour is said: the app store build reads better than the id. */
const FLAVOR_LABELS: Record<string, string> = { full: "Full", playstore: "Play Store", desktop: "Desktop" };

/** A flavour as a person reads it; one this build doesn't know stays as reported. */
export function flavorLabel(flavor: string): string {
  return FLAVOR_LABELS[flavor] ?? flavor;
}
