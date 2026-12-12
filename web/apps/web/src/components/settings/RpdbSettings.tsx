import { RemoveKeyButton } from "./RemoveKeyButton";
import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { useResource } from "../../hooks/useResource";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { Eye, EyeOff, Check, AlertCircle } from "lucide-react";
import { StatusBadge } from "./StatusBadge";

export function RpdbSettings() {
  const status = useResource(useCallback(() => api.getRpdbStatus(), []), "Failed to load RPDB status");
  // Set by a save or a removal here; until then the panel shows what was read.
  const [changed, setChanged] = useState<boolean | null>(null);
  const configured = changed ?? status.data?.configured ?? false;
  const [apiKey, setApiKey] = useState("");
  const [showKey, setShowKey] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  // A save's own error; until one is tried, the panel shows why the status couldn't be read.
  const [saveError, setSaveError] = useState<string | null | undefined>(undefined);
  const error = saveError === undefined ? status.error : saveError;

  const save = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setSaveError(null);
    try {
      const trimmed = apiKey.trim();
      const result = await api.setRpdbKey(trimmed);
      setChanged(result.configured);
      setSaved(true);
    } catch (err) {
      setSaveError(userMessage(err, "Failed to save RPDB key"));
    } finally {
      setSaving(false);
    }
  };

  const disconnect = async () => {
    await api.removeRpdbKey();
    setChanged(false);
    setApiKey("");
  };

  if (status.loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Checking RPDB status…</div>;
  }

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        RPDB (Rating Poster Database) overlays rating badges directly onto poster images.
        When enabled, all posters across the web UI and Stremio will show rating badges on the artwork.
        Get an API key at{" "}
        <a href="https://ratingposterdb.com/api-key/" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
          ratingposterdb.com
        </a>.
      </p>

      <div className="flex items-center gap-3">
        <StatusBadge ok={configured} label={configured ? "Active" : "Not configured"} />
      </div>

      {configured ? (
        <div className="flex flex-wrap gap-2">
          <RemoveKeyButton service="RPDB" consequence="Posters lose their score badges, here and in Stremio." onRemove={disconnect} />
        </div>
      ) : (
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
              placeholder="Paste your RPDB API key"
              aria-label="RPDB API key"
              className="w-full rounded-xl border px-4 py-3 pr-20 text-sm field-control"
              style={{ borderColor: "var(--border-field)", color: "var(--text)", background: "var(--bg-1)" }}
            />
            <button
              type="button"
              onClick={() => setShowKey((p) => !p)}
              className="tap-target absolute right-3 top-1/2 -translate-y-1/2 rounded-lg p-1.5 transition-colors hover:bg-[var(--surface)] hover:text-[var(--text-dim)]"
              style={{ color: "var(--text-mute)" }}
              aria-label={showKey ? "Hide key" : "Show key"}
            >
              {showKey ? <EyeOff size={16} /> : <Eye size={16} />}
            </button>
          </div>
          <button
            type="submit"
            disabled={saving || !apiKey.trim()}
            className={`btn-primary ${saved ? "btn-saved" : ""}`}
          >
            {saved ? <><Check size={16} /> Saved</> : saving ? <><DotSpinner size={16} /> Saving…</> : "Save RPDB key"}
          </button>
        </form>
      )}

      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
    </div>
  );
}
