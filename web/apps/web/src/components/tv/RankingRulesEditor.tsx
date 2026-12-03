import { type ChangeEvent, type ReactNode, useId, useRef, useState } from "react";
import { Copy, Download, Plus, RotateCcw, Upload, X } from "lucide-react";
import {
  ANY_RESOLUTION,
  AUDIO_FORMATS,
  DEFAULT_RANKING_RULES,
  DOLBY_VISION_PROFILES,
  RELEASE_SOURCES,
  STREAM_LANGUAGES,
  STREAM_RESOLUTIONS,
  VIDEO_CODECS,
  exportRankingRules,
  importRankingRules,
  readRankingRules,
  type RankingRules,
} from "@fetch/shared/tv-settings";
import { ApiError, api, type Profile } from "../../api";
import { SelectField } from "../SelectField";
import { DraftNumberInput } from "./DraftNumberInput";
import { ReorderControls, errorMessage, inputClass, inputStyle, labelClass, labelStyle, moveItem, useDragReorder } from "./reorder";

type Option = { value: string; label: string };

const subHeading = "text-sm font-semibold";
const switchRow =
  "flex items-center justify-between gap-3 rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3 cursor-pointer";
const chipClass = "inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-xs";
const chipStyle = { borderColor: "var(--border-strong)", background: "var(--surface)", color: "var(--text)" };

function Help({ children }: { children: ReactNode }) {
  return (
    <p className="mt-1 text-xs" style={{ color: "var(--text-mute)" }}>
      {children}
    </p>
  );
}

/**
 * Free-text values as chips: Enter or a comma adds what is typed, a pasted
 * comma- or line-separated list adds each entry, Backspace in an empty box
 * takes the last chip off. Duplicates (any case) aren't added twice, as the
 * TV compares them without case.
 */
export function ChipInput({
  label,
  values,
  onChange,
  placeholder,
  help,
}: {
  label: string;
  values: string[];
  onChange: (values: string[]) => void;
  placeholder?: string;
  help?: ReactNode;
}) {
  const id = useId();
  const [draft, setDraft] = useState("");

  const add = (text: string) => {
    const entries = text
      .split(/[,\n]/)
      .map((entry) => entry.trim())
      .filter(Boolean);
    if (entries.length === 0) return;
    const next = [...values];
    for (const entry of entries) {
      if (!next.some((value) => value.toLowerCase() === entry.toLowerCase())) next.push(entry);
    }
    onChange(next);
  };

  return (
    <div>
      <label htmlFor={id} className={labelClass} style={labelStyle}>
        {label}
      </label>
      <div
        className="flex flex-wrap items-center gap-1.5 rounded-xl border px-2 py-1.5 field-control"
        style={{ borderColor: "var(--border-field)", background: "var(--bg-1)" }}
      >
        {values.map((value) => (
          <span key={value} className={chipClass} style={chipStyle}>
            {value}
            <button
              type="button"
              className="rounded-full p-0.5 hover:bg-[var(--surface-strong)]"
              aria-label={`Remove ${value} from ${label}`}
              onClick={() => onChange(values.filter((v) => v !== value))}
            >
              <X size={12} />
            </button>
          </span>
        ))}
        <input
          id={id}
          type="text"
          value={draft}
          placeholder={values.length === 0 ? placeholder : undefined}
          spellCheck={false}
          autoCapitalize="off"
          className="min-w-[8rem] flex-1 bg-transparent px-1 py-1 text-sm outline-none"
          style={{ color: "var(--text)" }}
          onChange={(e) => {
            const text = e.target.value;
            if (text.includes(",")) {
              const parts = text.split(",");
              add(parts.slice(0, -1).join(","));
              setDraft(parts.at(-1) ?? "");
            } else {
              setDraft(text);
            }
          }}
          onPaste={(e) => {
            const text = e.clipboardData.getData("text");
            if (!/[,\n]/.test(text)) return;
            e.preventDefault();
            add(text);
          }}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault();
              add(draft);
              setDraft("");
            } else if (e.key === "Backspace" && draft === "" && values.length > 0) {
              onChange(values.slice(0, -1));
            }
          }}
          onBlur={() => {
            add(draft);
            setDraft("");
          }}
        />
      </div>
      {help && <Help>{help}</Help>}
    </div>
  );
}

/**
 * A ranked choice from a fixed list: what is chosen, in order (drag, or the
 * arrow buttons), and the rest to add. The TV gives the first entry the most
 * weight.
 */
export function OrderedPicker({
  label,
  options,
  values,
  onChange,
  help,
}: {
  label: string;
  options: Option[];
  values: string[];
  onChange: (values: string[]) => void;
  help?: ReactNode;
}) {
  const labelOf = (value: string) => options.find((option) => option.value === value)?.label ?? value;
  const move = (from: number, to: number) => onChange(moveItem(values, from, to));
  const { rowProps, dragOverIndex } = useDragReorder(move);
  const rest = options.filter((option) => !values.includes(option.value));

  return (
    <fieldset>
      <legend className={labelClass} style={labelStyle}>
        {label}
      </legend>
      {values.length > 0 ? (
        <ol className="mb-2 space-y-1">
          {values.map((value, index) => (
            <li
              key={value}
              {...rowProps(index)}
              className="flex items-center gap-2 rounded-xl border px-2 py-1.5 text-sm"
              style={{
                borderColor: dragOverIndex === index ? "var(--accent)" : "var(--border)",
                background: "var(--bg-1)",
                color: "var(--text)",
              }}
            >
              <ReorderControls index={index} count={values.length} label={labelOf(value)} onMove={move} />
              <span className="font-mono text-2xs" style={{ color: "var(--text-mute)" }}>
                {index + 1}
              </span>
              <span className="flex-1">{labelOf(value)}</span>
              <button
                type="button"
                className="rounded-lg p-1.5 hover:bg-[var(--surface-strong)]"
                aria-label={`Remove ${labelOf(value)} from ${label}`}
                onClick={() => onChange(values.filter((v) => v !== value))}
              >
                <X size={14} />
              </button>
            </li>
          ))}
        </ol>
      ) : (
        <p className="mb-2 text-xs" style={{ color: "var(--text-mute)" }}>
          No preference.
        </p>
      )}
      {rest.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {rest.map((option) => (
            <button
              key={option.value}
              type="button"
              className={`${chipClass} hover:bg-[var(--surface-strong)]`}
              style={chipStyle}
              aria-label={`Add ${option.label} to ${label}`}
              onClick={() => onChange([...values, option.value])}
            >
              <Plus size={12} aria-hidden="true" /> {option.label}
            </button>
          ))}
        </div>
      )}
      {help && <Help>{help}</Help>}
    </fieldset>
  );
}

/** Ticks from a fixed list, for the TV's sets (order means nothing there). */
function CheckGroup<T extends string | number>({
  label,
  options,
  values,
  onChange,
  help,
}: {
  label: string;
  options: { value: T; label: string }[];
  values: T[];
  onChange: (values: T[]) => void;
  help?: ReactNode;
}) {
  return (
    <fieldset>
      <legend className={labelClass} style={labelStyle}>
        {label}
      </legend>
      <div className="flex flex-wrap gap-x-4 gap-y-2">
        {options.map((option) => (
          <label key={String(option.value)} className="flex items-center gap-2 text-sm" style={{ color: "var(--text)" }}>
            <input
              type="checkbox"
              checked={values.includes(option.value)}
              onChange={(e) =>
                onChange(e.target.checked ? [...values, option.value] : values.filter((value) => value !== option.value))
              }
            />
            {option.label}
          </label>
        ))}
      </div>
      {help && <Help>{help}</Help>}
    </fieldset>
  );
}

function ResolutionSelect({
  label,
  value,
  onChange,
  withAny = false,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  withAny?: boolean;
}) {
  const id = useId();
  const known = (withAny && value === ANY_RESOLUTION) || STREAM_RESOLUTIONS.some((option) => option.value === value);
  return (
    <div>
      <label htmlFor={id} className={labelClass} style={labelStyle}>
        {label}
      </label>
      <SelectField
        id={id}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className="w-full rounded-xl px-4 py-2.5 text-sm"
        wrapperClassName="w-full"
        chevronSize={16}
      >
        {/* A value this build doesn't offer (set on a newer TV) is shown as it is, rather than as the first option (#1033). */}
        {!known && <option value={value}>{value === ANY_RESOLUTION ? "Any" : value}</option>}
        {withAny && <option value={ANY_RESOLUTION}>Any</option>}
        {STREAM_RESOLUTIONS.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </SelectField>
    </div>
  );
}

function NumberField({
  label,
  value,
  onChange,
  integer = false,
  allowEmpty = false,
  help,
}: {
  label: string;
  value: number | null;
  onChange: (value: number | null) => void;
  integer?: boolean;
  allowEmpty?: boolean;
  help?: ReactNode;
}) {
  const id = useId();
  return (
    <div>
      <label htmlFor={id} className={labelClass} style={labelStyle}>
        {label}
      </label>
      <DraftNumberInput
        id={id}
        value={value}
        min={integer ? 0 : 0.1}
        step={integer ? 1 : 0.5}
        integer={integer}
        allowEmpty={allowEmpty}
        onCommit={onChange}
      />
      {help && <Help>{help}</Help>}
    </div>
  );
}

type BooleanKey =
  | "preferHdr"
  | "preferCachedDebrid"
  | "preferOwnLibrary"
  | "dropUndecodable"
  | "excludeDolbyVision"
  | "excludeHdr"
  | "excludeCamAndTelesync"
  | "exclude3d";

function Section({ title, intro, children }: { title: string; intro: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="space-y-3 rounded-2xl border p-4" style={{ borderColor: "var(--border)" }}>
      <div>
        <h5 id={id} className={subHeading} style={{ color: "var(--text)" }}>
          {title}
        </h5>
        <p className="mt-0.5 text-xs" style={{ color: "var(--text-mute)" }}>
          {intro}
        </p>
      </div>
      {children}
    </section>
  );
}

/**
 * Every field of the TV's stream ranking rules (#1035), grouped the way a
 * person thinks about them: what to prefer, what a stream must be, what to
 * leave out, and how many to keep. Plus moving a set of rules between
 * profiles or devices: export to a file, import one back, or copy another
 * profile's.
 *
 * Nothing here saves: each change goes to `onChange`, and the form's Save
 * button writes it, merged field by field with what the TV changed meanwhile.
 */
export function RankingRulesEditor({
  rules,
  onChange,
  profileId,
}: {
  rules: RankingRules;
  onChange: (rules: RankingRules) => void;
  /** The profile being edited, left out of "copy from another profile". */
  profileId: string;
}) {
  const set = <K extends keyof RankingRules & string>(key: K, value: RankingRules[K]) => onChange({ ...rules, [key]: value });
  const list = (key: string) => (Array.isArray(rules[key]) ? (rules[key] as string[]) : []);

  const toggle = (key: BooleanKey, label: string, help?: string) => (
    <label key={key} className={switchRow}>
      <span className="min-w-0">
        <span className="block text-sm" style={{ color: "var(--text)" }}>
          {label}
        </span>
        {help && (
          <span className="mt-0.5 block text-xs" style={{ color: "var(--text-mute)" }}>
            {help}
          </span>
        )}
      </span>
      <input
        type="checkbox"
        role="switch"
        className="switch-control flex-none"
        checked={rules[key]}
        onChange={(e) => set(key, e.target.checked)}
      />
    </label>
  );

  return (
    <div className="space-y-4">
      <RankingRulesTransfer rules={rules} onChange={onChange} profileId={profileId} />

      <Section title="Prefer" intro="What ranks a stream higher. Nothing here hides a stream.">
        <div className="grid gap-3 sm:grid-cols-2">
          <ResolutionSelect label="Aim for" value={rules.preferredResolution} onChange={(v) => set("preferredResolution", v)} />
          <NumberField
            label="Prefer files under (GB)"
            value={rules.preferredMaxSizeGb}
            allowEmpty
            onChange={(v) => set("preferredMaxSizeGb", v)}
            help="Larger files still show, ranked lower. Empty for no preference."
          />
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <OrderedPicker
            label="Video codecs, most wanted first"
            options={VIDEO_CODECS}
            values={list("preferredCodecs")}
            onChange={(v) => set("preferredCodecs", v)}
          />
          <OrderedPicker
            label="Audio formats, most wanted first"
            options={AUDIO_FORMATS}
            values={list("preferredAudio")}
            onChange={(v) => set("preferredAudio", v)}
          />
        </div>
        <OrderedPicker
          label="Audio languages, most wanted first"
          options={STREAM_LANGUAGES}
          values={list("preferredLanguages")}
          onChange={(v) => set("preferredLanguages", v)}
        />
        <div className="grid gap-2 sm:grid-cols-2">
          {toggle("preferHdr", "Prefer HDR")}
          {toggle("preferCachedDebrid", "Prefer cached debrid streams")}
          {toggle("preferOwnLibrary", "Prefer my own library", "Files from Jellyfin, Emby or Plex beat anything streamed.")}
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          <ChipInput
            label="Words to prefer"
            values={list("preferredKeywords")}
            onChange={(v) => set("preferredKeywords", v)}
            placeholder="REMUX, Atmos"
          />
          <ChipInput
            label="Release groups to prefer"
            values={list("preferredReleaseGroups")}
            onChange={(v) => set("preferredReleaseGroups", v)}
            placeholder="FLUX, NTb"
          />
        </div>
        <ChipInput
          label="Addons to prefer"
          values={list("preferredAddons")}
          onChange={(v) => set("preferredAddons", v)}
          placeholder="Torrentio"
          help="By the addon's name, as the stream list shows it. Any case."
        />
      </Section>

      <Section title="Require" intro="What every stream must be. Others move to “Other sources”.">
        <div className="grid gap-3 sm:grid-cols-2">
          <ResolutionSelect label="Never above" value={rules.maxResolution} onChange={(v) => set("maxResolution", v)} />
          <ResolutionSelect label="Never below" value={rules.minResolution} onChange={(v) => set("minResolution", v)} withAny />
          <NumberField
            label="Largest file (GB)"
            value={rules.maxSizeGb}
            allowEmpty
            onChange={(v) => set("maxSizeGb", v)}
            help="Empty for no limit."
          />
          <NumberField
            label="Smallest file (GB)"
            value={rules.minSizeGb}
            allowEmpty
            onChange={(v) => set("minSizeGb", v)}
            help="Empty for no minimum."
          />
        </div>
        <CheckGroup
          label="Must have one of these audio languages"
          options={STREAM_LANGUAGES}
          values={list("requiredLanguages")}
          onChange={(v) => set("requiredLanguages", v)}
          help="Only for streams that name their languages; ones that don't still show."
        />
        <div className="grid gap-2 sm:grid-cols-2">
          {toggle("dropUndecodable", "Hide streams the TV can't play", "Off: they show, ranked last.")}
        </div>
      </Section>

      <Section title="Exclude" intro="Streams to leave out. They stay under “Other sources”.">
        <div className="grid gap-2 sm:grid-cols-2">
          {toggle("excludeCamAndTelesync", "Cam and telesync copies")}
          {toggle("exclude3d", "3D copies")}
          {toggle("excludeHdr", "HDR")}
          {toggle("excludeDolbyVision", "Dolby Vision")}
        </div>
        {!rules.excludeDolbyVision && (
          <CheckGroup
            label="Dolby Vision profiles"
            options={DOLBY_VISION_PROFILES}
            values={Array.isArray(rules.excludedDolbyVisionProfiles) ? rules.excludedDolbyVisionProfiles : []}
            onChange={(v) => set("excludedDolbyVisionProfiles", v)}
            help="Just these profiles, for a TV that shows some of them wrong."
          />
        )}
        <CheckGroup
          label="Resolutions"
          options={STREAM_RESOLUTIONS}
          values={list("excludedResolutions")}
          onChange={(v) => set("excludedResolutions", v)}
        />
        <CheckGroup label="Sources" options={RELEASE_SOURCES} values={list("excludedSources")} onChange={(v) => set("excludedSources", v)} />
        <CheckGroup label="Video codecs" options={VIDEO_CODECS} values={list("excludedCodecs")} onChange={(v) => set("excludedCodecs", v)} />
        <CheckGroup
          label="Audio formats"
          options={AUDIO_FORMATS}
          values={list("excludedAudio")}
          onChange={(v) => set("excludedAudio", v)}
          help="A stream goes only when every format it names is ticked."
        />
        <CheckGroup
          label="Audio languages"
          options={STREAM_LANGUAGES}
          values={list("excludedLanguages")}
          onChange={(v) => set("excludedLanguages", v)}
          help="A stream goes only when every language it names is ticked."
        />
        <div className="grid gap-3 sm:grid-cols-2">
          <ChipInput
            label="Words to skip"
            values={list("excludedKeywords")}
            onChange={(v) => set("excludedKeywords", v)}
            placeholder="HC, KORSUB"
          />
          <ChipInput
            label="Release groups to skip"
            values={list("excludedReleaseGroups")}
            onChange={(v) => set("excludedReleaseGroups", v)}
          />
        </div>
      </Section>

      <Section title="Limits" intro="How many streams to keep, after the rules above. 0 means no limit.">
        <div className="grid gap-3 sm:grid-cols-3">
          <NumberField label="In all" value={rules.maxResults} integer onChange={(v) => set("maxResults", v ?? 0)} />
          <NumberField label="Per resolution" value={rules.maxPerResolution} integer onChange={(v) => set("maxPerResolution", v ?? 0)} />
          <NumberField label="Per source" value={rules.maxPerSource} integer onChange={(v) => set("maxPerSource", v ?? 0)} help="WEB-DL, BluRay and so on." />
        </div>
      </Section>
    </div>
  );
}

const downloadText = (name: string, text: string) => {
  const url = URL.createObjectURL(new Blob([text], { type: "application/json" }));
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 0);
};

/** Export, import, copy from another profile, and back to the TV's defaults. */
function RankingRulesTransfer({
  rules,
  onChange,
  profileId,
}: {
  rules: RankingRules;
  onChange: (rules: RankingRules) => void;
  profileId: string;
}) {
  const [panel, setPanel] = useState<"none" | "import" | "copy">("none");
  const [pasted, setPasted] = useState("");
  const [message, setMessage] = useState<{ tone: "ok" | "error"; text: string } | null>(null);
  const [profiles, setProfiles] = useState<Profile[] | null>(null);
  const [copyFrom, setCopyFrom] = useState("");
  const [busy, setBusy] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);
  const pasteId = useId();
  const copyId = useId();

  const applyImport = (text: string) => {
    const result = importRankingRules(text);
    if (!result.ok) {
      setMessage({ tone: "error", text: result.error });
      return;
    }
    onChange(result.rules);
    setPasted("");
    setPanel("none");
    setMessage({
      tone: "ok",
      text:
        result.ignored.length > 0
          ? `Imported. Left out what the TV can't read: ${result.ignored.join(", ")}. Save to keep it.`
          : "Imported. Save to keep it.",
    });
  };

  const onFile = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    if (file.size > 256 * 1024) {
      setMessage({ tone: "error", text: "That file is too large to be ranking rules." });
      return;
    }
    applyImport(await file.text());
  };

  const openCopy = async () => {
    setPanel("copy");
    setMessage(null);
    if (profiles) return;
    try {
      const result = await api.getProfiles();
      const others = result.profiles.filter((profile) => profile.id !== profileId);
      setProfiles(others);
      setCopyFrom(others[0]?.id ?? "");
    } catch (error) {
      // Not cached: opening Copy again asks again.
      setPanel("none");
      setMessage({ tone: "error", text: errorMessage(error, "Couldn't load your profiles. Try again.") });
    }
  };

  const copy = async () => {
    const from = profiles?.find((profile) => profile.id === copyFrom);
    if (!from) return;
    setBusy(true);
    setMessage(null);
    try {
      const result = await api.getTvSettings(from.id);
      onChange(readRankingRules(result.settings));
      setPanel("none");
      setMessage({ tone: "ok", text: `Copied ${from.name}'s rules. Save to keep them.` });
    } catch (error) {
      setMessage({
        tone: "error",
        text:
          error instanceof ApiError && error.status === 401
            ? `${from.name} has a PIN. Open that profile once on this browser, then try again.`
            : errorMessage(error, `Couldn't read ${from.name}'s settings.`),
      });
    } finally {
      setBusy(false);
    }
  };

  const atDefaults = JSON.stringify(exportRankingRules(rules)) === JSON.stringify(exportRankingRules(DEFAULT_RANKING_RULES));

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap gap-2">
        <button
          type="button"
          className="btn-secondary"
          onClick={() => downloadText("fetch-ranking-rules.json", exportRankingRules(rules))}
        >
          <Download size={16} /> Export
        </button>
        <button
          type="button"
          className="btn-secondary"
          aria-expanded={panel === "import"}
          onClick={() => {
            setPanel(panel === "import" ? "none" : "import");
            setMessage(null);
          }}
        >
          <Upload size={16} /> Import
        </button>
        <button type="button" className="btn-secondary" aria-expanded={panel === "copy"} onClick={() => void (panel === "copy" ? setPanel("none") : openCopy())}>
          <Copy size={16} /> Copy from another profile
        </button>
        <button
          type="button"
          className="btn-secondary disabled:opacity-50"
          disabled={atDefaults}
          onClick={() => {
            onChange({ ...DEFAULT_RANKING_RULES });
            setMessage({ tone: "ok", text: "Back to the TV's defaults. Save to keep it." });
          }}
        >
          <RotateCcw size={16} /> Reset to defaults
        </button>
      </div>

      {panel === "import" && (
        <div className="space-y-2 rounded-xl border p-3" style={{ borderColor: "var(--border)" }}>
          <label htmlFor={pasteId} className={labelClass} style={labelStyle}>
            Paste exported rules
          </label>
          <textarea
            id={pasteId}
            rows={4}
            value={pasted}
            spellCheck={false}
            onChange={(e) => setPasted(e.target.value)}
            className={`${inputClass} font-mono`}
            style={inputStyle}
            placeholder='{ "preferredResolution": "FHD_1080" }'
          />
          <div className="flex flex-wrap gap-2">
            <button type="button" className="btn-primary disabled:opacity-50" disabled={pasted.trim() === ""} onClick={() => applyImport(pasted)}>
              Import pasted rules
            </button>
            <button type="button" className="btn-secondary" onClick={() => fileRef.current?.click()}>
              Choose a file…
            </button>
            <input ref={fileRef} type="file" accept="application/json,.json" className="sr-only" tabIndex={-1} aria-hidden="true" onChange={(e) => void onFile(e)} />
          </div>
          <Help>Importing replaces every rule here.</Help>
        </div>
      )}

      {panel === "copy" && (
        <div className="space-y-2 rounded-xl border p-3" style={{ borderColor: "var(--border)" }}>
          {profiles === null ? (
            <p className="text-sm" style={{ color: "var(--text-dim)" }}>
              Loading profiles…
            </p>
          ) : profiles.length === 0 ? (
            <p className="text-sm" style={{ color: "var(--text-dim)" }}>
              There's no other profile to copy from.
            </p>
          ) : (
            <div className="flex flex-wrap items-end gap-2">
              <div className="min-w-[12rem] flex-1">
                <label htmlFor={copyId} className={labelClass} style={labelStyle}>
                  Profile
                </label>
                <SelectField
                  id={copyId}
                  value={copyFrom}
                  onChange={(e) => setCopyFrom(e.target.value)}
                  className="w-full rounded-xl px-4 py-2.5 text-sm"
                  wrapperClassName="w-full"
                  chevronSize={16}
                >
                  {profiles.map((profile) => (
                    <option key={profile.id} value={profile.id}>
                      {profile.name}
                    </option>
                  ))}
                </SelectField>
              </div>
              <button type="button" className="btn-primary disabled:opacity-50" disabled={busy || copyFrom === ""} onClick={() => void copy()}>
                Copy their rules
              </button>
            </div>
          )}
        </div>
      )}

      <p aria-live="polite" className={`text-xs ${message?.tone === "error" ? "text-danger" : "text-success"}`}>
        {message?.text ?? ""}
      </p>
    </div>
  );
}
