import type { FastifyBaseLogger } from "fastify";
import { beforeEach, describe, expect, it, vi } from "vitest";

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

  it("runs each connected profile's jobs in order, then the lists of profiles that only link them", async () => {
    const ran: string[] = [];
    await trackerTick(trakt(async (profileId) => ran.push(profileId)), log)({ runJob });

    expect(order).toEqual([
      "trakt-history-poll", "trakt-playback-sync", "trakt-list-sync",
      "trakt-history-poll", "trakt-playback-sync", "trakt-list-sync",
      "trakt-list-sync",
    ]);
    expect(ran).toEqual(["a", "a", "b", "b"]);
    expect(listOtherLinkedProfiles).toHaveBeenCalledWith("trakt", ["a", "b"]);
    expect(vi.mocked(syncProfileListLinks).mock.calls.map(([profileId]) => profileId)).toEqual(["a", "b", "linked-only"]);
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
