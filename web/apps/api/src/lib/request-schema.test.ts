import { describe, expect, it } from "vitest";
import type { FastifyPluginAsync } from "fastify";
import { buildRouteApp } from "./test-fixtures/route-app.js";
import { optionalBody, parsedFields } from "./request-schema.js";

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

describe("parsedFields", () => {
  const plugin: FastifyPluginAsync = async (app) => {
    app.get("/q", { schema: { querystring: parsedFields("tz") } }, async (request) => ({ query: request.query }));
    app.post("/b", optionalBody(parsedFields("pin")), async (request) => ({ body: request.body }));
  };
  const build = () => buildRouteApp(async () => ({ default: plugin }));

  it("refuses nothing a query can hold, a repeated field included", async () => {
    const app = await build();
    const response = await app.inject({ method: "GET", url: "/q?tz=a&tz=b" });
    expect(response.statusCode).toBe(200);
    expect(response.json()).toEqual({ query: { tz: ["a", "b"] } });
  });

  it("takes a field of any type in a body, and refuses only a body that isn't an object", async () => {
    const app = await build();
    const any = await app.inject({ method: "POST", url: "/b", payload: { pin: 1234 } });
    expect(any.json()).toEqual({ body: { pin: 1234 } });

    const notObject = await app.inject({ method: "POST", url: "/b", payload: ["1234"] });
    expect(notObject.statusCode).toBe(400);
    expect(notObject.json()).toEqual({ error: "body must be an object" });
  });
});
