#!/bin/sh
set -e

# VITE_API_BASE / VITE_ADDON_BASE default to what FETCH_PUBLIC_URL implies.
# Explicit values still win; see scripts/public-url-env.mjs.
eval "$(node /app/scripts/public-url-env.mjs)"

API_BASE_JSON=$(VITE_API_BASE="${VITE_API_BASE:-}" node -e 'console.log(JSON.stringify(process.env.VITE_API_BASE))')
ADDON_BASE_JSON=$(VITE_ADDON_BASE="${VITE_ADDON_BASE:-}" node -e 'console.log(JSON.stringify(process.env.VITE_ADDON_BASE))')
SENTRY_DSN_JSON=$(SENTRY_DSN="${SENTRY_DSN:-}" node -e 'console.log(JSON.stringify(process.env.SENTRY_DSN))')
INVITE_EMAIL_JSON=$(FETCH_INVITE_EMAIL="${FETCH_INVITE_EMAIL:-}" node -e 'console.log(JSON.stringify(process.env.FETCH_INVITE_EMAIL.trim()))')
{
  printf 'window.__FETCH_API_BASE__ = %s;\n' "$API_BASE_JSON"
  printf 'window.__FETCH_ADDON_BASE__ = %s;\n' "$ADDON_BASE_JSON"
  printf 'window.__FETCH_SENTRY_DSN__ = %s;\n' "$SENTRY_DSN_JSON"
  printf 'window.__FETCH_INVITE_EMAIL__ = %s;\n' "$INVITE_EMAIL_JSON"
} > /app/dist/config.js

# Lets the TV and desktop apps find the API from the address people open the
# website at: they read this, then check the API's /health. It holds only the
# API base, which config.js already gives every browser that opens the site.
printf '{"service":"web","api":%s}\n' "$API_BASE_JSON" > /app/dist/fetch-server.json

# The share card's image wants an absolute URL. Rewritten on every start, so a
# changed FETCH_PUBLIC_URL replaces the last one rather than piling up.
if [ -n "${FETCH_PUBLIC_URL:-}" ]; then
  OG_BASE=$(printf '%s' "$FETCH_PUBLIC_URL" | sed 's:/*$::; s:[&|]:\\&:g')
  sed -i -E "s|content=\"[^\"]*/og\.png\"|content=\"${OG_BASE}/og.png\"|g" /app/dist/index.html
fi

# The CSP's connect-src names the API/addon/Sentry origins this container was
# configured with, so it is rendered here for the same reason config.js is —
# those values only exist at container start. scripts/server.mjs reads it.
node /app/scripts/render-serve-json.mjs /app/serve.template.json /app/serve.json /app/dist/index.html

exec "$@"
