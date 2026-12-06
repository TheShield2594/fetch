import type { FastifyReply } from "fastify";

// api.md is a public contract: three routes documented in it have no caller left in this
// repository (#1183), but third-party scripts may still call them, so they are marked
// deprecated rather than removed. RFC 8594's `Deprecation` header plus a `Link` with
// rel="deprecation" is the standard way to say so. `Deprecation: true` rather than a date,
// because the promise is "removed in a future major version", not a date anyone can hold
// the project to. The Link deliberately points at api.md on `main` rather than at any
// particular deployment's checkout: the replacements and removal plans live in the repo.
const API_DOCS_URL = "https://github.com/TheShield2594/fetch/blob/main/web/docs/api.md";

// Called at the top of a handler, before any return or reply.send, so the headers land on
// every response that handler can produce: its success payload, its 4xx errors, and the 500
// Fastify's default error handler sends if the handler throws.
export function markDeprecated(reply: FastifyReply, anchor = "deprecated-routes"): void {
  reply
    .header("Deprecation", "true")
    .header("Link", `<${API_DOCS_URL}#${anchor}>; rel="deprecation"`);
}
