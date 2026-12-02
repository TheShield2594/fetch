import Fastify from "fastify";
import { afterEach, describe, expect, it, vi } from "vitest";
import { registerOpenApi } from "./openapi.js";

describe("GET /openapi.json", () => {
  const app = Fastify();
  afterEach(() => app.close());

  it("describes the routes registered after it", async () => {
    registerOpenApi(app, "1.2.3");
    // In a plugin, as every route of the API is: the spec learns of routes
    // registered after the plugin that builds it has loaded.
    app.register(async (routes) => {
      routes.get("/lists/:id", async () => ({}));
      routes.post(
        "/watch",
        { schema: { body: { type: "object", required: ["imdbId"], properties: { imdbId: { type: "string" } } } } },
        async () => ({})
      );
    });

    const spec = (await app.inject({ method: "GET", url: "/openapi.json" })).json();

    expect(spec.openapi).toBe("3.0.3");
    expect(spec.info.version).toBe("1.2.3");
    expect(spec.components.securitySchemes.bearer).toMatchObject({ type: "http", scheme: "bearer" });
    expect(spec.paths["/lists/{id}"].get.tags).toEqual(["lists"]);
    expect(spec.paths["/lists/{id}"].get.parameters[0]).toMatchObject({ name: "id", in: "path" });
    expect(spec.paths["/watch"].post.requestBody.content["application/json"].schema.required).toEqual(["imdbId"]);
    // The spec doesn't list itself.
    expect(spec.paths["/openapi.json"]).toBeUndefined();
  });
});

describe("the API's own routes in the spec", () => {
  it("lists the main routes, with or without a schema", async () => {
    vi.resetModules();
    vi.doMock("./prisma.js", () => ({ prisma: {} }));
    const app = Fastify();
    try {
      registerOpenApi(app, "1.2.3");
      for (const load of [
        () => import("../routes/auth.js"),
        () => import("../routes/access-tokens.js"),
        () => import("../routes/oidc.js"),
        () => import("../routes/profiles.js"),
        () => import("../routes/watch.js"),
        () => import("../routes/lists.js"),
      ]) {
        app.register((await load()).default);
      }
      await app.ready();

      const spec = app.swagger() as { paths: Record<string, Record<string, unknown>> };

      for (const [path, method] of [
        ["/auth/login", "post"],
        ["/auth/status", "get"],
        ["/auth/tokens", "post"],
        ["/auth/tokens/{id}", "delete"],
        ["/auth/oidc/login", "post"],
        ["/auth/oidc/callback", "get"],
        ["/profiles", "get"],
        ["/watch/history", "get"],
        ["/lists", "get"],
      ] as const) {
        expect(spec.paths[path]?.[method], `${method.toUpperCase()} ${path}`).toBeDefined();
      }
    } finally {
      await app.close();
      vi.doUnmock("./prisma.js");
    }
  });
});
