import i18n from "i18next";
import { initReactI18next } from "react-i18next";
import en from "./en.json";
import { storageKeys } from "../utils/cacheKeys";

/*
 * The website's words, phase 1 (#1175): the shell — the rail, the top bar, the
 * tab bar and the profile menu. Everything else is still inline English, moved
 * over page by page later.
 *
 * Which language: the reader's own choice in Settings → Appearance, kept in
 * this browser, or else the browser's first preferred language, or else
 * English. Only English ships, so every choice resolves to English for now,
 * but the choosing is real: adding a catalogue is all a language needs.
 *
 * No detector or backend plugin: the catalogue is small and imported here, so
 * it is on the page before the first render, and the detection is a few lines
 * below rather than a package.
 *
 * Keys are written `t("shell.sidebar.pinOpen")`: each top-level key of a
 * catalogue is a namespace (`shell` today), and the namespace separator is the
 * same dot as the key separator — i18next reads the first segment as a
 * namespace when it names one.
 */

/** Where the reader's choice is kept. Per browser, like text size and contrast. */
export const UI_LANGUAGE_KEY = storageKeys.uiLanguage;

/** The languages that ship, as Appearance offers them. Names in their own language. */
export const UI_LANGUAGES = [{ code: "en", name: "English" }] as const;

const NAMESPACES = Object.keys(en);

/** The reader's choice, or null to follow the browser. */
export function uiLanguageOverride(): string | null {
  try {
    return window.localStorage.getItem(UI_LANGUAGE_KEY) || null;
  } catch {
    return null;
  }
}

/** The browser's preferred language, or English where it doesn't say. */
export function browserLanguage(): string {
  if (typeof navigator === "undefined") return "en";
  return navigator.languages?.[0] ?? navigator.language ?? "en";
}

/** The language asked for: the override, else the browser's. Not necessarily one that ships. */
export function preferredLanguage(): string {
  return uiLanguageOverride() ?? browserLanguage();
}

/**
 * `<html lang>` says what the page is written in, so it follows the language
 * the text resolved to rather than the one asked for: a French browser reading
 * English text should be read out as English.
 */
function syncDocumentLanguage() {
  if (typeof document === "undefined") return;
  document.documentElement.lang = i18n.resolvedLanguage ?? i18n.language ?? "en";
}

/**
 * Saves the reader's choice (null: follow the browser) and switches to it
 * without a reload; every `useTranslation` re-renders on the change.
 */
export async function setUiLanguageOverride(code: string | null): Promise<void> {
  try {
    if (code) window.localStorage.setItem(UI_LANGUAGE_KEY, code);
    else window.localStorage.removeItem(UI_LANGUAGE_KEY);
  } catch {
    // Storage refused (private mode, quota): the switch still applies to this visit.
  }
  await i18n.changeLanguage(preferredLanguage());
}

i18n.on("languageChanged", syncDocumentLanguage);

void i18n.use(initReactI18next).init({
  resources: { en },
  lng: preferredLanguage(),
  fallbackLng: "en",
  ns: NAMESPACES,
  defaultNS: "shell",
  nsSeparator: ".",
  keySeparator: ".",
  // React escapes what it renders; escaping here too would show `&amp;`.
  interpolation: { escapeValue: false },
  // The resources are inline, so there is nothing to wait for.
  initAsync: false,
  returnNull: false,
});

syncDocumentLanguage();

export { i18n };
