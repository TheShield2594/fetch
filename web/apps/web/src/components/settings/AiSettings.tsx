import { userMessage } from "../../utils/userMessage";
import { useEffect, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { api } from "../../api";
import { useTransientFlag } from "../../hooks/useTransientFlag";
import { Check, AlertCircle, Clock, ChevronDown } from "lucide-react";
import { timeAgo } from "../../utils/timeAgo";
import { StatusBadge } from "./StatusBadge";
import { SelectField } from "../SelectField";
import { useAccount } from "../../hooks/useAccount";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { ConfirmReview } from "../ConfirmReview";

type Provider =
  | "openai"
  | "gemini"
  | "groq"
  | "nvidia"
  | "ollama"
  | "openrouter"
  | "custom";

type ProviderSpec = {
  id: Provider;
  label: string;
  url: string;
  model: string;
  helpUrl: string;
};

// Non-empty by type, because the first entry is the form's initial state and
// what "Remove" resets it to.
const PROVIDERS: [ProviderSpec, ...ProviderSpec[]] = [
  {
    id: "openai",
    label: "OpenAI",
    url: "https://api.openai.com/v1/chat/completions",
    model: "gpt-4o-mini",
    helpUrl: "https://platform.openai.com/api-keys",
  },
  {
    id: "gemini",
    label: "Google Gemini",
    url: "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
    model: "gemini-2.5-flash",
    helpUrl: "https://aistudio.google.com/app/apikey",
  },
  {
    id: "groq",
    label: "Groq",
    url: "https://api.groq.com/openai/v1/chat/completions",
    model: "llama-3.3-70b-versatile",
    helpUrl: "https://console.groq.com/keys",
  },
  {
    id: "nvidia",
    label: "NVIDIA",
    url: "https://integrate.api.nvidia.com/v1/chat/completions",
    model: "nvidia/llama-3.3-nemotron-super-49b-v1",
    helpUrl: "https://build.nvidia.com",
  },
  {
    id: "ollama",
    label: "Ollama (local)",
    url: "http://localhost:11434/v1/chat/completions",
    model: "llama3.2",
    helpUrl: "https://ollama.com/library",
  },
  {
    id: "openrouter",
    label: "OpenRouter",
    url: "https://openrouter.ai/api/v1/chat/completions",
    model: "openai/gpt-4o-mini",
    helpUrl: "https://openrouter.ai/keys",
  },
  { id: "custom", label: "Custom", url: "", model: "", helpUrl: "" },
];

// Mirrors MIN_AI_CONFIG_MAX_TOKENS in apps/api/src/lib/ai.ts — the server
// clamps up to this floor regardless, so keep the input from suggesting a
// lower value will actually be used.
const MIN_MAX_TOKENS = 2048;
const DEFAULT_MAX_TOKENS = 4096;

const PLACEHOLDER_KEY_PATTERNS = [
  /your_key/i,
  /your-api-key/i,
  /xxxx/i,
  /changeme/i,
  /<.*key.*>/i,
];

function isPlaceholderKey(key: string) {
  return PLACEHOLDER_KEY_PATTERNS.some((re) => re.test(key));
}

function detectProvider(url: string): Provider {
  if (url.includes("localhost:11434") || url.includes("127.0.0.1:11434"))
    return "ollama";
  const match = PROVIDERS.find((p) => p.id !== "custom" && url === p.url);
  return match?.id ?? "custom";
}

function originOf(url: string): string | null {
  try {
    return new URL(url.trim()).origin;
  } catch {
    return null;
  }
}

// What the API sends back in place of a saved key, and what it reads as "keep
// the saved key" on save and test (MASKED_AI_AUTHORIZATION in
// apps/api/src/lib/ai.ts). The key itself never comes back to the browser.
const SAVED_KEY_AUTHORIZATION = "Bearer ****";

function buildConfig(
  provider: Provider,
  url: string,
  apiKey: string,
  model: string,
  maxTokens: number,
  keySaved = false,
) {
  const headers: Record<string, string> = {};
  if (apiKey.trim()) headers.Authorization = `Bearer ${apiKey.trim()}`;
  else if (keySaved) headers.Authorization = SAVED_KEY_AUTHORIZATION;
  return {
    url: url.trim(),
    headers,
    payload: { model: model.trim(), max_tokens: maxTokens },
  };
}

type StoredForm = { url: string; model: string; maxTokens: number };

/** What the form shows with nothing configured. */
const EMPTY_FORM: StoredForm = {
  url: PROVIDERS[0].url,
  model: PROVIDERS[0].model,
  maxTokens: DEFAULT_MAX_TOKENS,
};

/**
 * The settings panel for the AI provider integration: endpoint, model and key
 * fields, an advanced raw-JSON editor for the request payload, and Test, Save
 * and Remove actions with their busy and result states.
 */
export function AiSettings() {
  // Only the admin's provider may be on this server's network (the API
  // enforces it), so a local Ollama isn't offered to anyone else.
  const { isAdmin } = useAccount();
  const providers = isAdmin ? PROVIDERS : PROVIDERS.filter((p) => p.id !== "ollama");
  const [loading, setLoading] = useState(true);
  const [configured, setConfigured] = useState(false);
  const [provider, setProvider] = useState<Provider>("openai");
  const [url, setUrl] = useState(PROVIDERS[0].url);
  const [apiKey, setApiKey] = useState("");
  // A key is stored on the server. The field stays empty (it is never sent
  // back); left empty, save and test use the stored key.
  const [savedKey, setSavedKey] = useState(false);
  // Where the saved key belongs. The server only sends it there, so on any
  // other endpoint (a provider switched to, a URL edited) it counts as unsaved
  // and a key has to be pasted.
  const [savedKeyUrl, setSavedKeyUrl] = useState("");
  const keySaved = savedKey && originOf(url) !== null && originOf(url) === originOf(savedKeyUrl);
  const [model, setModel] = useState(PROVIDERS[0].model);
  const [maxTokens, setMaxTokens] = useState(DEFAULT_MAX_TOKENS);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [advancedJson, setAdvancedJson] = useState("");
  const [advancedJsonError, setAdvancedJsonError] = useState<string | null>(
    null,
  );
  const [fieldErrors, setFieldErrors] = useState<{
    url?: string;
    model?: string;
    apiKey?: string;
  }>({});
  const [testStatus, setTestStatus] = useState<"ok" | "error" | null>(null);
  const [testMessage, setTestMessage] = useState<string | null>(null);
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useTransientFlag();
  const [removing, setRemoving] = useState(false);
  const [lastGeneratedAt, setLastGeneratedAt] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  /** The form as stored, to tell an edit from what was loaded. */
  const [stored, setStored] = useState<StoredForm>(EMPTY_FORM);
  /** The JSON the advanced editor opened with (or was last saved as): edits are measured from it. */
  const [advancedBaseline, setAdvancedBaseline] = useState("");

  useEffect(() => {
    void (async () => {
      try {
        const res = await api.getAiConfig();
        setConfigured(res.configured);
        setLastGeneratedAt(res.lastGeneratedAt);
        if (res.config) {
          const cfg = res.config as {
            url?: string;
            headers?: Record<string, string>;
            payload?: { model?: string; max_tokens?: number };
          };
          const detected = detectProvider(cfg.url ?? "");
          setProvider(detected);
          setUrl(cfg.url ?? "");
          const auth = Object.entries(cfg.headers ?? {}).find(
            ([name]) => name.toLowerCase() === "authorization",
          )?.[1];
          setApiKey("");
          setSavedKey(!!auth);
          setSavedKeyUrl(cfg.url ?? "");
          setModel(cfg.payload?.model ?? "");
          setMaxTokens(cfg.payload?.max_tokens ?? DEFAULT_MAX_TOKENS);
          setAdvancedJson(JSON.stringify(res.config, null, 2));
          setStored({
            url: cfg.url ?? "",
            model: cfg.payload?.model ?? "",
            maxTokens: cfg.payload?.max_tokens ?? DEFAULT_MAX_TOKENS,
          });
        }
      } catch (err) {
        setError(
          userMessage(err, "Failed to load AI config"),
        );
      } finally {
        setLoading(false);
      }
    })();
  }, []);

  const handleProviderChange = (next: Provider) => {
    setProvider(next);
    setSaved(false);
    setTestStatus(null);
    if (next !== "custom") {
      const preset = PROVIDERS.find((p) => p.id === next)!;
      setUrl(preset.url);
      setModel(preset.model);
    }
  };

  const validate = (): boolean => {
    const errors: { url?: string; model?: string; apiKey?: string } = {};
    if (!url.trim()) {
      errors.url = "URL is required";
    } else {
      try {
        new URL(url.trim());
      } catch {
        errors.url = "Must be a valid URL";
      }
    }
    if (!model.trim()) errors.model = "Model name is required";
    if (
      provider !== "ollama" &&
      apiKey.trim() &&
      isPlaceholderKey(apiKey.trim())
    ) {
      errors.apiKey = "This looks like a placeholder key, not a real one";
    }
    if (provider !== "ollama" && !apiKey.trim() && !keySaved) {
      errors.apiKey = "API key is required for this provider";
    }
    setFieldErrors(errors);
    return Object.keys(errors).length === 0;
  };

  const getConfig = (): Record<string, unknown> | null => {
    if (showAdvanced) {
      try {
        return JSON.parse(advancedJson) as Record<string, unknown>;
      } catch {
        setAdvancedJsonError("Invalid JSON");
        return null;
      }
    }
    if (!validate()) return null;
    return buildConfig(provider, url, apiKey, model, maxTokens, keySaved);
  };

  const handleTest = async () => {
    const config = getConfig();
    if (!config) return;
    setTesting(true);
    setTestStatus(null);
    setTestMessage(null);
    try {
      const res = await api.testAiConfig(config);
      setTestStatus(res.success ? "ok" : "error");
      setTestMessage(
        res.success
          ? res.response?.trim()
            ? `Connected. Model replied: "${res.response.trim()}"`
            : "Connected."
          : res.error ?? "Test failed",
      );
    } catch (err) {
      setTestStatus("error");
      setTestMessage(userMessage(err, "Test failed"));
    } finally {
      setTesting(false);
    }
  };

  const handleSave = async () => {
    const config = getConfig();
    if (!config) return;
    setSaving(true);
    setError(null);
    try {
      await api.saveAiConfig(config);
      setConfigured(true);
      setSaved(true);
      setStored({ url, model, maxTokens });
      setAdvancedBaseline(advancedJson);
      const headers = (config.headers ?? {}) as Record<string, unknown>;
      if (Object.keys(headers).some((name) => name.toLowerCase() === "authorization")) {
        // Saved: from now on it is the stored key, not one in the field.
        setSavedKey(true);
        setSavedKeyUrl(String(config.url ?? url));
        setApiKey("");
      } else {
        setSavedKey(false);
      }
    } catch (err) {
      setError(userMessage(err, "Failed to save config"));
    } finally {
      setSaving(false);
    }
  };

  // Remove asks first (#1168): the provider, its key and the model all go.
  const [confirmingRemove, setConfirmingRemove] = useState(false);

  const handleRemove = async () => {
    setRemoving(true);
    setError(null);
    try {
      await api.deleteAiConfig();
      setConfigured(false);
      setUrl(PROVIDERS[0].url);
      setApiKey("");
      setSavedKey(false);
      setModel(PROVIDERS[0].model);
      setMaxTokens(DEFAULT_MAX_TOKENS);
      setAdvancedJson("");
      setAdvancedBaseline("");
      setStored(EMPTY_FORM);
      setLastGeneratedAt(null);
      setTestStatus(null);
      setTestMessage(null);
      setConfirmingRemove(false);
    } catch (err) {
      setError(userMessage(err, "Failed to remove config"));
    } finally {
      setRemoving(false);
    }
  };

  if (loading) {
    return (
      <div
        className="flex items-center gap-2 text-sm"
        style={{ color: "var(--text-dim)" }}
      >
        <DotSpinner size={16} /> Loading…
      </div>
    );
  }

  const activePreset = PROVIDERS.find((p) => p.id === provider);
  // A key typed in is always an edit: a stored one is never shown back.
  const dirty =
    apiKey.trim() !== "" ||
    url !== stored.url ||
    model !== stored.model ||
    maxTokens !== stored.maxTokens ||
    (showAdvanced && advancedJson !== advancedBaseline);

  return (
    <div className="space-y-4">
      <UnsavedChangesGuard when={dirty} />
      <p
        className="text-sm leading-relaxed"
        style={{ color: "var(--text-dim)" }}
      >
        Connect an OpenAI-compatible LLM to generate personalised
        recommendations based on your watch history. It is yours: it is used
        for your profiles only, with your own API key.
        {!isAdmin && " It has to be a public service; only the server's admin can use one on the home network."}
      </p>

      <div className="flex items-center gap-3">
        <StatusBadge
          ok={configured}
          label={configured ? "Configured" : "Not configured"}
        />
        {lastGeneratedAt && (
          <span
            className="inline-flex items-center gap-1.5 text-xs"
            style={{ color: "var(--text-dim)" }}
          >
            <Clock size={12} /> Last generated {timeAgo(lastGeneratedAt)}
          </span>
        )}
      </div>

      {!showAdvanced && (
        <div className="space-y-3">
          <div>
            <label
              htmlFor="ai-provider"
              className="mb-1 block text-xs font-medium"
              style={{ color: "var(--text-dim)" }}
            >
              Provider
            </label>
            <SelectField
              id="ai-provider"
              value={provider}
              onChange={(e) => handleProviderChange(e.target.value as Provider)}
              className="w-full rounded-xl px-4 py-2.5 text-sm"
              wrapperClassName="w-full"
              chevronSize={16}
            >
              {providers.map((p) => (
                <option key={p.id} value={p.id}>
                  {p.label}
                </option>
              ))}
            </SelectField>
            {activePreset?.helpUrl && (
              <a
                href={activePreset.helpUrl}
                target="_blank"
                rel="noreferrer"
                className="mt-1 inline-block text-xs text-accent-text underline"
              >
                Where do I find my {activePreset.label} API key?
              </a>
            )}
          </div>

          <div>
            <label
              htmlFor="ai-url"
              className="mb-1 block text-xs font-medium"
              style={{ color: "var(--text-dim)" }}
            >
              Endpoint URL
            </label>
            <input
              id="ai-url"
              type="text"
              value={url}
              onChange={(e) => {
                setUrl(e.target.value);
                setSaved(false);
                setTestStatus(null);
              }}
              className="w-full rounded-xl border px-4 py-2.5 text-sm field-control"
              style={{
                borderColor: "var(--border-field)",
                color: "var(--text)",
                background: "var(--bg-1)",
              }}
              placeholder="https://api.example.com/v1/chat/completions"
              aria-invalid={fieldErrors.url ? true : undefined}
              aria-describedby={fieldErrors.url ? "ai-url-error" : undefined}
            />
            {fieldErrors.url && (
              <p id="ai-url-error" role="alert" className="mt-1 text-xs text-danger">{fieldErrors.url}</p>
            )}
          </div>

          <div>
            <label
              htmlFor="ai-key"
              className="mb-1 block text-xs font-medium"
              style={{ color: "var(--text-dim)" }}
            >
              API Key{" "}
              {provider === "ollama" && (
                <span style={{ color: "var(--text-mute)" }}>
                  (usually not required)
                </span>
              )}
            </label>
            <input
              id="ai-key"
              type="password"
              autoComplete="off"
              data-1p-ignore
              data-lpignore="true"
              data-bwignore
              spellCheck={false}
              value={apiKey}
              onChange={(e) => {
                setApiKey(e.target.value);
                setSaved(false);
                setTestStatus(null);
              }}
              className="w-full rounded-xl border px-4 py-2.5 font-mono text-sm field-control"
              style={{
                borderColor: "var(--border-field)",
                color: "var(--text)",
                background: "var(--bg-1)",
              }}
              placeholder={keySaved ? "Saved. Paste a new key to replace it" : "sk-…"}
              // Cleared when the save lands: a key typed meanwhile would go with it.
              disabled={saving}
              aria-invalid={fieldErrors.apiKey ? true : undefined}
              aria-describedby={fieldErrors.apiKey ? "ai-key-error" : undefined}
            />
            {fieldErrors.apiKey && (
              <p id="ai-key-error" role="alert" className="mt-1 text-xs text-danger">{fieldErrors.apiKey}</p>
            )}
          </div>

          <div className="flex gap-3">
            <div className="flex-1">
              <label
                htmlFor="ai-model"
                className="mb-1 block text-xs font-medium"
                style={{ color: "var(--text-dim)" }}
              >
                Model
              </label>
              <input
                id="ai-model"
                type="text"
                value={model}
                onChange={(e) => {
                  setModel(e.target.value);
                  setSaved(false);
                  setTestStatus(null);
                }}
                className="w-full rounded-xl border px-4 py-2.5 text-sm field-control"
                style={{
                  borderColor: "var(--border-field)",
                  color: "var(--text)",
                  background: "var(--bg-1)",
                }}
                aria-invalid={fieldErrors.model ? true : undefined}
                aria-describedby={fieldErrors.model ? "ai-model-error" : undefined}
              />
              {fieldErrors.model && (
                <p id="ai-model-error" role="alert" className="mt-1 text-xs text-danger">
                  {fieldErrors.model}
                </p>
              )}
            </div>
            <div className="w-32">
              <label
                htmlFor="ai-max-tokens"
                className="mb-1 block text-xs font-medium"
                style={{ color: "var(--text-dim)" }}
              >
                Max tokens
              </label>
              <input
                id="ai-max-tokens"
                type="number"
                min={MIN_MAX_TOKENS}
                value={maxTokens}
                onChange={(e) => {
                  setMaxTokens(
                    Math.max(MIN_MAX_TOKENS, parseInt(e.target.value) || DEFAULT_MAX_TOKENS)
                  );
                  setSaved(false);
                  setTestStatus(null);
                }}
                className="w-full rounded-xl border px-4 py-2.5 text-sm field-control"
                style={{
                  borderColor: "var(--border-field)",
                  color: "var(--text)",
                  background: "var(--bg-1)",
                }}
              />
              <p
                className="mt-1 text-xs"
                style={{ color: "var(--text-mute)" }}
              >
                Minimum {MIN_MAX_TOKENS} — lower values are truncated and raised automatically
              </p>
            </div>
          </div>
        </div>
      )}

      <button
        type="button"
        onClick={() => {
          if (!showAdvanced) {
            const config = buildConfig(provider, url, apiKey, model, maxTokens, keySaved);
            setAdvancedJson(JSON.stringify(config, null, 2));
            setAdvancedBaseline(JSON.stringify(config, null, 2));
          }
          setShowAdvanced((v) => !v);
          setAdvancedJsonError(null);
        }}
        className="flex items-center gap-1.5 text-xs font-medium text-[var(--text-dim)] hover:text-[var(--text)]"
      >
        <ChevronDown
          size={14}
          className={`transition-transform duration-slow ${showAdvanced ? "rotate-180" : ""}`}
        />
        Advanced: edit raw JSON
      </button>

      {showAdvanced && (
        <div>
          <textarea
            aria-label="Raw JSON configuration"
            value={advancedJson}
            onChange={(e) => {
              setAdvancedJson(e.target.value);
              setSaved(false);
              setTestStatus(null);
              try {
                JSON.parse(e.target.value);
                setAdvancedJsonError(null);
              } catch {
                setAdvancedJsonError("Invalid JSON");
              }
            }}
            rows={8}
            className="w-full rounded-xl border px-4 py-3 font-mono text-xs placeholder:text-[var(--text-mute)] field-control resize-y"
            style={{
              borderColor: "var(--border-field)",
              color: "var(--text)",
              background: "var(--bg-1)",
            }}
            spellCheck={false}
            aria-invalid={advancedJsonError ? true : undefined}
            aria-describedby={advancedJsonError ? "ai-advanced-json-error" : undefined}
          />
          {keySaved && (
            <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
              <code>{SAVED_KEY_AUTHORIZATION}</code> stands for your saved key and keeps it. Replace it with{" "}
              <code>Bearer</code> and a new key to change it.
            </p>
          )}
          {advancedJsonError && (
            <p id="ai-advanced-json-error" role="alert" className="mt-1 text-xs text-danger">{advancedJsonError}</p>
          )}
        </div>
      )}

      {/* The result of a connection test the user asked for, and until now it
          arrived silently. Kept mounted rather than rendered under `testStatus`
          so the region exists before it has anything to say — a live region
          inserted together with its text is announced unreliably. Empty it has
          no children and so no height.

          A failure is assertive, a success polite: one of them means the thing
          the user just tried did not work. */}
      <p
        role={testStatus === "error" ? "alert" : "status"}
        aria-live={testStatus === "error" ? "assertive" : "polite"}
        className={`flex items-center gap-2 text-sm ${testStatus === "ok" ? "text-success" : "text-danger"}`}
      >
        {testStatus && (
          <>
            {testStatus === "ok" ? (
              <Check aria-hidden="true" size={14} />
            ) : (
              <AlertCircle aria-hidden="true" size={14} />
            )}
            {testMessage}
          </>
        )}
      </p>

      <div className="flex flex-wrap gap-2">
        <button
          type="button"
          onClick={handleTest}
          disabled={testing}
          className="inline-flex items-center gap-2 rounded-xl border px-4 py-2 text-sm font-semibold transition-[color,background-color,box-shadow,opacity] duration-base hover:bg-[var(--surface-strong)] disabled:opacity-40 disabled:cursor-not-allowed"
          style={{
            borderColor: "var(--border-strong)",
            color: "var(--text-dim)",
            background: "var(--bg-1)",
          }}
        >
          {testing ? (
            <>
              <DotSpinner size={14} /> Testing…
            </>
          ) : (
            "Test Connection"
          )}
        </button>
        <button
          type="button"
          onClick={handleSave}
          disabled={saving}
          className={
            saved
              ? "inline-flex items-center gap-2 rounded-xl bg-success/15 px-4 py-2 text-sm font-semibold text-success ring-1 ring-success/20 transition-[color,background-color,box-shadow,opacity] duration-base"
              : "btn-primary"
          }
        >
          {saved ? (
            <>
              <Check size={14} /> Saved
            </>
          ) : saving ? (
            <>
              <DotSpinner size={14} /> Saving…
            </>
          ) : (
            "Save Config"
          )}
        </button>
        {configured && (
          <button
            type="button"
            onClick={() => setConfirmingRemove(true)}
            disabled={removing || confirmingRemove}
            // Tints of the danger token rather than the rose-50/100/200 steps
            // this carried: those are near-white fixed values, so on the four dark
            // themes the button was a white slab and its own label sat at
            // 2.18:1 on it. A tint tracks whatever it is laid over.
            className="inline-flex items-center gap-2 rounded-xl border border-danger/30 bg-danger/10 px-4 py-2 text-sm font-semibold text-danger transition-[color,background-color,box-shadow,opacity] duration-base hover:bg-danger/15 disabled:opacity-40 disabled:cursor-not-allowed"
          >
            {removing ? (
              <>
                <DotSpinner size={14} /> Removing…
              </>
            ) : (
              "Remove"
            )}
          </button>
        )}
      </div>
      {configured && confirmingRemove && (
        <ConfirmReview
          label="Remove the AI configuration?"
          message={
            <>
              Remove the AI configuration? The AI picks on Discover stop for every profile on your account, and the
              provider, its key and the model are forgotten. Adding them again turns the picks back on.
            </>
          }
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
