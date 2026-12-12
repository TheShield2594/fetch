import { RemoveKeyButton } from "./RemoveKeyButton";
import { userMessage } from "../../utils/userMessage";
import { type FormEvent, useCallback, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { useResource } from "../../hooks/useResource";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { Eye, EyeOff, Check, AlertCircle } from "lucide-react";
import { StatusBadge } from "./StatusBadge";

export function OmdbSettings() {
  const status = useResource(useCallback(() => api.getOmdbStatus(), []), "Failed to load OMDB status");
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
      const result = await api.setOmdbKey(apiKey.trim());
      setChanged(result.configured);
      setSaved(true);
    } catch (err) {
      setSaveError(userMessage(err, "Failed to save OMDB key"));
    } finally {
      setSaving(false);
    }
  };

  const disconnect = async () => {
    await api.removeOmdbKey();
    setChanged(false);
    setApiKey("");
  };

  if (status.loading) {
    return <div className="flex items-center gap-2 text-sm" style={{ color: "var(--text-dim)" }}><DotSpinner size={16} /> Checking OMDB status…</div>;
  }

  return (
    <div className="space-y-4">
      <p className="text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>
        OMDB provides ratings from <strong style={{ color: "var(--text)" }}>IMDb</strong>, <strong style={{ color: "var(--text)" }}>Rotten Tomatoes</strong>, and <strong style={{ color: "var(--text)" }}>Metacritic</strong> for every movie and show in your detail panels.
        Get a free API key at{" "}
        <a href="https://www.omdbapi.com/apikey.aspx" target="_blank" rel="noopener noreferrer" className="text-accent-text underline underline-offset-2 hover:decoration-2">
          omdbapi.com
        </a>.
      </p>

      <div className="flex items-center gap-3">
        <StatusBadge ok={configured} label={configured ? "Active" : "Not configured"} />
      </div>

      {configured ? (
        <div className="flex flex-wrap gap-2">
          <RemoveKeyButton service="OMDb" consequence="IMDb, Rotten Tomatoes and Metacritic scores stop showing on titles." onRemove={disconnect} />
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
              placeholder="Paste your OMDB API key"
              aria-label="OMDB API key"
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
          <button
            type="submit"
            disabled={saving || !apiKey.trim()}
            className={`btn-primary ${saved ? "btn-saved" : ""}`}
          >
            {saved ? <><Check size={16} /> Saved</> : saving ? <><DotSpinner size={16} /> Saving…</> : "Save OMDB key"}
          </button>
        </form>
      )}

      {error && <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>}
    </div>
  );
}
