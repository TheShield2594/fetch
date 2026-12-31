import type { FastifyBaseLogger } from "fastify";
import type { JobName } from "./job-status.js";
import { runForEach, type RunJob } from "./scheduler.js";
import { listOtherLinkedProfiles, syncProfileListLinks, type ListLinkProvider } from "./list-links.js";

/**
 * One tracker's scheduled sync (#1437): Trakt, Simkl and MDBList each used to
 * hand-roll the same loop in `index.ts`. What differs between them is said
 * here; the loop itself is `trackerTick`, once.
 */
export type TrackerSchedule = {
  /** Names the tick in logs, as "Trakt poll". */
  label: string;
  /** The setting that sets [intervalSec], named when it turns the schedule off. */
  intervalSetting: string;
  intervalSec: number;
  /** Every profile that connected the tracker. */
  listProfiles: () => Promise<string[]>;
  /** Run in this order for each of those profiles. */
  jobs: { job: JobName; run: (profileId: string) => Promise<unknown> }[];
  /**
   * Lists linked to the tracker: synced after a connected profile's own jobs,
   * and also for a profile that links lists from it without having connected.
   */
  listLinks?: { job: JobName; provider: ListLinkProvider };
};

/** The jobs a tracker's tick runs, for Settings → Sync status to start one now. */
export const trackerJobNames = (tracker: TrackerSchedule): JobName[] => [
  ...tracker.jobs.map(({ job }) => job),
  ...(tracker.listLinks ? [tracker.listLinks.job] : []),
];

/**
 * A tracker's tick: its jobs in order, each over every connected profile, then
 * the linked lists of those and of profiles that never connected. Each profile
 * is tried, so one's expired token doesn't stop the others syncing, and each
 * job is recorded once for all of them (`runForEach`).
 */
export const trackerTick =
  (tracker: TrackerSchedule, log: FastifyBaseLogger) =>
  async ({ runJob }: { runJob: RunJob }): Promise<void> => {
    const { listLinks } = tracker;
    const profiles = await tracker.listProfiles();
    for (const { job, run } of tracker.jobs) await runForEach(runJob, job, profiles, run);
    if (!listLinks) return;
    const linked = [...profiles, ...(await listOtherLinkedProfiles(listLinks.provider, profiles))];
    await runForEach(runJob, listLinks.job, linked, (profileId) => syncProfileListLinks(profileId, listLinks.provider, log));
  };
