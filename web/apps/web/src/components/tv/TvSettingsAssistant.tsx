import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, RotateCcw, Sparkles } from "lucide-react";
import { readField, type TvSettingsDocument } from "@fetch/shared/tv-settings";
import {
  TV_SETTINGS_ASSISTANT_FIELDS,
  applyAssistantChanges,
  assistantField,
  currentAssistantValues,
  type AssistantSettingChange,
  type AssistantSettingValue,
} from "@fetch/shared/tv-settings-assistant";
import { api, ApiError } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { DotSpinner } from "../DotSpinner";
import { inputClass, labelClass } from "./reorder";

/** The API's limit on what can be typed. */
const MAX_INSTRUCTION = 1000;

/** The values the assistant may change, as `document` has them now. */
export const assistantValues = (document: TvSettingsDocument): Record<string, AssistantSettingValue> =>
  Object.fromEntries(TV_SETTINGS_ASSISTANT_FIELDS.map((field) => [field.id, readField(document, field) as AssistantSettingValue]));

/** Whether every one of `changes` still reads as set in `document`. */
const stillApplied = (document: TvSettingsDocument, changes: readonly AssistantSettingChange[]): boolean =>
  changes.every(({ id, value }) => {
    const field = assistantField(id);
    return field !== undefined && readField(document, field) === value;
  });

/**
 * Asks the account's AI provider for TV display settings from a request in
 * plain words ("bigger cards, no trailers on focus"), as the Home layout
 * assistant does for rows (#1648). The answer lands in the form below as an
 * unsaved edit: Save keeps it, Discard or Undo drops it. The server keeps only
 * display settings, with values the form offers: never playback, sync or
 * Continue Watching's rules.
 */
export function TvSettingsAssistant({
  profileId,
  document,
  disabled,
  onChange,
}: {
  profileId: string;
  document: TvSettingsDocument;
  disabled: boolean;
  /** Applies an edit to the page's draft, as the form's own fields do. */
  onChange: (transform: (current: TvSettingsDocument) => TvSettingsDocument) => void;
}) {
  const [configured, setConfigured] = useState<boolean | null>(null);
  const [instruction, setInstruction] = useState("");
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // What the last suggestion set and what it replaced, for Undo.
  const [result, setResult] = useState<{ summary: string; applied: AssistantSettingChange[]; before: AssistantSettingChange[] } | null>(null);
  const latest = useRef(document);
  useEffect(() => {
    latest.current = document;
  }, [document]);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  useEffect(() => {
    let cancelled = false;
    api
      .getAiConfig()
      .then((res) => !cancelled && setConfigured(res.configured))
      .catch(() => !cancelled && setConfigured(false));
    return () => {
      cancelled = true;
    };
  }, []);

  const ask = async () => {
    setWorking(true);
    setError(null);
    setResult(null);
    const asked = document;
    try {
      const suggestion = await api.suggestTvSettings(profileId, instruction, assistantValues(asked));
      if (!mounted.current) return;
      // A setting changed meanwhile (here, or another device's save merged in) would be overwritten.
      const before = currentAssistantValues(asked, suggestion.changes.map((change) => change.id));
      if (!stillApplied(latest.current, before)) {
        setError("The settings changed while waiting for the AI, so its suggestion wasn't applied. Ask again.");
        return;
      }
      if (suggestion.changes.length > 0) onChange((current) => applyAssistantChanges(current, suggestion.changes));
      setResult({ summary: suggestion.summary || "Done. Check the settings below.", applied: suggestion.changes, before });
    } catch (err) {
      if (!mounted.current) return;
      if (err instanceof ApiError && err.code === "ai_not_configured") setConfigured(false);
      setError(userMessage(err, "Couldn't get a suggestion."));
    } finally {
      if (mounted.current) setWorking(false);
    }
  };

  if (configured === null) return null;

  if (!configured) {
    return (
      <p className="flex items-center gap-2 rounded-xl border border-line p-3 text-sm text-ink-dim">
        <Sparkles size={16} aria-hidden="true" className="flex-none" />
        <span>
          Set up an AI provider in{" "}
          <Link to="/settings?section=ai" className="text-accent-text underline underline-offset-2">
            Settings › AI recommendations
          </Link>{" "}
          to change how the TV looks by describing it.
        </span>
      </p>
    );
  }

  // Undo is offered only while the settings it changed still hold what it set:
  // after a later edit to one of them, a save or a reload, it would undo that too.
  const undoable = result && result.applied.length > 0 && stillApplied(document, result.applied) ? result : null;
  const changedLabels = (result?.applied ?? []).map((change) => assistantField(change.id)?.label).filter(Boolean);

  return (
    <section aria-label="Change with AI" className="space-y-2 rounded-xl border border-line p-3">
      <label className="block">
        <span className={`${labelClass} flex items-center gap-1.5`}>
          <Sparkles size={14} aria-hidden="true" /> Describe how the TV should look
        </span>
        <textarea
          value={instruction}
          onChange={(e) => setInstruction(e.target.value)}
          maxLength={MAX_INSTRUCTION}
          rows={2}
          placeholder="Bigger cards, no trailers on focus, and the Ocean theme."
          className={inputClass}
          disabled={working}
        />
      </label>
      <div className="flex flex-wrap items-center gap-2">
        <button
          type="button"
          className="btn-primary btn-sm disabled:opacity-50"
          disabled={working || disabled || !instruction.trim()}
          onClick={() => void ask()}
        >
          {working ? <DotSpinner size={14} /> : <Sparkles size={14} />} Suggest
        </button>
        {undoable && (
          <button
            type="button"
            className="btn-secondary btn-sm disabled:opacity-50"
            disabled={working || disabled}
            onClick={() => {
              onChange((current) => applyAssistantChanges(current, undoable.before));
              setResult(null);
            }}
          >
            <RotateCcw size={14} /> Undo suggestion
          </button>
        )}
      </div>
      <p aria-live="polite" className="text-xs text-ink-dim">
        {working
          ? "Asking your AI provider…"
          : result
            ? `${result.summary}${changedLabels.length > 0 ? ` Changed: ${changedLabels.join(", ")}. Nothing is saved until you press Save.` : ""}`
            : "Your AI provider can change the display settings on the Appearance and Layout pages: cards, posters, Home, trailers, the theme. Never playback, sync or what Continue Watching lists."}
      </p>
      {error && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {error}
        </p>
      )}
    </section>
  );
}
