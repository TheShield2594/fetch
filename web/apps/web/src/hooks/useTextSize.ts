import { applyBrowserSetting, type BrowserSetting, useBrowserSetting } from "./useBrowserSetting";
import { storageKeys } from "../utils/cacheKeys";

/**
 * Text size (#1328): Default, Large or Larger, per browser — like reduce
 * motion and higher contrast it belongs to the person at this screen, not to
 * a profile. Stored as `fetch:text-size` and applied as
 * `<html data-text-size="large|larger">` (absent for Default), which index.css
 * turns into a root font size of 112.5% or 125%; public/theme-init.js sets it
 * before the first paint. Settings → Appearance's handle on it, and nothing
 * else reads it, so it stays off the app shell.
 */
export type TextSize = "default" | "large" | "larger";

export const TEXT_SIZE_OPTIONS: { value: TextSize; label: string }[] = [
  { value: "default", label: "Default" },
  { value: "large", label: "Large" },
  { value: "larger", label: "Larger" },
];

const TEXT_SIZE: BrowserSetting<TextSize> = {
  storageKey: storageKeys.textSize,
  attribute: "data-text-size",
  values: ["default", "large", "larger"],
};

/** Applies a size to `<html>`. Mirrored in public/theme-init.js. */
export const applyTextSize = (size: TextSize) => applyBrowserSetting(TEXT_SIZE, size);

export const useTextSize = () => useBrowserSetting(TEXT_SIZE);
