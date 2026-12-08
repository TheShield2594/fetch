import { beforeEach, describe, expect, it, vi } from "vitest";
import { clearScheduleRegistry, isJobRunnable, registerSchedule, runJobNow } from "./job-registry.js";

beforeEach(() => {
  clearScheduleRegistry();
});

describe("job registry", () => {
  it("starts the tick that runs a job, under any of the job names it runs", () => {
    const runNow = vi.fn(() => "started" as const);
    registerSchedule(["trakt-history-poll", "trakt-list-sync"], { runNow });

    expect(runJobNow("trakt-list-sync")).toBe("started");
    expect(runJobNow("trakt-history-poll")).toBe("started");
    expect(runNow).toHaveBeenCalledTimes(2);
  });

  it("passes on that the tick is already running", () => {
    registerSchedule(["simkl-sync"], { runNow: () => "running" as const });

    expect(runJobNow("simkl-sync")).toBe("running");
  });

  it("knows nothing of a job whose schedule isn't configured here", () => {
    registerSchedule(["simkl-sync"], { runNow: () => "started" as const });

    expect(runJobNow("mdblist-sync")).toBe("unknown");
    expect(runJobNow("not-a-job")).toBe("unknown");
    expect(isJobRunnable("mdblist-sync")).toBe(false);
    expect(isJobRunnable("simkl-sync")).toBe(true);
  });
});
