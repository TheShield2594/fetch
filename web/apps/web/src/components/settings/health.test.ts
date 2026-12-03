import { describe, expect, it } from "vitest";
import type { JobRun } from "../../api";
import {
  healthDotClass,
  worstHealthTone,
  healthSummary,
  jobsHealth,
  lastRunLabel,
  optionalKeyHealth,
  tmdbHealth,
  traktHealth,
  type JobStatus,
  mediaServersHealth,
  trackerHealth,
  webhookHealth,
} from "./health";

const timeAgo = () => "4m ago";
const run = (job: string, over: Partial<JobRun> = {}): JobRun => ({
  job,
  status: "ok",
  message: null,
  durationMs: 120,
  overran: false,
  at: "2026-09-09T13:00:00.000Z",
  ...over,
});
const jobs = (over: Partial<JobStatus> = {}): JobStatus => ({ failures: [], runs: [], ...over });

describe("healthDotClass", () => {
  it("gives an unconfigured source the plain dot, not a fault's colour", () => {
    expect(healthDotClass("idle")).toBe("status-dot");
    expect(healthDotClass("ok")).toBe("status-dot status-dot--ok");
    expect(healthDotClass("warn")).toBe("status-dot status-dot--warn");
    expect(healthDotClass("bad")).toBe("status-dot status-dot--bad");
  });
});

describe("traktHealth", () => {
  const connected = { connected: true, configured: true, expiresAt: "2027-01-01T00:00:00.000Z" };
  // Every call pins the clock. Left to `Date.now()` these cases would pass
  // until the fixture's expiry and then start reporting "Token expired" for a
  // connected account — a test that changes its answer on a date is not a test.
  const NOW = new Date("2026-09-09T12:00:00.000Z").getTime();

  it("separates 'no credentials' from 'no account linked' — they need different fixes", () => {
    expect(traktHealth({ connected: false, configured: false, expiresAt: null }, null, timeAgo, NOW)).toEqual({
      tone: "idle",
      label: "Not set up",
    });
    expect(traktHealth({ connected: false, configured: true, expiresAt: null }, null, timeAgo, NOW)).toEqual({
      tone: "warn",
      label: "Not connected",
    });
  });

  it("leaves a member's unlinked Trakt quiet: for them it is optional, like Simkl", () => {
    expect(
      traktHealth({ connected: false, configured: true, expiresAt: null }, null, timeAgo, NOW, { optional: true })
    ).toEqual({ tone: "idle", label: "Not connected" });
    expect(
      traktHealth({ ...connected, expiresAt: "2026-01-01T00:00:00.000Z" }, null, timeAgo, NOW, { optional: true })
    ).toEqual({ tone: "bad", label: "Token expired" });
  });

  it("calls an expired token what it is — the commonest reason history quietly stops", () => {
    expect(
      traktHealth({ ...connected, expiresAt: "2026-01-01T00:00:00.000Z" }, null, timeAgo, NOW)
    ).toEqual({ tone: "bad", label: "Token expired" });
  });

  it("reports when it last actually ran, not merely that it is connected", () => {
    expect(traktHealth(connected, jobs({ runs: [run("trakt-history-poll")] }), timeAgo, NOW)).toEqual({
      tone: "ok",
      label: "Synced 4m ago",
    });
  });

  it("says only 'Connected' for an account that has never synced", () => {
    expect(traktHealth(connected, jobs(), timeAgo, NOW)).toEqual({ tone: "ok", label: "Connected" });
  });

  it("lets a failing poll outrank a recorded success, which may predate it", () => {
    const status = jobs({
      runs: [run("trakt-history-poll")],
      failures: [{ job: "trakt-history-poll", message: "401", failedAt: "2026-09-09T13:05:00.000Z" }],
    });

    expect(traktHealth(connected, status, timeAgo, NOW)).toEqual({ tone: "bad", label: "Last sync failed" });
  });

  it("still reports a connected account when the job list is the thing that failed", () => {
    // A missing "synced 4m ago" is a smaller loss than a wrong one, so `jobs`
    // stays nullable where the status itself does not.
    expect(traktHealth(connected, null, timeAgo, NOW)).toEqual({ tone: "ok", label: "Connected" });
  });
});

describe("tmdbHealth", () => {
  it("treats a missing TMDB key as a fault, because the app is visibly broken without one", () => {
    expect(tmdbHealth({ configured: false, source: null })).toEqual({
      tone: "warn",
      label: "Not set up — no artwork",
    });
  });

  it("says where a configured key came from, since one of the two can't be edited here", () => {
    expect(tmdbHealth({ configured: true, source: "env" })).toEqual({
      tone: "ok",
      label: "Ready (set by the server)",
      // Nothing to enter in Settings, so the section is left out there.
      setByServer: true,
    });
    expect(tmdbHealth({ configured: true, source: "db" })).toEqual({
      tone: "ok",
      label: "Ready",
    });
  });
});

describe("optionalKeyHealth", () => {
  it("is never a fault — these buy extra ratings and prettier posters, nothing more", () => {
    expect(optionalKeyHealth(false)).toEqual({ tone: "idle", label: "Not set up" });
    expect(optionalKeyHealth(true)).toEqual({ tone: "ok", label: "Ready" });
  });
});

describe("jobsHealth", () => {
  it("counts failures first", () => {
    const status = jobs({ failures: [{ job: "scrobble-cleanup", message: "x", failedAt: "y" }] });

    expect(jobsHealth(status)).toEqual({ tone: "bad", label: "1 failing" });
  });

  it("warns about a job running less often than configured, which no failure list can show", () => {
    expect(jobsHealth(jobs({ runs: [run("trakt-history-poll", { overran: true })] }))).toEqual({
      tone: "warn",
      label: "1 overrunning",
    });
  });

  it("is healthy when nothing failed and nothing overran", () => {
    expect(jobsHealth(jobs({ runs: [run("scrobble-cleanup")] }))).toEqual({ tone: "ok", label: "All healthy" });
  });

  it("counts every failure, not just the first", () => {
    const status = jobs({
      failures: [
        { job: "scrobble-cleanup", message: "x", failedAt: "y" },
        { job: "trakt-history-poll", message: "x", failedAt: "y" },
      ],
    });

    expect(jobsHealth(status)).toEqual({ tone: "bad", label: "2 failing" });
  });
});

describe("lastRunLabel", () => {
  it("is null for a job that has never been seen, which is not the same as one that just ran", () => {
    expect(lastRunLabel(jobs(), "trakt-history-poll", timeAgo)).toBeNull();
    expect(lastRunLabel(null, "trakt-history-poll", timeAgo)).toBeNull();
    expect(lastRunLabel(jobs({ runs: [run("trakt-history-poll")] }), "trakt-history-poll", timeAgo)).toBe("4m ago");
  });
});

describe("healthSummary", () => {
  it("counts only what has been set up, so the number is one a reader can act on", () => {
    expect(
      healthSummary({
        trakt: { tone: "ok", label: "Synced 4m ago" },
        tmdb: { tone: "warn", label: "No key" },
        omdb: { tone: "idle", label: "Not set up" },
        rpdb: { tone: "idle", label: "Not set up" },
      })
    ).toBe("1 needs a look · 2 not set up");
  });

  it("leaves the unconfigured clause off when there is nothing to say", () => {
    expect(healthSummary({ trakt: { tone: "ok", label: "x" }, tmdb: { tone: "ok", label: "y" } })).toBe(
      "All working"
    );
  });

  it("stays singular for one source", () => {
    expect(healthSummary({ trakt: { tone: "bad", label: "x" } })).toBe("1 needs a look");
  });

  it("says so plainly when nothing is connected at all", () => {
    expect(healthSummary({ omdb: { tone: "idle", label: "Not set up" } })).toBe("Nothing connected yet");
  });

  it("says nothing at all before the statuses land", () => {
    expect(healthSummary({})).toBe("");
  });
});

describe("trackerHealth", () => {
  const ago = (iso: string) => `at ${iso}`;

  it("treats a sign-in nobody made as a choice, not a fault", () => {
    expect(trackerHealth({ configured: true, connected: false, lastSyncedAt: null }, ago)).toEqual({ tone: "idle", label: "Not connected" });
    expect(trackerHealth({ configured: false, connected: false, lastSyncedAt: null }, ago).tone).toBe("idle");
  });

  it("says when a connected tracker last synced", () => {
    expect(trackerHealth({ configured: true, connected: true, lastSyncedAt: "T" }, ago)).toEqual({ tone: "ok", label: "Synced at T" });
    expect(trackerHealth({ configured: true, connected: true, lastSyncedAt: null }, ago).label).toBe("Connected");
  });
});

describe("mediaServersHealth", () => {
  const ago = (iso: string) => `at ${iso}`;

  it("is idle with no servers linked", () => {
    expect(mediaServersHealth([], ago)).toEqual({ tone: "idle", label: "Not set up" });
  });

  it("counts the servers and reports the most recent sync", () => {
    const health = mediaServersHealth([{ lastSyncedAt: "2026-01-01" }, { lastSyncedAt: "2026-03-01" }, { lastSyncedAt: null }], ago);
    expect(health).toEqual({ tone: "ok", label: "3 servers · synced at 2026-03-01" });
  });
});

describe("webhookHealth", () => {
  const ago = (iso: string) => `at ${iso}`;
  const now = Date.parse("2026-11-12T12:00:00Z");

  it("is idle with no link", () => {
    expect(webhookHealth({ configured: false, createdAt: null }, ago, now).tone).toBe("idle");
  });

  it("says when a media server last got through", () => {
    expect(webhookHealth({ configured: true, createdAt: "2026-11-01T00:00:00Z", lastUsedAt: "T" }, ago, now)).toMatchObject({
      tone: "ok",
      label: "Last delivery at T",
    });
  });

  it("waits a day before calling a silent link a problem", () => {
    expect(webhookHealth({ configured: true, createdAt: "2026-11-12T10:00:00Z", lastUsedAt: null }, ago, now)).toMatchObject({
      tone: "ok",
      label: "Waiting for the first delivery",
    });
    expect(webhookHealth({ configured: true, createdAt: "2026-11-10T10:00:00Z", lastUsedAt: null }, ago, now)).toMatchObject({
      tone: "warn",
      label: "Nothing received yet",
    });
  });
});

describe("worstHealthTone", () => {
  it("is the worst state someone should act on, or nothing", () => {
    expect(worstHealthTone({})).toBeNull();
    expect(worstHealthTone({ a: { tone: "ok", label: "" }, b: { tone: "idle", label: "" } })).toBeNull();
    expect(worstHealthTone({ a: { tone: "ok", label: "" }, b: { tone: "warn", label: "" } })).toBe("warn");
    expect(worstHealthTone({ a: { tone: "bad", label: "" }, b: { tone: "warn", label: "" } })).toBe("bad");
  });
});
