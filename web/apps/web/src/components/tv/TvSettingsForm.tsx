import { type ReactNode, Suspense, useCallback, useEffect, useId, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { ErrorBoundary } from "../ErrorBoundary";
import { AlertCircle, Check, RotateCcw } from "lucide-react";
import {
  AUTO_PLAY_ADDONS_KEY,
  EXPERIENCE_FEATURE,
  PLAYER_FEATURE,
  STREAM_BADGE_FEATURE,
  TV_SETTING_GROUPS,
  argbAlpha,
  argbToHex,
  encodePalette,
  hexToArgb,
  isFieldDefault,
  isFieldVisible,
  platformTag,
  readField,
  readPalette,
  readRankingRules,
  readSetting,
  readTvValue,
  withField,
  withFieldDefault,
  withGroupsDefault,
  withRankingRules,
  withRestoredTitle,
  type TvSettingField,
  type TvSettingSectionId,
  type TvSettingsDocument,
} from "@fetch/shared/tv-settings";
import { readBadgeRules, withBadgeRules } from "@fetch/shared/stream-badge-rules";
import { api } from "../../api";
import { useTvProfile } from "./TvProfileContext";
import { SelectField } from "../SelectField";
import { inputClass, labelClass } from "./reorder";
import { DraftNumberInput, PendingDraftsContext } from "./DraftNumberInput";
import { ConflictNotice } from "./ConflictNotice";
import { mergeTvSettings, sameValue } from "./merge";
import { useVersionedDocument } from "./useVersionedDocument";
import { UnsavedChangesGuard } from "../UnsavedChangesGuard";
import { ConfirmReview } from "../ConfirmReview";
import { DeviceApplyStatus } from "./DeviceApplyStatus";
import { RankingRulesEditor } from "./RankingRulesEditor";
import { HiddenTitlesEditor } from "./HiddenTitlesEditor";
import { AutoPlayAddonsPicker } from "./AutoPlayAddonsPicker";
import { SubtitlePreview } from "./SubtitlePreview";
import { AppearancePreview } from "./AppearancePreview";
import { HomeLayoutPreview } from "./HomeLayoutPreview";
import { TvSettingsAssistant } from "./TvSettingsAssistant";
import type { compileAutoPlayPattern } from "@fetch/shared/auto-play-pattern";
import { lazyWithRetry } from "../../utils/lazyWithRetry";

// These two match with the TV's own regular expressions (RE2), an engine about as big
// as the rest of this page: fetched when one of them is on screen, not with every TV setting.
const StreamBadgesEditor = lazyWithRetry(() => import("./StreamBadgesEditor").then((m) => ({ default: m.StreamBadgesEditor })));
const AutoPlayPatternEditor = lazyWithRetry(() =>
  import("./AutoPlayPatternEditor").then((m) => ({ default: m.AutoPlayPatternEditor }))
);

type CompilePattern = typeof compileAutoPlayPattern;
const loadCompilePattern = (): Promise<CompilePattern> =>
  import("@fetch/shared/auto-play-pattern").then((m) => m.compileAutoPlayPattern);

/** Holds an editor's place while its code arrives. */
const EditorLoading = ({ className = "" }: { className?: string }) => (
  <p role="status" className={`flex items-center gap-2 text-sm text-ink-mute ${className}`}>
    <DotSpinner size={16} /> Loading…
  </p>
);

const AUTO_PLAY_PATTERN_KEY = "stream_auto_play_regex";

/**
 * Why the document can't be saved as it is, or null: "Regex match" auto-play with a pattern the
 * TV can't run (blank, or syntax its RE2 lacks) would auto-play nothing, with no error on the TV (#1024).
 */
const AUTO_PLAY_PATTERN_BLOCK_MESSAGE = "Fix the auto-play pattern first: it doesn't meet the website's rules for patterns.";

/**
 * The auto-play pattern these edits would save, or null when there is none to check. A pattern
 * that was already saved (`base`) doesn't hold up edits elsewhere; only changing the mode or the
 * pattern does.
 */
const changedAutoPlayPattern = (document: TvSettingsDocument, base: TvSettingsDocument): string | null => {
  if (readTvValue(document, PLAYER_FEATURE, "stream_auto_play_mode") !== "REGEX_MATCH") return null;
  const same = (key: string) => sameValue(readTvValue(document, PLAYER_FEATURE, key), readTvValue(base, PLAYER_FEATURE, key));
  if (same("stream_auto_play_mode") && same(AUTO_PLAY_PATTERN_KEY)) return null;
  const pattern = readTvValue(document, PLAYER_FEATURE, AUTO_PLAY_PATTERN_KEY);
  return typeof pattern === "string" ? pattern : "";
};

/** Why `document` mustn't be saved over `base`, or null: its new auto-play pattern is one the TV can't run. */
export const refuseAutoPlayPattern = async (document: TvSettingsDocument, base: TvSettingsDocument): Promise<string | null> => {
  const pattern = changedAutoPlayPattern(document, base);
  if (pattern === null) return null;
  const compile = await loadCompilePattern().catch(() => null);
  if (!compile) return "Couldn't check the auto-play pattern, so nothing was saved. Try again.";
  return compile(pattern).ok ? null : AUTO_PLAY_PATTERN_BLOCK_MESSAGE;
};

const groupHeading = "text-xs font-semibold";
const switchRow =
  "flex items-center justify-between gap-3 rounded-xl border border-[var(--border)] bg-[var(--surface)] px-4 py-3 cursor-pointer";

/** A field's label, with "TV only" or "Desktop only" by it for a setting one app ignores (#1043). */
function FieldLabel({ field, suffix = "" }: { field: TvSettingField; suffix?: string }) {
  const tag = platformTag(field);
  return (
    <>
      {field.label}
      {suffix}
      {tag && " "}
      {tag && (
        <span
          className="ml-1 inline-block rounded-full border px-1.5 py-px align-middle text-[10px] font-medium leading-tight border-line-strong text-ink-mute"
        >
          {tag}
        </span>
      )}
    </>
  );
}

function FieldHelp({ text }: { text?: string | undefined }) {
  if (!text) return null;
  return (
    <p className="mt-1 text-xs text-ink-mute">
      {text}
    </p>
  );
}

function FieldControl({
  field,
  document,
  addonsProfileId,
  onChange,
}: {
  field: TvSettingField;
  document: TvSettingsDocument;
  /** Whose addons the TV runs for this profile: its own, or the main profile's. */
  addonsProfileId: string;
  onChange: (value: string | boolean | number | string[]) => void;
}) {
  const id = useId();
  const value = readField(document, field);

  switch (field.kind) {
    case "select":
    case "choice": {
      const current = String(value);
      const known = field.options.some((option) => String(option.value) === current);
      return (
        <div>
          <label htmlFor={id} className={labelClass}>
            <FieldLabel field={field} />
          </label>
          <SelectField
            id={id}
            value={current}
            onChange={(e) => onChange(field.kind === "choice" ? Number(e.target.value) : e.target.value)}
            className="w-full rounded-xl px-4 py-2.5 text-sm"
            wrapperClassName="w-full"
            chevronSize={16}
          >
            {/* A value this build doesn't offer (set on a newer TV) stays selectable rather than silently changing. */}
            {!known && <option value={current}>{current}</option>}
            {field.options.map((option) => (
              <option key={String(option.value)} value={String(option.value)}>
                {option.label}
              </option>
            ))}
          </SelectField>
          <FieldHelp text={field.help} />
        </div>
      );
    }
    case "toggle":
      return (
        <div>
          <label htmlFor={id} className={`${switchRow} h-full`}>
            <span className="min-w-0">
              <span className="block text-sm text-ink">
                <FieldLabel field={field} />
              </span>
              {field.help && (
                <span className="mt-0.5 block text-xs text-ink-mute">
                  {field.help}
                </span>
              )}
            </span>
            <input
              id={id}
              type="checkbox"
              role="switch"
              className="switch-control flex-none"
              checked={value as boolean}
              onChange={(e) => onChange(e.target.checked)}
            />
          </label>
        </div>
      );
    case "number":
      return (
        <div>
          <label htmlFor={id} className={labelClass}>
            <FieldLabel field={field} suffix={field.unit ? ` (${field.unit})` : ""} />
          </label>
          <DraftNumberInput
            id={id}
            value={value as number}
            min={field.min}
            max={field.max}
            step={field.step}
            integer={field.numberType !== "float"}
            onCommit={(next) => {
              if (next === null) return;
              // Floats land on the TV's steps (0.5 for the next-episode thresholds).
              onChange(field.numberType === "float" ? Math.round(next / field.step) * field.step : next);
            }}
          />
          <FieldHelp text={field.help} />
        </div>
      );
    case "color": {
      const argb = value as number;
      const transparent = argbAlpha(argb) === 0;
      return (
        <div>
          <span className={labelClass}>
            <FieldLabel field={field} />
          </span>
          <div className="flex items-center gap-3">
            <input
              id={id}
              type="color"
              aria-label={field.label}
              value={argbToHex(argb)}
              onChange={(e) => onChange(hexToArgb(e.target.value, transparent ? 0xff : argbAlpha(argb)))}
              className="h-9 w-14 cursor-pointer rounded-lg border border-line-strong bg-page-1"
            />
            <label className="flex items-center gap-2 text-xs text-ink-dim">
              <input
                type="checkbox"
                checked={transparent}
                onChange={(e) => onChange(hexToArgb(argbToHex(argb), e.target.checked ? 0 : 0xff))}
              />
              Transparent
            </label>
          </div>
          <FieldHelp text={field.help} />
        </div>
      );
    }
    case "multi": {
      const selected = value as string[];
      if (field.key === AUTO_PLAY_ADDONS_KEY) {
        return (
          <AutoPlayAddonsPicker
            profileId={addonsProfileId}
            label={field.label}
            help={field.help}
            selected={selected}
            onChange={(next) => onChange(next)}
          />
        );
      }
      return (
        <fieldset className="sm:col-span-2">
          <legend className={labelClass}>
            <FieldLabel field={field} />
          </legend>
          <div className="flex flex-wrap gap-x-4 gap-y-2">
            {field.options.map((option) => (
              <label key={option.value} className="flex items-center gap-2 text-sm text-ink">
                <input
                  type="checkbox"
                  checked={selected.includes(option.value)}
                  onChange={(e) =>
                    onChange(e.target.checked ? [...selected, option.value] : selected.filter((v) => v !== option.value))
                  }
                />
                {option.label}
              </label>
            ))}
          </div>
          <FieldHelp text={field.help} />
        </fieldset>
      );
    }
    case "text":
      if (field.key === AUTO_PLAY_PATTERN_KEY) {
        return (
          <ErrorBoundary variant="section" name="the pattern editor">
            <Suspense fallback={<EditorLoading className="min-h-64 sm:col-span-2" />}>
              <AutoPlayPatternEditor
                label={field.label}
                value={value as string}
                placeholder={field.placeholder}
                onChange={(next) => onChange(next)}
              />
            </Suspense>
          </ErrorBoundary>
        );
      }
      return (
        <div className="sm:col-span-2">
          <label htmlFor={id} className={labelClass}>
            <FieldLabel field={field} />
          </label>
          <input
            id={id}
            type="text"
            value={value as string}
            placeholder={field.placeholder}
            spellCheck={false}
            autoCapitalize="off"
            onChange={(e) => onChange(e.target.value)}
            className={`${inputClass} font-mono`}
          />
          <FieldHelp text={field.help} />
        </div>
      );
    case "palette": {
      const colors = readPalette(value as string, field.count);
      return (
        <fieldset>
          <legend className={labelClass}>
            <FieldLabel field={field} />
          </legend>
          <div className="flex items-center gap-3">
            {colors.map((color, index) => (
              <input
                key={index}
                type="color"
                aria-label={`${field.label}: colour ${index + 1}`}
                value={color}
                onChange={(e) => onChange(encodePalette(colors.map((c, i) => (i === index ? e.target.value : c))))}
                className="h-9 w-14 cursor-pointer rounded-lg border border-line-strong bg-page-1"
              />
            ))}
            <span
              aria-hidden="true"
              className="h-9 flex-1 rounded-lg"
              style={{ background: `linear-gradient(90deg, ${colors.join(", ")})` }}
            />
          </div>
          <FieldHelp text={field.help} />
        </fieldset>
      );
    }
  }
}

/**
 * A field with, while it differs from the TV's default, a "Changed" mark and a
 * button that puts the default back (#1047). The reset is an ordinary edit:
 * nothing is saved until Save.
 */
function FieldWithReset({
  field,
  document,
  children,
  onReset,
}: {
  field: TvSettingField;
  document: TvSettingsDocument;
  children: ReactNode;
  onReset: () => void;
}) {
  const changed = !isFieldDefault(document, field);
  // Sets and text span both columns; the wrapper is the grid item, so it carries the span.
  const wide = field.kind === "multi" || field.kind === "text";
  return (
    <div className={`grid grid-rows-[1fr_auto] ${wide ? "sm:col-span-2" : ""}`}>
      {children}
      {changed && (
        <div className="mt-1 flex items-center gap-2 text-xs text-ink-mute">
          <span aria-hidden="true" className="inline-block h-1.5 w-1.5 rounded-full [background:var(--accent)]" />
          <span>Changed from the TV&apos;s default</span>
          <button
            type="button"
            onClick={onReset}
            aria-label={`Reset ${field.label} to default`}
            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 underline-offset-2 hover:underline text-ink-dim"
          >
            <RotateCcw size={12} /> Reset
          </button>
        </div>
      )}
    </div>
  );
}

/** What each page of TV settings says it covers, under its title. */
const SECTION_INTRO: Record<TvSettingSectionId, string> = {
  appearance: "The TV's colours, font and settings mode.",
  layout: "How Home, posters, Continue Watching and detail pages look on the TV.",
  playback: "Auto-play, the next episode, the player's controls and audio.",
  subtitles: "Which subtitles the TV picks, and how they look.",
  streams: "How the TV ranks streams and what the stream list shows.",
  content: "Where the TV gets extra details and recommendations from.",
};

/**
 * One page of the TV's settings for one profile, as forms. Only settings that
 * mean the same on every TV are here — the ones the TV syncs; the TV applies
 * them as soon as it next syncs, without a restart. Everything else in the
 * document is carried through a save as it was, so a newer TV's settings
 * survive an edit from here.
 *
 * Fields the TV only shows in Advanced mode are hidden here too until "Show
 * advanced settings" is on, which starts on when the profile's TV is in
 * Advanced mode; fields that only matter while another is set (pure-black
 * surfaces without AMOLED) appear with it.
 */
export function TvSettingsForm({
  section = "playback",
  profile,
  addonsProfileId,
}: {
  section?: TvSettingSectionId;
  /**
   * Whose settings to edit, by path id. Left out, the open profile's: what
   * every page but Ask a helper wants. Ask a helper names the TV's profile,
   * which belongs to someone else's account and is never the open one (and
   * whose page can stand outside the profile provider altogether).
   */
  profile?: { id: string; name: string } | undefined;
  /**
   * Where that profile's addons are kept, when not with it: Ask a helper's TV
   * profile may run the main profile's. Left out, the profile's own.
   */
  addonsProfileId?: string | undefined;
}) {
  return profile ? (
    <TvSettingsFormFor section={section} profile={profile} addonsProfileId={addonsProfileId} />
  ) : (
    <ActiveProfileTvSettingsForm section={section} />
  );
}

function ActiveProfileTvSettingsForm({ section }: { section: TvSettingSectionId }) {
  const { profile } = useTvProfile();
  // The AI assistant asks this account's own provider: not offered on Ask a helper's page.
  return <TvSettingsFormFor section={section} profile={profile} assistant />;
}

function TvSettingsFormFor({
  section,
  profile,
  addonsProfileId,
  assistant = false,
}: {
  section: TvSettingSectionId;
  profile: { id: string; name: string } | null;
  addonsProfileId?: string | undefined;
  /** Offer the AI assistant for display settings (#1648). */
  assistant?: boolean;
}) {
  const profileId = profile?.id ?? null;

  const {
    doc: document,
    base,
    version,
    updatedAt,
    loadedAt,
    edits,
    loading,
    loadError,
    saving,
    saveError,
    saved,
    dirty,
    conflict,
    change,
    changeSince,
    save,
    reload,
    resolveConflict,
  } = useVersionedDocument<TvSettingsDocument>({
    resetKey: profileId,
    enabled: profileId !== null,
    initial: {},
    load: async () => {
      const result = await api.getTvSettings(profileId!);
      return { doc: result.settings, version: result.version, updatedAt: result.updatedAt };
    },
    save: async (settings, at) => {
      const result = await api.saveTvSettings(profileId!, settings, at);
      return { doc: result.settings, version: result.version, updatedAt: result.updatedAt };
    },
    merge: mergeTvSettings,
    loadErrorMessage: "Couldn't load the TV's settings.",
    saveErrorMessage: "Couldn't save the TV's settings.",
    // A merge with another device's save can combine two valid edits into a pattern the TV can't run.
    refuse: refuseAutoPlayPattern,
  });
  // Until the check has loaded, Save stays on: `refuse` checks again before anything is sent.
  const changedPattern = changedAutoPlayPattern(document, base);
  const checksPattern = changedPattern !== null;
  const [compilePattern, setCompilePattern] = useState<CompilePattern | null>(null);
  useEffect(() => {
    if (!checksPattern) return;
    void loadCompilePattern().then(
      (compile) => setCompilePattern(() => compile),
      () => {}
    );
  }, [checksPattern]);
  const patternBlocksSave = changedPattern !== null && compilePattern !== null && !compilePattern(changedPattern).ok;
  /** Null until the person picks: then it follows the TV's mode. */
  const [showAdvancedChoice, setShowAdvancedChoice] = useState<boolean | null>(null);
  // Numbers typed but not yet applied (they apply on blur or Enter) count as unsaved.
  const [pendingDrafts, setPendingDrafts] = useState<ReadonlySet<string>>(() => new Set());
  const reportDraft = useCallback((id: string, pending: boolean) => {
    setPendingDrafts((current) => {
      if (current.has(id) === pending) return current;
      const next = new Set(current);
      if (pending) next.add(id);
      else next.delete(id);
      return next;
    });
  }, []);
  const advancedId = useId();
  const [confirmingReset, setConfirmingReset] = useState(false);

  // The mode as the TV reads it: an unset mode on a profile that set up Home reads as Advanced.
  const tvMode = readSetting(document, EXPERIENCE_FEATURE, "mode");
  const showAdvanced = showAdvancedChoice ?? tvMode === "ADVANCED";
  const sectionGroups = TV_SETTING_GROUPS.filter((group) => group.section === section);
  const hasAdvanced = sectionGroups.some((group) => group.fields.some((field) => field.advanced));
  const visibleByGroup = sectionGroups.map((group) => ({
    group,
    fields: group.fields.filter((field) => isFieldVisible(document, field)),
  }));
  const hiddenCount = showAdvanced
    ? 0
    : visibleByGroup.reduce((count, { fields }) => count + fields.filter((field) => field.advanced).length, 0);
  const sectionAtDefaults = sectionGroups.every((group) => group.fields.every((field) => isFieldDefault(document, field)));
  const groups = visibleByGroup.map(({ group, fields }) => ({
    group,
    fields: showAdvanced ? fields : fields.filter((field) => !field.advanced),
  }));

  if (!profileId) {
    return (
      <p className="text-sm text-ink-dim">
        Choose a profile to edit its TV settings.
      </p>
    );
  }

  if (loading) {
    return (
      <div className="flex items-center gap-2 text-sm text-ink-dim">
        <DotSpinner size={16} /> Loading TV settings…
      </div>
    );
  }

  if (loadError) {
    return (
      <p role="alert" className="flex items-center gap-2 text-sm text-danger">
        <AlertCircle size={16} /> {loadError}
      </p>
    );
  }

  return (
    <PendingDraftsContext.Provider value={reportDraft}>
    <div className="space-y-6">
      <p className="text-sm leading-relaxed text-ink-dim">
        {SECTION_INTRO[section]} These follow {profile?.name ? `${profile.name}` : "this profile"} to every TV. Ones
        that depend on the TV itself, like refresh-rate matching and audio passthrough, stay on each TV.
        {version === 0 && " Nothing has been synced from a TV yet, so these show the TV's defaults."}
      </p>

      {hasAdvanced && (
        <label htmlFor={advancedId} className={switchRow}>
          <span className="min-w-0">
            <span className="block text-sm font-medium text-ink">
              Show advanced settings
            </span>
            <span className="mt-0.5 block text-xs text-ink-mute">
              {hiddenCount > 0
                ? `${hiddenCount} more ${hiddenCount === 1 ? "setting" : "settings"} the TV shows in Advanced mode.`
                : "Every setting on this page is showing."}
            </span>
          </span>
          <input
            id={advancedId}
            type="checkbox"
            role="switch"
            className="switch-control flex-none"
            checked={showAdvanced}
            onChange={(e) => setShowAdvancedChoice(e.target.checked)}
          />
        </label>
      )}

      {/* At the top, by the Home and Posters fields it follows most. */}
      {assistant && (section === "appearance" || section === "layout") && (
        <TvSettingsAssistant profileId={profileId} document={document} disabled={saving} onChange={change} />
      )}

      {section === "layout" && (
        <section className="space-y-3" aria-labelledby="tv-settings-layout-preview">
          <h4 id="tv-settings-layout-preview" className={`${groupHeading} text-ink-mute`}>
            Preview
          </h4>
          <HomeLayoutPreview document={document} profileId={profileId} />
        </section>
      )}

      {groups.map(({ group, fields }) =>
        fields.length === 0 ? null : (
          <section key={group.id} className="space-y-3" aria-labelledby={`tv-settings-${group.id}`}>
            <div>
              <h4 id={`tv-settings-${group.id}`} className={`${groupHeading} text-ink-mute`}>
                {group.title}
              </h4>
              {group.help && (
                <p className="mt-1 text-xs text-ink-mute">
                  {group.help}
                </p>
              )}
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              {fields.map((field) => (
                <FieldWithReset
                  key={`${field.feature}.${field.key}`}
                  field={field}
                  document={document}
                  onReset={() => change((current) => withFieldDefault(current, field))}
                >
                  <FieldControl
                    field={field}
                    document={document}
                    addonsProfileId={addonsProfileId ?? profileId}
                    onChange={(value) => change(withField(document, field, value))}
                  />
                </FieldWithReset>
              ))}
            </div>
          </section>
        )
      )}

      {sectionGroups.length > 0 &&
        (confirmingReset ? (
          <ConfirmReview
            className="space-y-3 rounded-xl border p-3"
            label="Reset this page to defaults?"
            message={
              <>
                Put every setting on this page back to the TV&apos;s default, hidden and advanced ones included?
                {section === "streams" && " Ranking rules and stream badges aren't changed."}
                {section === "content" && " Not interested titles aren't changed."} Nothing is saved until you press
                Save settings.
              </>
            }
            confirmLabel="Reset to defaults"
            icon={<RotateCcw size={14} />}
            tone="primary"
            onConfirm={() => {
              change((current) => withGroupsDefault(current, sectionGroups));
              setConfirmingReset(false);
            }}
            onCancel={() => setConfirmingReset(false)}
          />
        ) : (
          <div>
            <button
              type="button"
              className="btn-secondary btn-sm disabled:opacity-50"
              disabled={sectionAtDefaults}
              onClick={() => setConfirmingReset(true)}
            >
              <RotateCcw size={14} /> Reset this page to defaults
            </button>
          </div>
        ))}

      {section === "appearance" && (
        <section className="space-y-3" aria-labelledby="tv-settings-appearance-preview">
          <h4 id="tv-settings-appearance-preview" className={`${groupHeading} text-ink-mute`}>
            Preview
          </h4>
          <AppearancePreview document={document} />
        </section>
      )}

      {section === "subtitles" && (
        <section className="space-y-3" aria-labelledby="tv-settings-subtitle-preview">
          <h4 id="tv-settings-subtitle-preview" className={`${groupHeading} text-ink-mute`}>
            Preview
          </h4>
          <SubtitlePreview document={document} />
        </section>
      )}

      {section === "content" && (
        <section className="space-y-3" aria-labelledby="tv-settings-hidden-titles">
          <div>
            <h4 id="tv-settings-hidden-titles" className={`${groupHeading} text-ink-mute`}>
              Not interested
            </h4>
            <p className="mt-1 text-xs text-ink-mute">
              Titles this profile hid with "Not interested" on the TV. Restoring one lets the TV suggest it again.
            </p>
          </div>
          <HiddenTitlesEditor
            document={document}
            onRestore={(key) => changeSince(edits, (current) => withRestoredTitle(current, key))}
          />
        </section>
      )}

      {section === "streams" && (
        <section className="space-y-3" aria-labelledby="tv-settings-ranking">
          <div>
            <h4 id="tv-settings-ranking" className={`${groupHeading} text-ink-mute`}>
              Best match ranking
            </h4>
            <p className="mt-1 text-xs text-ink-mute">
              How the TV orders streams, and which it picks when auto-play is set to the best match.
            </p>
          </div>
          <RankingRulesEditor
            key={loadedAt}
            profileId={profileId}
            rules={readRankingRules(document)}
            onChange={(rules) => changeSince(edits, (current) => withRankingRules(current, rules))}
          />
        </section>
      )}

      <UnsavedChangesGuard when={dirty || pendingDrafts.size > 0} />
      {section === "streams" && (
        <section className="space-y-3" aria-labelledby="tv-settings-badges">
          <div>
            <h4 id="tv-settings-badges" className={`${groupHeading} text-ink-mute`}>
              Stream badges
            </h4>
            <p className="mt-1 text-xs text-ink-mute">
              Pictures on each stream for what its name says: 4K, HDR, Atmos and the like.
            </p>
          </div>
          {/* Their own boundaries: an editor that fails to arrive mustn't take the unsaved settings with it. */}
          <ErrorBoundary variant="section" name="the badge editor">
            <Suspense fallback={<EditorLoading className="min-h-40" />}>
              <StreamBadgesEditor
                key={loadedAt}
                rules={readBadgeRules(document)}
                onChange={(update) => changeSince(edits, (current) => withBadgeRules(current, update(readBadgeRules(current))))}
                placement={String(readTvValue(document, STREAM_BADGE_FEATURE, "stream_badge_placement") ?? "BOTTOM")}
                showFileSize={readTvValue(document, STREAM_BADGE_FEATURE, "show_file_size_badges") !== false}
                showAddon={readTvValue(document, STREAM_BADGE_FEATURE, "show_addon_logo") !== false}
              />
            </Suspense>
          </ErrorBoundary>
        </section>
      )}

      <div
        className={`flex flex-wrap items-center gap-2 ${dirty ? "sticky bottom-3 z-10 rounded-2xl border p-3 shadow-e1" : ""} ${dirty ? "border-line-strong" : ""} ${dirty ? "bg-surface-strong" : ""}`}
      >
        <button
          type="button"
          onClick={() => void save()}
          disabled={saving || !dirty || patternBlocksSave}
          className="btn-primary disabled:opacity-50"
        >
          {saving ? <DotSpinner size={16} /> : <Check size={16} />} Save settings
        </button>
        {dirty && (
          <button type="button" onClick={reload} disabled={saving} className="btn-secondary disabled:opacity-50">
            <RotateCcw size={16} /> Discard changes
          </button>
        )}
        {dirty && patternBlocksSave && <span className="text-xs text-danger">{AUTO_PLAY_PATTERN_BLOCK_MESSAGE}</span>}
        <span aria-live="polite" className="text-xs text-success">
          {saved && !dirty ? "Saved. The TV picks this up within a minute while this profile is open in Fetch." : ""}
        </span>
      </div>
      <DeviceApplyStatus profileId={profileId} updatedAt={updatedAt} />

      {conflict && (
        <ConflictNotice
          subject="These settings were"
          labels={conflict.labels}
          disabled={saving}
          onResolve={(prefer) => void resolveConflict(prefer)}
        />
      )}
      {saveError && (
        <p role="alert" className="flex items-center gap-2 text-sm text-danger">
          <AlertCircle size={16} /> {saveError}
        </p>
      )}
    </div>
    </PendingDraftsContext.Provider>
  );
}
