import type { FastifyRequest } from "fastify";
import { describe, expect, it } from "vitest";
import { requireProfileId } from "./request-profile.js";

const requestWith = (profileId: string | undefined) =>
  ({ profileId, method: "GET", url: "/lists?x=1", routeOptions: { url: "/lists" } }) as unknown as FastifyRequest;

describe("requireProfileId", () => {
  it("returns the profile resolveProfile chose", () => {
    expect(requireProfileId(requestWith("p1"))).toBe("p1");
  });

  it("throws instead of letting an unset profile reach a query", () => {
    expect(() => requireProfileId(requestWith(undefined))).toThrow("GET /lists has no profile");
  });
});
