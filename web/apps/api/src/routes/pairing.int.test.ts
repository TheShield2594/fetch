import { beforeAll, describe, expect, it } from "vitest";
import type { FastifyInstance } from "fastify";
import { hashPairingCheck, hashSecret } from "../lib/device-token.js";
import { prisma } from "../lib/prisma.js";
import { buildIntApp } from "../lib/test-fixtures/int-db.js";
import devicesRoutes from "./devices.js";

// What a mock can't show: requests sent at the same moment, and which of them
// the database lets through.

let app: FastifyInstance;
beforeAll(async () => {
  app = await buildIntApp(devicesRoutes);
});

describe("starting many pairings at once", () => {
  it("never gives one address more than its share", async () => {
    const answers = await Promise.all(
      Array.from({ length: 12 }, () => app.inject({ method: "POST", url: "/devices/pair/start", payload: {} }))
    );
    const statuses = answers.map((answer) => answer.statusCode);
    expect(new Set(statuses)).toEqual(new Set([201, 429]));
    expect(statuses.filter((status) => status === 201)).toHaveLength(3);
    expect(await prisma.devicePairing.count()).toBe(3);
  });
});

describe("the characters a TV adds to a hub's code", () => {
  const secret = "a-poll-secret";
  const confirmed = () =>
    prisma.devicePairing.create({
      data: {
        code: "ABCDEFGH",
        pollSecretHash: hashSecret(secret),
        checkHash: hashPairingCheck(hashSecret(secret), "JKMN"),
        deviceName: "Den",
        confirmedAt: new Date(),
        expiresAt: new Date(Date.now() + 60_000),
      },
    });
  const poll = (check: string) =>
    app.inject({ method: "GET", url: "/devices/pair/poll", headers: { "x-pairing-secret": secret, "x-pairing-check": check } });

  it("allow one try, however many are sent together", async () => {
    await confirmed();
    const answers = await Promise.all(["AAAA", "BBBB", "CCCC", "DDDD"].map(poll));
    expect(answers.map((answer) => answer.statusCode)).toEqual([404, 404, 404, 404]);
    // The right one comes too late.
    expect((await poll("JKMN")).statusCode).toBe(404);
    expect(await prisma.devicePairing.count()).toBe(0);
    expect(await prisma.device.count()).toBe(0);
  });
});
