/**
 * Ask a helper: the TV shows a short code, and someone signed in here types it
 * to see that TV's Check everything report and fix its profile.
 *
 * Only the joining, the session and leaving live here. The fixing goes
 * through the per-profile calls the TV page already makes (`api/tv.ts`),
 * addressed by the session's profile id in the path: the server lets the
 * helper through those for that one profile while the session is open. Calls
 * that pick the profile from the `x-profile-id` header get no such pass.
 */

import { request } from "./client";

export type HelpReportRow = {
  key: string;
  tone: "good" | "attention" | "checking";
  title: string;
  detail: string;
};

export type HelpReportAddon = {
  name: string;
  /** The server's id for the addon, when it matched the TV's address to one. */
  addonId?: string | undefined;
  enabled: boolean;
  status: "ok" | "slow" | "failing" | "unknown";
};

/** What the TV's Check everything screen said, as the TV sent it. */
export type HelpReport = {
  rows: HelpReportRow[];
  addons: HelpReportAddon[];
  appVersion?: string | undefined;
};

export type HelperSession = {
  id: string;
  deviceName: string;
  /** The profile on the TV being helped: another account's, as a rule. */
  profile: { id: string; name: string };
  /**
   * Where the addons that profile runs are kept: its own id, or the TV's main
   * profile's when it is set to use those. The helper may change them there.
   */
  addonsProfileId: string;
  /**
   * Those addons are the main profile's and it has a PIN: a helper on this
   * profile isn't let into them. Absent on a server from before that.
   */
  addonsLocked?: boolean;
  expiresAt: string;
  /** False once the TV pressed Stop, the helper left, or the hour ran out. */
  open: boolean;
  /** Null until the TV has sent one. */
  report: HelpReport | null;
  reportAt: string | null;
};

/** What is left to read of a session that is over. */
export type EndedHelperSession = { id: string; open: false };

export const helpApi = {
  /** Dashes, spaces and case are the server's to ignore; the code is six characters. */
  joinHelpSession(code: string) {
    return request<{ session: HelperSession }>("/help/join", {
      method: "POST",
      body: JSON.stringify({ code }),
    });
  },
  getHelpSession(sessionId: string, signal?: AbortSignal) {
    return request<{ session: HelperSession | EndedHelperSession }>(`/help/sessions/${encodeURIComponent(sessionId)}`, {
      signal,
    });
  },
  /** Ends the session: the TV is told no one is helping any more. */
  leaveHelpSession(sessionId: string) {
    return request<void>(`/help/sessions/${encodeURIComponent(sessionId)}`, {
      method: "DELETE",
    });
  },
};
