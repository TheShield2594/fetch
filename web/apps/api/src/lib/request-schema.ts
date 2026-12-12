/**
 * The declarative half of request validation.
 *
 * Fastify compiles a JSON Schema attached to a route into a validator that runs
 * before the handler, which is strictly better than the `typeof` ladders these
 * routes grew one at a time: the rules are visible in one block instead of
 * spread over sixty lines, and a field cannot be checked on one route and
 * forgotten on its sibling. Nothing here changes what a caller sees on success.
 *
 * Two things make it safe to adopt route by route rather than all at once:
 *
 *   - `schemaErrorFormatter` phrases a failure the way the hand-written checks
 *     already do ("imdbId is required", "type must be one of: movie, episode"),
 *     so a converted route's 400s read like an unconverted one's.
 *   - `validationErrorBody` re-shapes the thrown error into `{ error }`, which
 *     is the shape every route answers with and the only one the web client
 *     knows how to read. Without it a schema failure would arrive as Fastify's
 *     `{ statusCode, error, message }` and surface in the UI as "Bad Request"
 *     with the useful half dropped.
 *
 * Both are wired once — in `index.ts` for the real server, and in the route
 * test fixture — so a route only has to declare its schema.
 */

import type {
  FastifyError,
  FastifyInstance,
  FastifyRequest,
  FastifySchemaValidationError,
  FastifyServerOptions,
} from "fastify";

/**
 * Fastify's ajv coerces by default — `{"name": 42}` would arrive as `"42"` —
 * which is right for a query string, where everything is a string to begin
 * with, and wrong for a JSON body, where the caller already chose a type. The
 * hand-written checks all reject a number where a string belongs, so coercion
 * would make a converted route quietly more permissive than its neighbours.
 *
 * The cost is that a `querystring` schema has to declare its fields as strings
 * and parse them itself, which is what the routes here already do by hand.
 */
export const requestSchemaOptions: Pick<FastifyServerOptions, "ajv"> = {
  ajv: { customOptions: { coerceTypes: false } },
};

/**
 * Requires at least one non-whitespace character. `minLength: 1` accepts
 * `"   "`, which every hand-written check in these routes rejects by trimming
 * first, so a schema that only bounds the length is more permissive than the
 * code it replaces.
 */
export const NON_BLANK = "\\S";

/**
 * A version 4 UUID, the ids Prisma gives every row. The same rule as
 * `UUID_V4_PATTERN` from @fetch/shared, spelled without the `i` flag a JSON
 * Schema pattern can't carry. A failure reads "<field> must be a valid UUID",
 * as the hand-written checks say.
 */
export const UUID_PATTERN =
  "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$";
export const uuidSchema = { type: "string", pattern: UUID_PATTERN } as const;

/** Bounds shared by the fields that show up in more than one payload. */
export const MAX_IMDB_ID_LENGTH = 32;
export const MAX_TITLE_LENGTH = 300;
export const MAX_URL_LENGTH = 2_048;

/**
 * A runtime in minutes. Generous enough for the longest film anyone has sat
 * through, and finite so `new Date(Date.now() + runtime * 60_000)` cannot be
 * handed a number that makes an Invalid Date.
 */
export const MAX_RUNTIME_MINUTES = 24 * 60;

/**
 * Optional fields are declared nullable because the web client sends `null` for
 * "no value" in several payloads, and a schema that only allows the type would
 * reject what has always been accepted.
 */
export const nullable = (schema: Record<string, unknown>, type: string | string[]) => ({
  ...schema,
  type: Array.isArray(type) ? [...type, "null"] : [type, "null"],
});

// ─── Error phrasing ───

/** `/season` → `season`, `/lists/0/name` → `lists.0.name`, `` → the fallback. */
const fieldName = (instancePath: string, fallback: string): string =>
  instancePath ? instancePath.replace(/^\//, "").replace(/\//g, ".") : fallback;

const articleFor = (type: string): string => (/^[aeiou]/i.test(type) ? "an" : "a");

/**
 * Turns the first validation failure into one sentence in the same voice as the
 * hand-written checks. Only the first: Fastify's ajv stops at it by default,
 * and a caller fixing one field at a time is no worse off than they were.
 */
export const schemaErrorFormatter = (
  errors: FastifySchemaValidationError[],
  dataVar: string
): Error => {
  const error = errors[0];
  if (!error) return new Error(`${dataVar} is invalid`);

  const params = error.params;
  const field = fieldName(error.instancePath, dataVar);

  switch (error.keyword) {
    case "required":
      return new Error(`${String(params.missingProperty)} is required`);
    case "enum": {
      const allowed = Array.isArray(params.allowedValues) ? params.allowedValues : [];
      return new Error(`${field} must be one of: ${allowed.join(", ")}`);
    }
    case "type": {
      // Nothing is coerced, so a query value is a string, or an array when the
      // field was given more than once: that is the only way to get it wrong.
      if (dataVar === "querystring" && error.instancePath) {
        return new Error(`${field} must be given at most once`);
      }
      // A nullable field's type is a list; naming every member of it reads
      // worse than naming the one that matters.
      const type = String(params.type).split(",").filter((t) => t !== "null")[0] ?? String(params.type);
      return new Error(`${field} must be ${articleFor(type)} ${type}`);
    }
    case "minLength":
      return Number(params.limit) <= 1
        ? new Error(`${field} must not be empty`)
        : new Error(`${field} must be at least ${String(params.limit)} characters`);
    case "maxLength":
      return new Error(`${field} must be at most ${String(params.limit)} characters`);
    case "minimum":
    case "exclusiveMinimum":
      return new Error(`${field} must be at least ${String(params.limit)}`);
    case "maximum":
    case "exclusiveMaximum":
      return new Error(`${field} must be at most ${String(params.limit)}`);
    case "pattern":
      if (params.pattern === NON_BLANK) return new Error(`${field} must not be empty`);
      if (params.pattern === UUID_PATTERN) return new Error(`${field} must be a valid UUID`);
      return new Error(`${field} is not in the expected format`);
    default:
      return new Error(`${field} ${error.message ?? "is invalid"}`);
  }
};

/** True for the error Fastify throws when a request failed its schema. */
export const isSchemaValidationError = (error: unknown): error is FastifyError =>
  Array.isArray((error as FastifyError | undefined)?.validation);

/**
 * Installs the formatter. The `{ error }` re-shaping lives in each instance's
 * error handler, because Fastify allows only one of those and `index.ts`
 * already has one doing other work.
 */
export const registerRequestSchemas = (app: FastifyInstance): void => {
  app.setSchemaErrorFormatter(schemaErrorFormatter);
};

// ─── Plain string inputs ───

/**
 * Params that are any string, checked (or not) by the handler. For a route
 * whose malformed id answers 404 on purpose, so a link says nothing about
 * what exists, a UUID schema's 400 would be the wrong answer: this declares
 * the params without refusing more than the handler does.
 */
export const stringParams = (...names: string[]) => ({
  type: "object",
  required: names,
  properties: Object.fromEntries(names.map((name) => [name, { type: "string" }])),
});

/**
 * Optional query fields, each a single string the handler parses. A repeated
 * field (`?days=1&days=2`) arrives as an array and is refused, where a hand
 * parse would have read it some unpredictable way.
 */
export const stringQuery = (...names: string[]) => ({
  type: "object",
  properties: Object.fromEntries(names.map((name) => [name, { type: "string" }])),
});

// ─── Optional bodies ───

/**
 * Runs before validation and stands an empty object in for a missing body, so
 * a bodyless POST gets past a body schema as it got past `request.body ?? {}`.
 * Without it the schema refuses the request with "body must be an object".
 */
const emptyBodyAsObject = async (request: FastifyRequest): Promise<void> => {
  request.body ??= {};
};

/**
 * Route options for a body that may be left out, as the web app does for a
 * POST with nothing to say (`{ method: "POST" }`). The route's other schemas
 * go in `schema`; spread the result into its options:
 * `{ ...optionalBody(body, { params }), config: … }`.
 */
export const optionalBody = (body: Record<string, unknown>, schema: Record<string, unknown> = {}) => ({
  preValidation: emptyBodyAsObject,
  schema: { ...schema, body },
});

// ─── Fields the handler parses ───

/**
 * An object whose named fields may hold anything. For a route whose checks
 * are parsers with answers of their own, or one that takes a bad value on
 * purpose (a callback that answers a browser with a page, a time zone that
 * falls back to UTC): it declares what the route reads without refusing
 * anything the handler would have taken. As a querystring it refuses nothing;
 * as a body, only one that isn't an object.
 */
export const parsedFields = (...names: string[]) => ({
  type: "object",
  properties: Object.fromEntries(names.map((name) => [name, {}])),
});
