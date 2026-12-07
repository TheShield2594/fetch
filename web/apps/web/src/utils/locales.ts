/**
 * Every region and language Settings → Preferences offers (#1171).
 *
 * The API takes any `xx` / `xx-XX` language and any two-letter region
 * (`routes/settings.ts`), but nothing in `Intl` can list the codes, so they
 * are kept here: ISO 3166-1 alpha-2 regions and ISO 639-1 languages. Labels
 * come from `Intl.DisplayNames`, in the browser's own language.
 */

/** ISO 3166-1 alpha-2: every assigned country and territory code. */
export const REGION_CODES: readonly string[] = `
  AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ
  BL BM BN BO BQ BR BS BT BV BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR
  CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR
  GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU
  ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW KY KZ
  LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ
  MR MS MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF
  PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI
  SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR
  TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE YT ZA ZM ZW
`.trim().split(/\s+/);

/** ISO 639-1: every two-letter language code. */
export const LANGUAGE_CODES: readonly string[] = `
  aa ab ae af ak am an ar as av ay az ba be bg bi bm bn bo br bs ca ce ch co
  cr cs cu cv cy da de dv dz ee el en eo es et eu fa ff fi fj fo fr fy ga gd
  gl gn gu gv ha he hi ho hr ht hu hy hz ia id ie ig ii ik io is it iu ja jv
  ka kg ki kj kk kl km kn ko kr ks ku kv kw ky la lb lg li ln lo lt lu lv mg
  mh mi mk ml mn mr ms mt my na nb nd ne ng nl nn no nr nv ny oc oj om or os
  pa pi pl ps pt qu rm rn ro ru rw sa sc sd se sg si sk sl sm sn so sq sr ss
  st su sv sw ta te tg th ti tk tl tn to tr ts tt tw ty ug uk ur uz ve vi vo
  wa wo xh yi yo za zh zu
`.trim().split(/\s+/);

/**
 * Language and region together, which TMDB prefers where it has them. These
 * keep the names they had when they were the whole list.
 */
export const REGIONAL_LANGUAGES: readonly { code: string; label: string }[] = [
  { code: "en-US", label: "English (US)" },
  { code: "en-GB", label: "English (UK)" },
  { code: "es-ES", label: "Spanish" },
  { code: "fr-FR", label: "French" },
  { code: "de-DE", label: "German" },
  { code: "it-IT", label: "Italian" },
  { code: "pt-BR", label: "Portuguese (Brazil)" },
  { code: "pt-PT", label: "Portuguese (Portugal)" },
  { code: "ja-JP", label: "Japanese" },
  { code: "ko-KR", label: "Korean" },
  { code: "zh-CN", label: "Chinese (Simplified)" },
  { code: "zh-TW", label: "Chinese (Traditional)" },
  { code: "ru-RU", label: "Russian" },
  { code: "ar-SA", label: "Arabic" },
  { code: "hi-IN", label: "Hindi" },
  { code: "nl-NL", label: "Dutch" },
  { code: "sv-SE", label: "Swedish" },
  { code: "pl-PL", label: "Polish" },
  { code: "tr-TR", label: "Turkish" },
  { code: "th-TH", label: "Thai" },
];

export interface LocaleOption {
  code: string;
  label: string;
}

function displayName(type: "region" | "language", code: string): string {
  try {
    return new Intl.DisplayNames(undefined, { type }).of(code) ?? code;
  } catch {
    // An old browser without DisplayNames, or a code it refuses.
    return code;
  }
}

/** "Norway" for `NO`, or the code itself where the browser has no name. */
export function regionLabel(code: string): string {
  return displayName("region", code);
}

/** "Norwegian" for `no`, or the code itself where the browser has no name. */
export function languageLabel(code: string): string {
  return displayName("language", code);
}

const byLabel = (a: LocaleOption, b: LocaleOption) => a.label.localeCompare(b.label) || a.code.localeCompare(b.code);

/** Every region, by name. */
export function regionOptions(): LocaleOption[] {
  return REGION_CODES.map((code) => ({ code, label: regionLabel(code) })).sort(byLabel);
}

/** The regional languages, then every plain language code, all by name. */
export function languageOptions(): LocaleOption[] {
  return [
    ...REGIONAL_LANGUAGES,
    ...LANGUAGE_CODES.map((code) => ({ code, label: languageLabel(code) })),
  ].sort(byLabel);
}

/**
 * The options whose name or code contains `query`, keeping `keep` (the saved
 * value) so the select never shows something other than what is saved. A
 * saved code not in the list at all is added, by its code.
 */
export function filterLocaleOptions(options: LocaleOption[], query: string, keep: string): LocaleOption[] {
  const q = query.trim().toLowerCase();
  const matches = q
    ? options.filter((o) => o.code === keep || o.label.toLowerCase().includes(q) || o.code.toLowerCase().includes(q))
    : options;
  return matches.some((o) => o.code === keep) ? matches : [{ code: keep, label: keep }, ...matches];
}
