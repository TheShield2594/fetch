import { useCallback, useState } from "react";
import { AlertCircle, Check } from "lucide-react";
import { api } from "../../api";
import { useResource } from "../../hooks/useResource";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { useAccount } from "../../hooks/useAccount";
import { userMessage } from "../../utils/userMessage";
import { DotSpinner } from "../DotSpinner";
import { SectionError } from "../SectionError";
import { SelectField } from "../SelectField";
import { StatusBadge } from "./StatusBadge";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { ConfirmReview } from "../ConfirmReview";

const DEFAULT_URL = "https://api.openai.com/v1/images/generations";
const DEFAULT_MODEL = "gpt-image-1-mini";
const DEFAULT_QUALITY = "low";
/** What the API sends back in place of a saved key, and reads as "keep it". */
const SAVED_KEY_AUTHORIZATION = "Bearer ****";

const QUALITIES = [
  { value: "low", label: "Low (cheapest)" },
  { value: "medium", label: "Medium" },
  { value: "high", label: "High" },
  { value: "", label: "The provider's default" },
] as const;

const originOf = (url: string): string | null => {
  try {
    return new URL(url.trim()).origin;
  } catch {
    return null;
  }
};

type Form = { url: string; model: string; quality: string };
const EMPTY: Form = { url: DEFAULT_URL, model: DEFAULT_MODEL, quality: DEFAULT_QUALITY };

const field = "w-full rounded-xl border px-4 py-2.5 text-sm field-control border-line-field text-ink bg-page-1";
const label = "mb-1 block text-xs font-medium text-ink-dim";

/**
 * The account's image-generation provider (#1647): what "Generate a cover with AI" on
 * a Home folder uses. OpenAI's images/generations request, which many
 * services and self-hosted image servers also take. Every image is billed to
 * the account, so the page says how many a request makes and the daily cap.
 */
export function ImageGenerationSettings() {
  const { isAdmin } = useAccount();
  const [configured, setConfigured] = useState(false);
  const [form, setForm] = useState<Form>(EMPTY);
  const [stored, setStored] = useState<Form>(EMPTY);
  const [apiKey, setApiKey] = useState("");
  const [savedKeyUrl, setSavedKeyUrl] = useState<string | null>(null);
  const [limits, setLimits] = useState({ imagesPerRequest: 2, dailyLimit: 20 });
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  const [removing, setRemoving] = useState(false);
  const [confirmingRemove, setConfirmingRemove] = useState(false);
  // The server only sends a saved key to the address it was saved for.
  const keySaved = savedKeyUrl !== null && originOf(form.url) !== null && originOf(form.url) === originOf(savedKeyUrl);

  const load = useCallback(async (signal: AbortSignal) => {
    const res = await api.getImageConfig();
    if (signal.aborted) return true;
    setConfigured(res.configured);
    setLimits({ imagesPerRequest: res.imagesPerRequest, dailyLimit: res.dailyLimit });
    if (res.config) {
      const cfg = res.config as { url?: string; headers?: Record<string, string>; payload?: { model?: string; quality?: unknown } };
      const loaded = {
        url: cfg.url ?? "",
        model: cfg.payload?.model ?? "",
        quality: typeof cfg.payload?.quality === "string" ? cfg.payload.quality : "",
      };
      setForm(loaded);
      setStored(loaded);
      const hasKey = Object.keys(cfg.headers ?? {}).some((name) => name.toLowerCase() === "authorization");
      setSavedKeyUrl(hasKey ? loaded.url : null);
    }
    return true;
  }, []);
  const resource = useResource(load, "Failed to load the image-generation provider");

  const edit = (patch: Partial<Form>) => {
    setForm((prev) => ({ ...prev, ...patch }));
    setSaved(false);
  };

  const handleSave = async () => {
    const url = form.url.trim();
    if (!originOf(url)) return setFieldError("Enter the provider's full address, starting https://");
    if (!form.model.trim()) return setFieldError("Enter the model to use");
    setFieldError(null);
    const headers: Record<string, string> = {};
    if (apiKey.trim()) headers.Authorization = `Bearer ${apiKey.trim()}`;
    else if (keySaved) headers.Authorization = SAVED_KEY_AUTHORIZATION;
    const payload: Record<string, unknown> = { model: form.model.trim() };
    if (form.quality) payload.quality = form.quality;
    setSaving(true);
    setError(null);
    try {
      await api.saveImageConfig({ url, headers, payload });
      setConfigured(true);
      setSaved(true);
      setStored(form);
      setSavedKeyUrl(headers.Authorization ? url : null);
      setApiKey("");
    } catch (err) {
      setError(userMessage(err, "Couldn't save the image-generation provider"));
    } finally {
      setSaving(false);
    }
  };

  const handleRemove = async () => {
    setRemoving(true);
    setError(null);
    try {
      await api.deleteImageConfig();
      setConfigured(false);
      setForm(EMPTY);
      setStored(EMPTY);
      setApiKey("");
      setSavedKeyUrl(null);
      setConfirmingRemove(false);
    } catch (err) {
      setError(userMessage(err, "Couldn't remove the image-generation provider"));
    } finally {
      setRemoving(false);
    }
  };

  if (!resource.data && !resource.error) {
    return (
      <div className="flex items-center gap-2 text-sm text-ink-dim">
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }
  if (!resource.data) return <SectionError message={resource.error ?? ""} onRetry={resource.reload} />;

  const dirty = apiKey.trim() !== "" || form.url !== stored.url || form.model !== stored.model || form.quality !== stored.quality;

  return (
    <div className="space-y-4">
      <UnsavedChangesGuard when={dirty} />
      <p className="text-sm leading-relaxed text-ink-dim">
        Makes original cover images for your Home folders, from a folder's name, with “Generate a cover with AI” in the
        folder's Artwork. It needs a service that takes OpenAI's image request (OpenAI's own, and many others). Each
        request makes {limits.imagesPerRequest} images billed to your key, and your account makes at most{" "}
        {limits.dailyLimit} a day. Each image is marked inside the file as made by AI.
        {!isAdmin && " It has to be a public service; only the server's admin can use one on the home network."}
      </p>
      <StatusBadge ok={configured} label={configured ? "Configured" : "Not configured"} />

      <div className="space-y-3">
        <div>
          <label htmlFor="image-url" className={label}>
            Image endpoint URL
          </label>
          <input
            id="image-url"
            type="text"
            value={form.url}
            onChange={(e) => edit({ url: e.target.value })}
            className={field}
            placeholder={DEFAULT_URL}
          />
        </div>
        <div>
          <label htmlFor="image-key" className={label}>
            Image API key
          </label>
          <input
            id="image-key"
            type="password"
            autoComplete="off"
            data-1p-ignore
            data-lpignore="true"
            data-bwignore
            spellCheck={false}
            value={apiKey}
            disabled={saving}
            onChange={(e) => {
              setApiKey(e.target.value);
              setSaved(false);
            }}
            className={`${field} font-mono`}
            placeholder={keySaved ? "Saved. Paste a new key to replace it" : "sk-…"}
          />
        </div>
        <div className="flex flex-wrap gap-3">
          <div className="min-w-40 flex-1">
            <label htmlFor="image-model" className={label}>
              Image model
            </label>
            <input id="image-model" type="text" value={form.model} onChange={(e) => edit({ model: e.target.value })} className={field} />
          </div>
          <div className="min-w-40 flex-1">
            <label htmlFor="image-quality" className={label}>
              Quality
            </label>
            <SelectField
              id="image-quality"
              value={form.quality}
              onChange={(e) => edit({ quality: e.target.value })}
              className="w-full rounded-xl px-4 py-2.5 text-sm"
              wrapperClassName="w-full"
              chevronSize={16}
            >
              {QUALITIES.map((q) => (
                <option key={q.value} value={q.value}>
                  {q.label}
                </option>
              ))}
            </SelectField>
          </div>
        </div>
        <p className="text-xs text-ink-mute">
          Covers are made at the smallest size the model takes and kept on this server, so the provider's links never
          expire on your TV. Pick “The provider's default” for a model that takes no quality setting.
        </p>
      </div>

      {fieldError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {fieldError}
        </p>
      )}

      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={() => void handleSave()} disabled={saving} className="btn-primary">
          {saved ? (
            <>
              <Check size={14} /> Saved
            </>
          ) : saving ? (
            <>
              <DotSpinner size={14} /> Saving…
            </>
          ) : (
            "Save image provider"
          )}
        </button>
        {configured && (
          <button
            type="button"
            onClick={() => setConfirmingRemove(true)}
            disabled={removing || confirmingRemove}
            className="inline-flex items-center gap-2 rounded-xl border border-danger/30 bg-danger/10 px-4 py-2 text-sm font-semibold text-danger transition-[color,background-color,box-shadow,opacity] duration-base hover:bg-danger/15 disabled:cursor-not-allowed disabled:opacity-40"
          >
            Remove
          </button>
        )}
      </div>
      {configured && confirmingRemove && (
        <ConfirmReview
          label="Remove the image-generation provider?"
          message="Remove the image-generation provider? Generating covers stops, and its address and key are forgotten. Covers already made stay on your folders."
          confirmLabel="Remove"
          onConfirm={() => void handleRemove()}
          onCancel={() => setConfirmingRemove(false)}
          busy={removing}
        />
      )}
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </div>
  );
}
