import type { FastifyBaseLogger } from "fastify";
import type { JobName } from "./job-status.js";
import type { RunJob } from "./scheduler.js";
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
 * A tracker's tick: each connected profile's jobs in order, then its linked
 * lists; then the linked lists of profiles that never connected. `runJob`
 * contains each failure, so one profile's expired token doesn't stop the
 * others syncing.
 */
export const trackerTick =
  (tracker: TrackerSchedule, log: FastifyBaseLogger) =>
  async ({ runJob }: { runJob: RunJob }): Promise<void> => {
    const { listLinks } = tracker;
    const profiles = await tracker.listProfiles();
    for (const profileId of profiles) {
      for (const { job, run } of tracker.jobs) await runJob(job, () => run(profileId));
      if (listLinks) await runJob(listLinks.job, () => syncProfileListLinks(profileId, listLinks.provider, log));
    }
    if (!listLinks) return;
    for (const profileId of await listOtherLinkedProfiles(listLinks.provider, profiles)) {
      await runJob(listLinks.job, () => syncProfileListLinks(profileId, listLinks.provider, log));
    }
  };
