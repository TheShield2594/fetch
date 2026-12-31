/**
 * TVs signed in to this install by pairing: the code a TV shows is confirmed
 * here, and each paired TV can be revoked on its own.
 */

import { request } from "./client";
import { runtimeConfig } from "./runtime";
import type { Device } from "./types";

/**
 * Where this browser reaches the API and the website, absolute. A code the TV
 * got from the pairing hub is handed to the API with these, so the TV is told
 * the addresses that actually work rather than whatever the server was
 * configured with.
 */
const pairingAddresses = () => {
  const origin = window.location.origin;
  let apiBase: string | undefined;
  try {
    apiBase = new URL(runtimeConfig.getApiBase(), `${origin}/`).toString().replace(/\/+$/, "");
  } catch {
    apiBase = undefined;
  }
  return { apiBase, webBase: origin };
};

export const devicesApi = {
  getDevices() {
    // #1050: minTvApp rides along so the row can say what to update to.
    return request<{ devices: Device[]; minTvApp?: string | undefined }>("/devices");
  },
  /**
   * Takes the account's password: the device stays signed in after this browser
   * doesn't. `shortCode`: the person says the device shows eight characters and no more,
   * as one from before the last four were added does. `acceptAddress`, when it
   * comes back, is what the device now shows and asks to be accepted.
   */
  confirmPairing({ code, name, currentPassword, shortCode }: { code: string; name?: string | undefined; currentPassword: string; shortCode?: boolean }) {
    return request<{ deviceName: string; acceptAddress?: string }>("/devices/pair/confirm", {
      method: "POST",
      body: JSON.stringify({ code, currentPassword, ...(name ? { name } : {}), ...(shortCode ? { shortCode } : {}), ...pairingAddresses() }),
    });
  },
  renameDevice(deviceId: string, name: string) {
    return request<{ device: Device }>(`/devices/${encodeURIComponent(deviceId)}`, {
      method: "PATCH",
      body: JSON.stringify({ name }),
    });
  },
  revokeDevice(deviceId: string) {
    return request<void>(`/devices/${encodeURIComponent(deviceId)}`, { method: "DELETE" });
  },
  /** Signs out every TV this account paired. */
  revokeAllDevices() {
    return request<{ count: number }>("/devices", { method: "DELETE" });
  },
};
