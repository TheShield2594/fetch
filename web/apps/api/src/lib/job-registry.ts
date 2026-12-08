import type { JobName } from "./job-status.js";
import type { ScheduledJob } from "./scheduler.js";

// Which schedule runs which job, for Settings → Sync status's "Run now". One
// tick can run several jobs (the Trakt poll runs four), so starting a job means
// starting its whole tick, and the tick's in-flight guard is what stops a press
// overlapping a run already going. A schedule that isn't configured on this
// server (an interval set to 0) is never registered, so its jobs are unknown.
const schedules = new Map<JobName, Pick<ScheduledJob, "runNow">>();

export type RunJobNowResult = "started" | "running" | "unknown";

/** Records that `job`'s tick runs each of `jobNames`. Returns the job, so a call can wrap `everyInterval`. */
export function registerSchedule<T extends Pick<ScheduledJob, "runNow">>(jobNames: readonly JobName[], job: T): T {
  for (const name of jobNames) schedules.set(name, job);
  return job;
}

export function isJobRunnable(name: string): boolean {
  return schedules.has(name as JobName);
}

/** Starts the tick that runs `name`, unless it is already running or not scheduled here. */
export function runJobNow(name: string): RunJobNowResult {
  const job = schedules.get(name as JobName);
  return job ? job.runNow() : "unknown";
}

/** Test-only: forget every registration. */
export function clearScheduleRegistry(): void {
  schedules.clear();
}
