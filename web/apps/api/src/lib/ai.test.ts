import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { FastifyBaseLogger } from "fastify";
import { first } from "./test-fixtures/present.js";

// The AI provider is the one outbound target a user configures freely: any URL,
// any headers. That is what makes it the SSRF surface, and the request builder
// is where the hardening lives — the pre-flight re-resolution, `redirect: "error"`
// so an allowed host cannot bounce the Authorization header somewhere internal,
// and an error that does not echo the upstream body back to the caller. The
// route tests exercise the endpoints; none of them reach this.

const prismaMock = {
  profile: { findUnique: vi.fn(), findFirst: vi.fn() },
  watchEvent: { findMany: vi.fn() },
  metadata: { findMany: vi.fn() },
  rating: { findMany: vi.fn() },
  kV: { findUnique: vi.fn(), findMany: vi.fn(), upsert: vi.fn() },
};
vi.mock("./prisma.js", () => ({ prisma: prismaMock }));

const readSecretKv = vi.fn();
vi.mock("./secret-store.js", () => ({ readSecretKv: (key: string) => readSecretKv(key) }));

const resolveAiProviderUrl = vi.fn();
vi.mock("./ssrf.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./ssrf.js")>()),
  resolveAiProviderUrl: (url: string, _resolveHost: unknown, scope: unknown) => resolveAiProviderUrl(url, scope),
  // The pinned fetch, as these tests can see it: the global fetch with
  // redirects refused, and nothing sent when the URL is refused.
  guardedFetch: async (url: string, scope: unknown, init: RequestInit) =>
    (await resolveAiProviderUrl(url, scope)) ? fetch(url, { ...init, redirect: "error" }) : null,
}));

// Every profile is in the account "owner-1", whose provider is the one stored.
const accountOwnerForProfile = vi.fn<(profileId: string) => Promise<string | null>>();
const outboundScopeForOwner = vi.fn();
vi.mock("./integration-owner.js", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./integration-owner.js")>()),
  accountOwnerForProfile: (profileId: string) => accountOwnerForProfile(profileId),
  outboundScopeForOwner: (owner: string) => outboundScopeForOwner(owner),
}));

const search = vi.fn();
vi.mock("./tmdb-client.js", () => ({ getTmdb: async () => ({ search }) }));

vi.mock("./rpdb.js", () => ({
  getRpdbApiKey: async () => null,
  withRpdbPoster: (_id: string, poster: string | null) => poster,
}));

const upsertMetadata = vi.fn();
vi.mock("./metadata.js", () => ({ upsertMetadata: (...args: unknown[]) => upsertMetadata(...args) }));

const {
  AI_CONFIG_KEY,
  MAX_AI_RESPONSE_BYTES,
  cleanAiContent,
  getAiConfig,
  getAiRecommendations,
  isAiConfigured,
  isAiConfiguredForProfile,
  redactAiConfig,
  restoreMaskedUrl,
  refreshDueAiRecommendations,
  shouldRefreshAiRecs,
  shouldRefreshAiRecsForProfile,
} = await import("./ai.js");
const { aiRecsCacheClear, watchedImdbIdsCache } = await import("./cache.js");

const CONFIG = {
  url: "https://llm.example/v1/chat/completions",
  headers: { Authorization: "Bearer sk-secret-value" },
  payload: { model: "gpt-4o-mini", max_tokens: 4096 },
};

// A body that can be read by more than one request a test makes.
const aiResponse = (content: string) => ({
  ok: true,
  status: 200,
  get body() {
    return new Response(JSON.stringify({ choices: [{ message: { content } }] })).body;
  },
});

const ONE_REC = JSON.stringify([{ title: "Heat", year: 1995, type: "movie", reason: "crime, patiently" }]);

const fetchMock = vi.fn();
// Kept separately from the cast so the assertions below can read the calls;
// `as never` at the call site would hide them from the typechecker too.
const loggerMocks = { error: vi.fn(), debug: vi.fn() };
const logger = loggerMocks as unknown as FastifyBaseLogger;

beforeEach(() => {
  vi.clearAllMocks();
  // Real caches rather than mocked ones, so a stale entry cannot make a test
  // pass by answering from a previous one.
  aiRecsCacheClear();
  watchedImdbIdsCache.clear();

  vi.stubGlobal("fetch", fetchMock);
  fetchMock.mockResolvedValue(aiResponse(ONE_REC));

  readSecretKv.mockResolvedValue(JSON.stringify(CONFIG));
  resolveAiProviderUrl.mockResolvedValue(true);
  accountOwnerForProfile.mockResolvedValue("owner-1");
  outboundScopeForOwner.mockResolvedValue({ allowPrivateNetwork: true });

  prismaMock.profile.findUnique.mockResolvedValue({ isKidsProfile: false });
  prismaMock.watchEvent.findMany.mockResolvedValue([]);
  prismaMock.metadata.findMany.mockResolvedValue([]);
  prismaMock.rating.findMany.mockResolvedValue([]);
  prismaMock.kV.findUnique.mockResolvedValue(null);
  prismaMock.kV.upsert.mockResolvedValue({});

  search.mockResolvedValue([
    { imdbId: "tt0113277", name: "Heat", year: 1995, poster: "/heat.jpg", genres: ["Crime"], rating: 8.3 },
  ]);
  upsertMetadata.mockResolvedValue(undefined);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

/** The body the provider was actually POSTed. */
const sentBody = () => JSON.parse(first(fetchMock.mock.calls, "fetchMock call")[1].body as string);
const sentInit = () => first(fetchMock.mock.calls, "fetchMock call")[1] as RequestInit;

describe("getAiConfig", () => {
  it("reads the config through the encrypted store", async () => {
    expect(await getAiConfig("owner-1")).toEqual(CONFIG);
    // The account's own config.
    expect(readSecretKv).toHaveBeenCalledWith(`${AI_CONFIG_KEY}:owner-1`);
  });

  it("is null when nothing is stored", async () => {
    readSecretKv.mockResolvedValue(null);
    expect(await getAiConfig("owner-1")).toBeNull();
  });

  it("is null rather than throwing when the stored blob is not JSON", async () => {
    // What an API_TOKEN rotation leaves behind: the row decrypts to nothing
    // usable. "Not configured" is the right reading; a throw would take down
    // whatever asked.
    readSecretKv.mockResolvedValue("not json");
    expect(await getAiConfig("owner-1")).toBeNull();
  });
});

describe("isAiConfigured", () => {
  it("needs a url, headers and a model", async () => {
    expect(await isAiConfigured("owner-1")).toBe(true);
  });

  it.each([
    ["url", { ...CONFIG, url: "" }],
    ["headers", { ...CONFIG, headers: undefined }],
    ["model", { ...CONFIG, payload: { max_tokens: 4096 } }],
  ])("is false without a %s", async (_field, config) => {
    readSecretKv.mockResolvedValue(JSON.stringify(config));
    expect(await isAiConfigured("owner-1")).toBe(false);
  });
});

describe("redactAiConfig", () => {
  it("masks the Authorization header whatever its casing", () => {
    const redacted = redactAiConfig({ ...CONFIG, headers: { authorization: "Bearer sk-secret-value" } });

    expect(redacted.headers.authorization).toBe("Bearer ****");
    expect(JSON.stringify(redacted)).not.toContain("sk-secret-value");
  });

  it("masks a key under any other header's name, and shows only the ones known not to hold one", () => {
    const redacted = redactAiConfig({
      ...CONFIG,
      headers: { "X-Goog-Api-Key": "g-secret", "x-acme": "secret", "Content-Type": "application/json" },
    });

    expect(redacted.headers).toEqual({ "X-Goog-Api-Key": "****", "x-acme": "****", "Content-Type": "application/json" });
  });

  it("masks a key in the address, and puts it back when the page sends the mask", () => {
    const url = "https://user:pass@ai.example/v1/chat?api-version=2&key=url-secret";
    const redacted = redactAiConfig({ ...CONFIG, url });

    expect(redacted.url).toBe("https://****:****@ai.example/v1/chat?api-version=2&key=****");
    expect(restoreMaskedUrl(redacted.url, { url })).toBe(url);
    // Another path or model on the same server keeps the key; another server never gets it.
    expect(restoreMaskedUrl("https://ai.example/v2?key=****", { url })).toBe("https://ai.example/v2?key=url-secret");
    expect(restoreMaskedUrl("https://evil.example/v1/chat?key=****", { url })).toBeNull();
    expect(restoreMaskedUrl("https://ai.example/v2?token=****", { url })).toBeNull();
    expect(restoreMaskedUrl("https://ai.example/v2?key=****", null)).toBeNull();
  });

  it("leaves an address with nothing to hide exactly as it was typed", () => {
    const url = "http://ollama.local:11434/v1/chat/completions";

    expect(redactAiConfig({ ...CONFIG, url }).url).toBe(url);
    expect(restoreMaskedUrl(url, null)).toBe(url);
  });

  it("reports the clamped max_tokens, not the stale saved one", () => {
    const redacted = redactAiConfig({ ...CONFIG, payload: { model: "m", max_tokens: 1024 } });

    expect(redacted.payload.max_tokens).toBe(2048);
  });
});

describe("what one request can cost", () => {
  it("makes one provider call for requests that miss together, whatever they ask for", async () => {
    const results = await Promise.all([1, 2, 7, 20].map((limit) => getAiRecommendations("movie", limit, "profile-1", logger)));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(results.every((result) => result !== null)).toBe(true);

    await getAiRecommendations("movie", 13, "profile-1", logger);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

describe("the outbound request", () => {
  it("carries the configured headers alongside a JSON content type", async () => {
    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(fetchMock).toHaveBeenCalledWith(CONFIG.url, expect.anything());
    expect(sentInit().headers).toEqual({
      "Content-Type": "application/json",
      Authorization: "Bearer sk-secret-value",
    });
  });

  it("refuses to follow a redirect", async () => {
    // An allowed host must not be able to bounce the request — Authorization
    // header and all — at an address the SSRF check would have rejected.
    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(sentInit().redirect).toBe("error");
  });

  it("is abortable, so a provider that never answers does not hold the request", async () => {
    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(sentInit().signal).toBeInstanceOf(AbortSignal);
  });

  it("keeps the 60 s bound while the answer's body is read, not only its headers", async () => {
    vi.useFakeTimers();
    try {
      // Headers arrive at once; the body never does, until the signal gives up on it.
      fetchMock.mockImplementation(async (_url: string, init: RequestInit) => ({
        ok: true,
        status: 200,
        body: new ReadableStream({
          start: (controller) =>
            init.signal!.addEventListener("abort", () => controller.error(new Error("aborted"))),
        }),
      }));
      const pending = getAiRecommendations("movie", 1, "profile-1", logger);
      await vi.advanceTimersByTimeAsync(60_000);

      expect(await pending).toBeNull();
      expect(first(loggerMocks.error.mock.calls, "loggerMocks.error call")[0]).toMatchObject({ message: "aborted" });
    } finally {
      vi.useRealTimers();
    }
  });

  it("asks for a non-streaming completion carrying the prompt", async () => {
    await getAiRecommendations("movie", 1, "profile-1", logger);

    const body = sentBody();
    expect(body).toMatchObject({ model: "gpt-4o-mini", stream: false });
    expect(body.messages).toHaveLength(1);
    expect(body.messages[0].role).toBe("user");
  });

  it("re-resolves the URL before every call, not once at save time", async () => {
    // A hostname's DNS records can change between being saved and being used.
    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(resolveAiProviderUrl).toHaveBeenCalledWith(CONFIG.url, { allowPrivateNetwork: true });
  });

  it("holds another account's provider to public addresses", async () => {
    outboundScopeForOwner.mockResolvedValue({ allowPrivateNetwork: false });

    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(outboundScopeForOwner).toHaveBeenCalledWith("owner-1");
    expect(resolveAiProviderUrl).toHaveBeenCalledWith(CONFIG.url, { allowPrivateNetwork: false });
  });

  it("uses nobody's provider for a profile that no longer exists", async () => {
    accountOwnerForProfile.mockResolvedValue(null);

    expect(await getAiRecommendations("movie", 1, "gone", logger)).toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("sends nothing for a kids profile, and refreshes nothing", async () => {
    expect(await isAiConfiguredForProfile("profile-1")).toBe(true);
    expect(await shouldRefreshAiRecsForProfile("profile-1")).toBe(true);

    prismaMock.profile.findUnique.mockResolvedValue({ isKidsProfile: true });

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(await isAiConfiguredForProfile("profile-1")).toBe(false);
    expect(await shouldRefreshAiRecsForProfile("profile-1")).toBe(false);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("sends nothing when the profile becomes a kids profile while its taste is being read", async () => {
    prismaMock.profile.findUnique.mockResolvedValueOnce({ isKidsProfile: false }).mockResolvedValue({ isKidsProfile: true });

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(loggerMocks.error).not.toHaveBeenCalled();
  });

  it("doesn't show picks cached before the profile became a kids profile", async () => {
    expect((await getAiRecommendations("movie", 1, "profile-1", logger))?.metas).toHaveLength(1);
    prismaMock.profile.findUnique.mockResolvedValue({ isKidsProfile: true });
    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
  });

  it("sends nothing at all when the URL resolves to a blocked target", async () => {
    resolveAiProviderUrl.mockResolvedValue(false);

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("does not echo the provider's response body on an error status", async () => {
    // Reflecting it would turn this into an SSRF probe that reads internal
    // responses back to whoever asked for recommendations.
    fetchMock.mockResolvedValue({
      ok: false,
      status: 403,
      json: async () => ({ secret: "internal-service-response" }),
      text: async () => "internal-service-response",
    });

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(JSON.stringify(loggerMocks.error.mock.calls)).not.toContain("internal-service-response");
    expect(first(loggerMocks.error.mock.calls, "loggerMocks.error call")[0]).toMatchObject({ message: "AI provider error (403)" });
  });
});

describe("the max_tokens floor", () => {
  it("raises a saved value low enough to truncate the response", async () => {
    readSecretKv.mockResolvedValue(JSON.stringify({ ...CONFIG, payload: { model: "m", max_tokens: 512 } }));

    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(sentBody().max_tokens).toBeGreaterThanOrEqual(2048);
  });

  it("scales with how many recommendations were asked for", async () => {
    await getAiRecommendations("movie", 50, "profile-1", logger);

    // 400 base + 150 for each of the 40 picks one call makes at most.
    expect(sentBody().max_tokens).toBe(6400);
  });

  it("keeps a configured value that is already higher", async () => {
    readSecretKv.mockResolvedValue(JSON.stringify({ ...CONFIG, payload: { model: "m", max_tokens: 32000 } }));

    await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(sentBody().max_tokens).toBe(32000);
  });
});

describe("reading the provider's answer", () => {
  const recommends = async () => {
    const result = await getAiRecommendations("movie", 1, "profile-1", logger);
    return result?.metas.map((meta) => meta.name) ?? null;
  };

  it("takes a bare JSON array", async () => {
    expect(await recommends()).toEqual(["Heat"]);
  });

  it("takes an array fenced in a markdown code block", async () => {
    fetchMock.mockResolvedValue(aiResponse("```json\n" + ONE_REC + "\n```"));
    expect(await recommends()).toEqual(["Heat"]);
  });

  it("strips a reasoning model's <think> block", async () => {
    fetchMock.mockResolvedValue(aiResponse(`<think>Let me consider...</think>${ONE_REC}`));
    expect(await recommends()).toEqual(["Heat"]);
  });

  it("takes an array with commentary after it", async () => {
    // Bracket-matching rather than a greedy regex, which would overshoot to the
    // "]" in the trailing text.
    fetchMock.mockResolvedValue(aiResponse(`${ONE_REC}\n\nHope that helps [let me know]!`));
    expect(await recommends()).toEqual(["Heat"]);
  });

  it("gives up on a response with no array in it", async () => {
    fetchMock.mockResolvedValue(aiResponse("I'm afraid I can't do that."));

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
  });

  it("says a truncated reasoning block needs more headroom, not better parsing", async () => {
    fetchMock.mockResolvedValue(aiResponse("<think>Considering the user's taste in crime"));

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(first(loggerMocks.error.mock.calls, "loggerMocks.error call")[0]).toMatchObject({ message: expect.stringMatching(/max_tokens/) });
  });
});

describe("an answer made to exhaust the server", () => {
  it("stops reading an answer past the size limit", async () => {
    fetchMock.mockResolvedValue(aiResponse(`${ONE_REC}${" ".repeat(MAX_AI_RESPONSE_BYTES)}`));

    expect(await getAiRecommendations("movie", 1, "profile-1", logger)).toBeNull();
    expect(first(loggerMocks.error.mock.calls, "loggerMocks.error call")[0]).toMatchObject({ name: "Error", message: expect.stringMatching(/larger than/) });
  });

  it.each([
    ["<think>a</think>one<THINK>b</THINK>two", "onetwo"],
    ["<think>a<think>b</think>c", "c"],
    ["</think>a", "</think>a"],
    ["a<think>cut off", "a<think>cut off"],
    ["```json\n[]\n```\n", "[]"],
    ["```\n[]```", "[]"],
  ])("cleans %j to %j", (raw, expected) => {
    expect(cleanAiContent(raw)).toBe(expected);
  });

  // Regexes over either of these take many seconds, for every account at once.
  it("cleans a megabyte of unclosed tags or spaces without holding the event loop", () => {
    const started = performance.now();
    cleanAiContent("<think>".repeat(MAX_AI_RESPONSE_BYTES / 7));
    cleanAiContent(`a${" ".repeat(MAX_AI_RESPONSE_BYTES)}x`);
    expect(performance.now() - started).toBeLessThan(1_000);
  });
});

describe("excluding what has already been watched", () => {
  it("drops a recommendation for a title in the watch history", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { imdbId: "tt0113277", type: "movie", seriesImdbId: null },
    ]);

    const result = await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(result?.metas).toEqual([]);
  });

  it("keeps one that is not", async () => {
    prismaMock.watchEvent.findMany.mockResolvedValue([
      { imdbId: "tt0111161", type: "movie", seriesImdbId: null },
    ]);

    const result = await getAiRecommendations("movie", 1, "profile-1", logger);

    expect(result?.metas.map((meta) => meta.id)).toEqual(["tt0113277"]);
  });
});

describe("shouldRefreshAiRecs", () => {
  it("is false when no provider is configured", async () => {
    readSecretKv.mockResolvedValue(null);

    expect(await shouldRefreshAiRecs("owner-1")).toBe(false);
    expect(prismaMock.kV.findUnique).not.toHaveBeenCalled();
  });

  it("is true when nothing has been generated yet", async () => {
    expect(await shouldRefreshAiRecs("owner-1")).toBe(true);
  });

  it("is false a day after the last generation", async () => {
    const yesterday = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();
    prismaMock.kV.findUnique.mockResolvedValue({ value: yesterday });

    expect(await shouldRefreshAiRecs("owner-1")).toBe(false);
  });

  it("is true a week after the last generation", async () => {
    const lastWeek = new Date(Date.now() - 8 * 24 * 60 * 60 * 1000).toISOString();
    prismaMock.kV.findUnique.mockResolvedValue({ value: lastWeek });

    expect(await shouldRefreshAiRecs("owner-1")).toBe(true);
  });

  it("is true when the stored timestamp is unreadable", async () => {
    prismaMock.kV.findUnique.mockResolvedValue({ value: "whenever" });

    expect(await shouldRefreshAiRecs("owner-1")).toBe(true);
  });
});

describe("refreshDueAiRecommendations", () => {
  const daysAgo = (days: number) => ({ value: new Date(Date.now() - days * 24 * 60 * 60 * 1000).toISOString() });

  beforeEach(() => {
    prismaMock.kV.findMany.mockResolvedValue([{ key: `${AI_CONFIG_KEY}:owner-1` }]);
    prismaMock.profile.findFirst.mockResolvedValue({ id: "profile-1" });
  });

  it("sends nothing, and keeps the picks, until a week has passed", async () => {
    await getAiRecommendations("movie", 20, "profile-1", logger);
    fetchMock.mockClear();
    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(1));

    await refreshDueAiRecommendations();
    await getAiRecommendations("movie", 20, "profile-1", logger);

    expect(fetchMock).not.toHaveBeenCalled();
  });

  it("makes the first profile's film and show picks again once a week", async () => {
    await getAiRecommendations("movie", 20, "profile-1", logger);
    fetchMock.mockClear();
    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(8));

    await refreshDueAiRecommendations();

    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it("tries only the list that failed again the next day, though the other one moved the clock", async () => {
    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(8));
    fetchMock.mockImplementation(async (_url: string, init: RequestInit) => {
      if ((init.body as string).includes("TV series")) throw new Error("provider down");
      return aiResponse(ONE_REC);
    });
    await refreshDueAiRecommendations();
    expect(fetchMock).toHaveBeenCalledTimes(2);

    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(1));
    fetchMock.mockReset().mockResolvedValue(aiResponse(ONE_REC));
    await refreshDueAiRecommendations();
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(sentBody().messages[0].content).toContain("TV series");

    await refreshDueAiRecommendations();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it("still tries the failed list after a profile lookup fails", async () => {
    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(8));
    fetchMock.mockImplementation(async (_url: string, init: RequestInit) => {
      if ((init.body as string).includes("TV series")) throw new Error("provider down");
      return aiResponse(ONE_REC);
    });
    await refreshDueAiRecommendations();

    prismaMock.kV.findUnique.mockResolvedValue(daysAgo(1));
    fetchMock.mockReset().mockResolvedValue(aiResponse(ONE_REC));
    prismaMock.profile.findFirst.mockRejectedValueOnce(new Error("database down"));
    await expect(refreshDueAiRecommendations()).rejects.toThrow("database down");
    expect(fetchMock).not.toHaveBeenCalled();

    await refreshDueAiRecommendations();
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(sentBody().messages[0].content).toContain("TV series");
  });

  it("sends nothing when the first profile is a kids profile", async () => {
    prismaMock.profile.findUnique.mockResolvedValue({ isKidsProfile: true });

    await refreshDueAiRecommendations();

    expect(fetchMock).not.toHaveBeenCalled();
  });
});
