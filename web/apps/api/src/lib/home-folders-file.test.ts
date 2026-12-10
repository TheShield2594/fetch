import { describe, expect, it, vi } from "vitest";
import { fetchHomeFoldersFile, homeFoldersUrlForLog, normalizeHomeFoldersUrl } from "./home-folders-file.js";

const scope = { allowPrivateNetwork: false } as never;
const rows = [{ id: "r", title: "Studios", folders: [] }];

describe("fetchHomeFoldersFile", () => {
  it("hands back a Home folders file as it was", async () => {
    const body = JSON.stringify(rows);
    const fetcher = vi.fn(async () => new Response(body, { status: 200 }));
    expect(await fetchHomeFoldersFile("https://x.example/h.json", scope, { fetcher })).toEqual({ ok: true, body });
  });

  it("refuses something that isn't Home folders, and says when nothing is there", async () => {
    let fetcher = vi.fn(async () => new Response(JSON.stringify({ hello: 1 }), { status: 200 }));
    expect((await fetchHomeFoldersFile("https://x.example/h.json", scope, { fetcher })).ok).toBe(false);
    fetcher = vi.fn(async () => new Response("", { status: 404 }));
    const missing = await fetchHomeFoldersFile("https://x.example/h.json", scope, { fetcher });
    expect(missing.ok === false && missing.reason).toMatch(/Nothing is there/);
  });

  it("says when the server may not fetch the address", async () => {
    const fetcher = vi.fn(async () => null);
    const result = await fetchHomeFoldersFile("http://10.0.0.1/h.json", scope, { fetcher });
    expect(result.ok === false && result.reason).toMatch(/isn't one this server may fetch/);
  });
});

describe("addresses", () => {
  it("takes web addresses only, and logs no more than host and file", () => {
    expect(normalizeHomeFoldersUrl("ftp://x/y")).toBeNull();
    expect(normalizeHomeFoldersUrl(" https://x.example/a.json#frag ")).toBe("https://x.example/a.json");
    expect(homeFoldersUrlForLog("https://x.example/secret-token/h.json")).toBe("https://x.example/…/h.json");
  });
});
