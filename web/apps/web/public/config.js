// Overwritten at container startup from the VITE_API_BASE / VITE_ADDON_BASE
// environment variables (see docker-entrypoint.sh). Left blank for local dev
// so the build-time import.meta.env defaults apply instead.
window.__FETCH_API_BASE__ = "";
window.__FETCH_ADDON_BASE__ = "";
// Where the public page's "Request an invite" writes to (FETCH_INVITE_EMAIL).
window.__FETCH_INVITE_EMAIL__ = "";
