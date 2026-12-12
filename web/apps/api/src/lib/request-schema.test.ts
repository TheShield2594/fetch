import { describe, expect, it } from "vitest";
import type { FastifyPluginAsync } from "fastify";
import { buildRouteApp } from "./test-fixtures/route-app.js";
import { optionalBody } from "./request-schema.js";

const bodySchema = {
  type: "object",
  properties: { full: { type: "boolean" } },
} as const;

const echo: FastifyPluginAsync = async (app) => {
  app.post("/echo", optionalBody(bodySchema), async (request) => ({ body: request.body }));
};

const buildApp = () => buildRouteApp(async () => ({ default: echo }));

describe("optionalBody", () => {
  it("lets a POST with no body through, as an empty object", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/echo" });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ body: {} });
  });

  it("treats a JSON null body the same way", async () => {
    const app = await buildApp();
    const response = await app.inject({
      method: "POST",
      url: "/echo",
      headers: { "content-type": "application/json" },
      payload: "null",
    });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ body: {} });
  });

  it("still validates a body that is there", async () => {
    const app = await buildApp();
    const ok = await app.inject({ method: "POST", url: "/echo", payload: { full: true } });
    expect(ok.json()).toEqual({ body: { full: true } });

    const refused = await app.inject({ method: "POST", url: "/echo", payload: { full: "yes" } });
    expect(refused.statusCode).toBe(400);
    expect(refused.json()).toEqual({ error: "full must be a boolean" });
  });

  it("refuses a body that isn't an object", async () => {
    const app = await buildApp();
    const response = await app.inject({ method: "POST", url: "/echo", payload: [1] });
    expect(response.statusCode).toBe(400);
    expect(response.json()).toEqual({ error: "body must be an object" });
  });
});
