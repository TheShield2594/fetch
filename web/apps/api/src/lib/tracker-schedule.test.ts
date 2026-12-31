import type { FastifyBaseLogger } from "fastify";
import { beforeEach, describe, expect, it, vi } from "vitest";

// The scheduler's own collaborators, which record and announce a run.
vi.mock("./job-status.js", () => ({ recordJobSuccess: vi.fn(), recordJobFailure: vi.fn() }));
vi.mock("./admin-alerts.js", () => ({ jobAlertFor: vi.fn(), sendAdminAlert: vi.fn() }));
vi.mock("./list-links.js", () => ({
  listOtherLinkedProfiles: vi.fn(),
  syncProfileListLinks: vi.fn(),
}));

const { listOtherLinkedProfiles, syncProfileListLinks } = await import("./list-links.js");
const { trackerJobNames, trackerTick } = await import("./tracker-schedule.js");
import type { TrackerSchedule } from "./tracker-schedule.js";
import type { RunJob } from "./scheduler.js";

const log = {} as FastifyBaseLogger;

describe("trackerTick", () => {
  const order: string[] = [];
  const runJob: RunJob = async (job, run) => {
    order.push(job);
    await run();
  };

  beforeEach(() => {
    order.length = 0;
    vi.mocked(listOtherLinkedProfiles).mockResolvedValue(["linked-only"]);
    vi.mocked(syncProfileListLinks).mockResolvedValue(undefined as never);
  });

  const trakt = (run: (profileId: string) => Promise<unknown>): TrackerSchedule => ({
    label: "Trakt poll",
    intervalSetting: "TRAKT_POLL_INTERVAL_SEC",
    intervalSec: 300,
    listProfiles: async () => ["a", "b"],
    jobs: [
      { job: "trakt-history-poll", run },
      { job: "trakt-playback-sync", run },
    ],
    listLinks: { job: "trakt-list-sync", provider: "trakt" },
  });

  it("runs each job over every connected profile, one run of each, then the linked lists", async () => {
    const ran: string[] = [];
    await trackerTick(trakt(async (profileId) => ran.push(profileId)), log)({ runJob });

    expect(order).toEqual(["trakt-history-poll", "trakt-playback-sync", "trakt-list-sync"]);
    expect(ran).toEqual(["a", "b", "a", "b"]);
    expect(listOtherLinkedProfiles).toHaveBeenCalledWith("trakt", ["a", "b"]);
    expect(vi.mocked(syncProfileListLinks).mock.calls.map(([profileId]) => profileId)).toEqual(["a", "b", "linked-only"]);
  });

  it("tries every profile, and fails the run once for those that failed", async () => {
    const ran: string[] = [];
    const failures: string[] = [];
    const record: RunJob = async (job, run) => {
      await run().catch((error: Error) => failures.push(`${job}: ${error.message}`));
    };
    await trackerTick({
      label: "Trakt poll",
      intervalSetting: "TRAKT_POLL_INTERVAL_SEC",
      intervalSec: 300,
      listProfiles: async () => ["a", "b"],
      jobs: [{ job: "trakt-history-poll", run: async (profileId) => {
        ran.push(profileId);
        if (profileId === "a") throw new Error("token expired");
      } }],
    }, log)({ runJob: record });

    expect(ran).toEqual(["a", "b"]);
    expect(failures).toEqual(["trakt-history-poll: Failed for 1 of 2: token expired"]);
  });

  it("asks nothing about linked lists for a tracker without them", async () => {
    const simkl: TrackerSchedule = {
      label: "Simkl sync",
      intervalSetting: "SIMKL_POLL_INTERVAL_SEC",
      intervalSec: 900,
      listProfiles: async () => ["a"],
      jobs: [{ job: "simkl-sync", run: async () => undefined }],
    };
    await trackerTick(simkl, log)({ runJob });

    expect(order).toEqual(["simkl-sync"]);
    expect(listOtherLinkedProfiles).not.toHaveBeenCalled();
    expect(trackerJobNames(simkl)).toEqual(["simkl-sync"]);
  });

  it("lists every job its tick runs, the list sync last", () => {
    expect(trackerJobNames(trakt(async () => undefined))).toEqual([
      "trakt-history-poll", "trakt-playback-sync", "trakt-list-sync",
    ]);
  });
});
