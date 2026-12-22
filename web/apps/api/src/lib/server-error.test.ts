import { afterEach, describe, expect, it } from "vitest";
import Fastify, { type FastifyInstance } from "fastify";
import { sendUnhandledError } from "./server-error.js";

const PRISMA_TEXT =
  "Invalid `prisma.account.count()` invocation in /app/dist/lib/sessions.js:41:30\nCan't reach database server at `db:5432`";

let app: FastifyInstance;
afterEach(() => app.close());

const answerTo = async (error: unknown) => {
  const lines: string[] = [];
  const seenByOnError: unknown[] = [];
  app = Fastify({ logger: { level: "error", stream: { write: (line: string) => void lines.push(line) } } });
  app.addHook("onError", async (_request, _reply, err) => void seenByOnError.push(err));
  app.setErrorHandler(sendUnhandledError);
  app.get("/", async () => {
    throw error;
  });
  return { response: await app.inject({ url: "/" }), log: lines.join(""), seenByOnError };
};

describe("sendUnhandledError", () => {
  it("keeps the exception's text out of a 500, and in the log under the same id", async () => {
    const error = new Error(PRISMA_TEXT);
    const { response, log, seenByOnError } = await answerTo(error);

    expect(response.statusCode).toBe(500);
    expect(response.body).not.toMatch(/prisma|sessions\.js|db:5432/);
    const body = response.json();
    expect(body).toEqual({
      statusCode: 500,
      error: "Something went wrong on the server. Its log has the details.",
      code: "internal_error",
      requestId: expect.any(String),
    });
    expect(log).toContain("db:5432");
    expect(log).toContain(`"reqId":"${body.requestId}"`);
    expect(seenByOnError).toEqual([error]);
  });

  it("keeps a thrown 5xx's status, but not its text", async () => {
    const { response } = await answerTo(Object.assign(new Error(PRISMA_TEXT), { statusCode: 503 }));
    expect(response.statusCode).toBe(503);
    expect(response.body).not.toContain("db:5432");
  });

  it("sends an error about the request as it is, and logs no failure", async () => {
    const { response, log } = await answerTo(Object.assign(new Error("Body is not valid JSON"), { statusCode: 400 }));
    expect(response.statusCode).toBe(400);
    expect(response.json().message).toBe("Body is not valid JSON");
    expect(log).toBe("");
  });
});
