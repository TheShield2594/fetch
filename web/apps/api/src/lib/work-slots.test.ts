import Fastify from "fastify";
import { describe, expect, it } from "vitest";
import { createWorkSlots } from "./work-slots.js";

/** An app whose `POST /work` runs until `finish` is called, as the account in `x-account`. */
const buildApp = async () => {
  const slots = createWorkSlots({ perAccount: 2, total: 3, busyMessage: "Busy" });
  const waiting: ((fail?: boolean) => void)[] = [];
  const app = Fastify();
  app.addHook("onRequest", async (request) => {
    request.auth = { kind: "pat", tokenId: "t", accountId: String(request.headers["x-account"]), readOnly: false };
  });
  app.post("/work", async (request, reply) =>
    slots(request, reply, () => new Promise((resolve, reject) => waiting.push((fail) => (fail ? reject(new Error("no")) : resolve({ ok: true })))))
  );
  await app.ready();
  const start = async (account: string) => {
    const before = waiting.length;
    const response = app.inject({ method: "POST", url: "/work", headers: { "x-account": account } });
    void response.then(() => undefined);
    await new Promise((resolve) => setTimeout(resolve, 20));
    return { response, started: waiting.length > before };
  };
  return { start, waiting };
};

describe("work slots", () => {
  it("bounds what one account runs at once, and what everyone does", async () => {
    const { start, waiting } = await buildApp();
    const [one, two] = [await start("a"), await start("a")];
    expect([one.started, two.started]).toEqual([true, true]);

    const third = await (await start("a")).response;
    expect(third.statusCode).toBe(429);
    expect(third.headers["retry-after"]).toBe("30");
    expect(third.json()).toEqual({ error: "Busy", code: "busy" });

    // Another account still has room, until the server's own limit.
    const other = await start("b");
    expect(other.started).toBe(true);
    expect((await (await start("c")).response).statusCode).toBe(429);

    // One ending, by failing too, makes room again.
    waiting[0]!(true);
    expect((await one.response).statusCode).toBe(500);
    const next = await start("c");
    expect(next.started).toBe(true);

    for (const finish of waiting) finish();
    await Promise.all([two.response, other.response, next.response]);
  });
});
