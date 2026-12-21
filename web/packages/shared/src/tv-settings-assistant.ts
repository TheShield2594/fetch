import {
  TV_SETTING_GROUPS,
  readField,
  withField,
  type TvSettingField,
  type TvSettingsDocument,
} from "./tv-settings.js";

/**
 * The TV display settings an AI may suggest from a request in plain words
 * (#1648), and the checks its answer goes through. Shared by the API, which
 * asks the provider and drops anything not allowed, and the website, which
 * applies what is left as an unsaved edit.
 *
 * Only display settings are offered: the colour theme, accessibility, Home,
 * posters, the focused card, Continue Watching's look, detail pages and
 * trailers. Never playback, subtitles, streams, sync, accounts or anything
 * docs/architecture/watch-sync.md governs (Continue Watching's order and what
 * it includes, Next Up). Each value must be one the website's own form offers:
 * an option of a select, a whole step of a number within its range.
 */

/** The groups of `TV_SETTING_GROUPS` whose fields may be suggested. */
const ASSISTANT_GROUPS: ReadonlySet<string> = new Set([
  "theme",
  "accessibility",
  "home",
  "posters",
  "focused-card",
  "continue-watching",
  "detail",
  "trailers",
]);

/**
 * Keys in those groups that stay out: Continue Watching's order and what it
 * lists are watch-sync rules, and where details come from isn't display.
 */
const NEVER_SUGGESTED: ReadonlySet<string> = new Set([
  "layout_settings.continue_watching_sort_mode",
  "layout_settings.show_unaired_next_up",
  "layout_settings.next_up_from_furthest_episode",
  "layout_settings.prefer_external_meta_addon_detail",
]);

/** Kinds whose values can be checked against a fixed set or range. Text, colours and sets are left to the form. */
type SuggestableField = Extract<TvSettingField, { kind: "toggle" | "select" | "choice" | "number" }>;
export type AssistantSettingField = SuggestableField & { id: string };
export type AssistantSettingValue = string | number | boolean;
export type AssistantSettingChange = { id: string; value: AssistantSettingValue };

export const assistantFieldId = (field: Pick<TvSettingField, "feature" | "key">): string => `${field.feature}.${field.key}`;

const isSuggestable = (field: TvSettingField): field is SuggestableField =>
  field.kind === "toggle" || field.kind === "select" || field.kind === "choice" || field.kind === "number";

export const TV_SETTINGS_ASSISTANT_FIELDS: readonly AssistantSettingField[] = TV_SETTING_GROUPS.filter((group) =>
  ASSISTANT_GROUPS.has(group.id)
).flatMap((group) =>
  group.fields
    .filter(isSuggestable)
    .map((field) => ({ ...field, id: assistantFieldId(field) }))
    .filter((field) => !NEVER_SUGGESTED.has(field.id))
);

const FIELDS_BY_ID = new Map(TV_SETTINGS_ASSISTANT_FIELDS.map((field) => [field.id, field]));

export const assistantField = (id: string): AssistantSettingField | undefined => FIELDS_BY_ID.get(id);

/**
 * `value` as `field` would store it, or undefined when the form couldn't set
 * it: a select's option, a choice's number, a boolean, a number within range on
 * a whole step. Numbers sent as strings ("8") and booleans as "true" are read.
 */
export const checkAssistantValue = (field: AssistantSettingField, value: unknown): AssistantSettingValue | undefined => {
  switch (field.kind) {
    case "toggle":
      if (typeof value === "boolean") return value;
      if (value === "true" || value === "false") return value === "true";
      return undefined;
    case "select": {
      if (typeof value !== "string") return undefined;
      const option = field.options.find((o) => o.value === value) ?? field.options.find((o) => o.value.toLowerCase() === value.trim().toLowerCase());
      return option?.value;
    }
    case "choice": {
      const number = typeof value === "string" ? Number(value) : value;
      if (typeof number !== "number" || !Number.isFinite(number)) return undefined;
      return field.options.some((o) => o.value === number) ? number : undefined;
    }
    case "number": {
      const number = typeof value === "string" ? Number(value) : value;
      if (typeof number !== "number" || !Number.isFinite(number) || number < field.min || number > field.max) return undefined;
      const steps = (number - field.min) / field.step;
      if (Math.abs(steps - Math.round(steps)) > 1e-9) return undefined;
      return field.numberType === "float" ? number : Math.round(number);
    }
  }
};

/** What the prompt tells the model about each setting: its id, name, current value and allowed values. */
export const describeAssistantSettings = (document: TvSettingsDocument) =>
  TV_SETTINGS_ASSISTANT_FIELDS.map((field) => ({
    id: field.id,
    label: field.label,
    ...(field.help ? { help: field.help } : {}),
    current: readField(document, field),
    allowed:
      field.kind === "toggle"
        ? [true, false]
        : field.kind === "number"
          ? `${field.min} to ${field.max}${field.step !== 1 ? ` in steps of ${field.step}` : ""}${field.unit ? ` (${field.unit})` : ""}`
          : field.options.map((option) => ({ value: option.value, label: option.label })),
  }));

/**
 * The model's `changes`, cut to what may be suggested: known ids only, each
 * once, with a value the form allows that differs from `document`'s. Anything
 * else is dropped and counted, never guessed at.
 */
export const readAssistantChanges = (
  document: TvSettingsDocument,
  changes: unknown
): { changes: AssistantSettingChange[]; dropped: number } => {
  if (!Array.isArray(changes)) return { changes: [], dropped: 0 };
  const kept: AssistantSettingChange[] = [];
  const seen = new Set<string>();
  let dropped = 0;
  for (const entry of changes as unknown[]) {
    const item = entry as { id?: unknown; value?: unknown } | null;
    const field = typeof item?.id === "string" ? assistantField(item.id.trim()) : undefined;
    const value = field ? checkAssistantValue(field, item?.value) : undefined;
    if (!field || value === undefined || seen.has(field.id)) {
      dropped++;
      continue;
    }
    seen.add(field.id);
    if (readField(document, field) === value) continue;
    kept.push({ id: field.id, value });
  }
  return { changes: kept, dropped };
};

/** `document` with `changes` set as the form would set them; unknown ids and values it wouldn't take are skipped. */
export const applyAssistantChanges = (document: TvSettingsDocument, changes: readonly AssistantSettingChange[]): TvSettingsDocument =>
  changes.reduce((doc, change) => {
    const field = assistantField(change.id);
    const value = field ? checkAssistantValue(field, change.value) : undefined;
    return field && value !== undefined ? withField(doc, field, value) : doc;
  }, document);

/** Each changed setting's value in `document`, to put back with Undo. */
export const currentAssistantValues = (document: TvSettingsDocument, ids: readonly string[]): AssistantSettingChange[] =>
  ids.flatMap((id) => {
    const field = assistantField(id);
    return field ? [{ id, value: readField(document, field) as AssistantSettingValue }] : [];
  });
