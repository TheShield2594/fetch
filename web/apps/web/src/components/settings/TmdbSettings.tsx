import { RemoveKeyButton } from "./RemoveKeyButton";
import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api, type TmdbStatus } from "../../api";
import { useResource } from "../../hooks/useResource";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { Eye, EyeOff, Check, AlertCircle } from "lucide-react";
import { StatusBadge } from "./StatusBadge";

// What the panel shows when the status couldn't be read. One object, so the
// effect that reports the status to the setup wizard doesn't run on every render.
const NO_KEY: TmdbStatus = { configured: false, source: null };

const STATUS_LABEL: Record<"db" | "env", string> = {
  db: "Active",
  env: "Active (environment)",
};

export function TmdbSettings({
  onStatus,
  embedded,
}: {
  onStatus?: ((status: TmdbStatus) => void) | undefined;
  /** The setup wizard's step heading already says what TMDB is and where the key comes from; Settings still needs the intro. */
  embedded?: boolean;
} = {}) {
  const read = useResource(useCallback(() => api.getTmdbStatus(), []), "Failed to load TMDB status");
  // Set by a save or a removal here; until then the panel shows what was read.
  const [changed, setChanged] = useState<TmdbStatus | null>(null);
  const status = changed ?? read.data ?? NO_KEY;
  const loading = read.loading;
  const [apiKey, setApiKey] = useState("");
  const [showKey, setShowKey] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  // A save's own error; until one is tried, the panel shows why the status couldn't be read.
  const [saveError, setSaveError] = useState<string | null | undefined>(undefined);
  const error = saveError === undefined ? read.error : saveError;

  // The setup wizard reads whether a key is in place, to know whether going on
  // without one needs saying.
  useEffect(() => {
    if (!loading) onStatus?.(status);
  }, [loading, status, onStatus]);

  const save = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setSaveError(null);
    try {
      setChanged(await api.setTmdbKey(apiKey.trim()));
      setApiKey("");
      setSaved(true);
    } catch (err) {
      setSaveError(userMessage(err, "Failed to save TMDB key"));
    } finally {
      setSaving(false);
    }
  };

  const remove = async () => {
    setSaveError(null);
    setChanged(await api.removeTmdbKey());
  };

  if (loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Checking TMDB status…</div>;
  }

  return (
    <div className="space-y-4">
      {!embedded && (
        <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
          TMDB provides the posters, ratings, cast and episode data for every movie and show in your
          catalog — without a key, searching and metadata refreshes stop working. Get a free API key at{" "}
          <a href="https://www.themoviedb.org/settings/api" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
            themoviedb.org
          </a>.
        </p>
      )}

      <div className="flex items-center gap-3">
        <StatusBadge
          ok={status.configured}
          label={status.source ? STATUS_LABEL[status.source] : "Not configured"}
        />
      </div>

      {status.source === "env" && (
        <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
          This key comes from the <code style={{ color: "var(--text-dim)" }}>TMDB_API_KEY</code>{" "}
          environment variable. Saving a key below overrides it, no restart needed.
        </p>
      )}

      {/* The form stays available once a key is saved: rotating a key by
          removing the old one first would leave the app without metadata in
          between, which for TMDB means a broken catalog rather than a missing
          extra. */}
      <form onSubmit={save} className="space-y-3">
        <div className="relative">
          <input
            type={showKey ? "text" : "password"}
            value={apiKey}
            onChange={(e) => setApiKey(e.target.value)}
            autoComplete="off"
            data-1p-ignore
            data-lpignore="true"
            data-bwignore
            spellCheck={false}
            placeholder={status.configured ? "Paste a new TMDB API key" : "Paste your TMDB API key"}
            aria-label="TMDB API key"
            className="w-full rounded-xl border px-4 py-3 pr-20 text-sm field-control"
            style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
          />
          <button
            type="button"
            onClick={() => setShowKey((p) => !p)}
            className="tap-target absolute right-3 top-1/2 -translate-y-1/2 rounded-lg p-1.5 transition-colors hover:bg-[var(--surface-strong)] hover:text-[var(--text-dim)]"
            style={{ color: "var(--text-mute)" }}
            aria-label={showKey ? "Hide key" : "Show key"}
          >
            {showKey ? <EyeOff size={16} /> : <Eye size={16} />}
          </button>
        </div>
        <div className="flex flex-wrap gap-2">
          <button
            type="submit"
            disabled={saving || !apiKey.trim()}
            className={`btn-primary ${saved ? "btn-saved" : ""}`}
          >
            {saved ? <><Check size={16} /> Saved</> : saving ? <><DotSpinner size={16} /> Saving…</> : status.configured ? "Replace TMDB key" : "Save TMDB key"}
          </button>
          {status.source === "db" && (
            <RemoveKeyButton
              service="TMDB"
              consequence="Search, posters and metadata refreshes stop working for every account on this server."
              onRemove={remove}
            />
          )}
        </div>
      </form>

      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
    </div>
  );
}
