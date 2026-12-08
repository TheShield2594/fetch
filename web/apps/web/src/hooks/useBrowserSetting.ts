import { useState } from "react";

/**
 * A per-browser Appearance choice that lives on `<html>` as an attribute
 * (#1327 reduce motion, #1328 text size). Stored in localStorage under
 * `storageKey`, and applied as `attribute` — absent for the default value —
 * which public/theme-init.js also sets from storage before the first paint.
 *
 * The current value is read back from the attribute rather than storage: that
 * is what this visit is using, and it holds even when the browser refused to
 * save the choice.
 */
export type BrowserSetting<T extends string> = {
  storageKey: string;
  attribute: string;
  /** Every value, the default first. */
  values: readonly T[];
  /** Runs after the attribute changes, for readers that need telling. */
  onApply?: () => void;
};

export function readBrowserSetting<T extends string>({ attribute, values }: BrowserSetting<T>): T {
  const applied = document.documentElement.getAttribute(attribute);
  return values.find((value) => value === applied) ?? (values[0] as T);
}

/** Applies a value to `<html>`. Mirrored in public/theme-init.js. */
export function applyBrowserSetting<T extends string>(setting: BrowserSetting<T>, value: T): void {
  if (value === setting.values[0]) document.documentElement.removeAttribute(setting.attribute);
  else document.documentElement.setAttribute(setting.attribute, value);
  setting.onApply?.();
}

export function useBrowserSetting<T extends string>(setting: BrowserSetting<T>) {
  const [value, setValue] = useState<T>(() => readBrowserSetting(setting));

  const choose = (next: T) => {
    setValue(next);
    try {
      window.localStorage.setItem(setting.storageKey, next);
    } catch {
      // Not persisted; it still applies for this visit.
    }
    applyBrowserSetting(setting, next);
  };

  return [value, choose] as const;
}
