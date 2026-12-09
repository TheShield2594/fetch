import { useState } from "react";
import { Download } from "lucide-react";
import { ThemePicker } from "../ThemePicker";
import { SelectField } from "../SelectField";
import { MANUAL_INSTALL_HINT, useInstallOffer } from "../../hooks/useInstallOffer";
import { CONTRAST_OPTIONS, type ContrastChoice, useContrast } from "../../hooks/useContrast";
import { MOTION_OPTIONS, type MotionChoice, useMotionPreference } from "../../hooks/useMotionPreference";
import { TEXT_SIZE_OPTIONS, useTextSize } from "../../hooks/useTextSize";
import { SegmentedControl } from "../SegmentedControl";
import {
  WEEK_START_OPTIONS,
  setWeekStartOverride,
  weekStartOverride,
  type WeekStartOverride,
} from "../../utils/weekStart";
import { setUiLanguageOverride, UI_LANGUAGES, uiLanguageOverride } from "../../i18n";

/** The Language select's value for "no override": follow the browser's own list. */
const MATCH_BROWSER = "browser";

/**
 * Settings → Appearance: the theme, text size, higher contrast, reduce motion,
 * the week's first day, and installing the app.
 *
 * The theme picker used to be a palette button in the header of every page,
 * on every viewport — the most prominent control on a phone, for a choice most
 * people make once. It lives here now, and in the profile menu. The choice is
 * saved to the profile, so it follows the person to another browser, and two
 * profiles in one browser each keep their own.
 *
 * The week-start select is deliberately not that: the day a week begins on is
 * a property of the reader and their device's locale, not of a media profile
 * two people might share, so it is stored device-locally and follows the
 * locale unless the reader pins a day (#1127). Text size, higher contrast
 * and reduce motion are per browser for the same reason (#1328, #1326, #1327),
 * and so is the language (#1175): it follows the browser unless picked here.
 */
export function AppearanceSettings() {
  const { state, install } = useInstallOffer();
  const [hint, setHint] = useState<string | null>(null);
  const [weekStart, setWeekStart] = useState<WeekStartOverride>(() => weekStartOverride());
  const [contrast, setContrast] = useContrast();
  const [motion, setMotion] = useMotionPreference();
  const [textSize, setTextSize] = useTextSize();
  const [language, setLanguage] = useState<string>(() => uiLanguageOverride() ?? MATCH_BROWSER);

  return (
    <div className="space-y-6">
      <div className="space-y-3">
        <ThemePicker layout="cards" />
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          Saved to this profile, so it follows you to another browser.
        </p>
      </div>

      <div className="border-t pt-6 space-y-2" style={{ borderColor: "var(--border)" }}>
        <label htmlFor="appearance_language" className="text-xs font-medium">
          Language
        </label>
        <SelectField
          id="appearance_language"
          value={language}
          onChange={(e) => {
            const next = e.target.value;
            setLanguage(next);
            void setUiLanguageOverride(next === MATCH_BROWSER ? null : next);
          }}
          className="rounded-xl px-4 py-2.5 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          <option value={MATCH_BROWSER}>Match browser</option>
          {UI_LANGUAGES.map((option) => (
            <option key={option.code} value={option.code}>
              {option.name}
            </option>
          ))}
        </SelectField>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          For Fetch’s menus and navigation. Match browser uses the language your browser asks for. Applies to this browser.
        </p>
      </div>

      <div className="border-t pt-6 space-y-2" style={{ borderColor: "var(--border)" }}>
        {/* The group names itself to assistive tech; this is its visible label. */}
        <p className="text-xs font-medium" aria-hidden="true">
          Text size
        </p>
        <SegmentedControl label="Text size" options={TEXT_SIZE_OPTIONS} value={textSize} onChange={setTextSize} />
        {/* Drawn at the size it describes, so the choice can be judged before leaving the page. */}
        <p className="text-sm" style={{ color: "var(--text)" }}>
          The quick brown fox watched the whole season in one night.
        </p>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          Scales text across Fetch. Applies to this browser.
        </p>
      </div>

      <div className="border-t pt-6 space-y-2" style={{ borderColor: "var(--border)" }}>
        <label htmlFor="appearance_contrast" className="text-xs font-medium">
          Higher contrast
        </label>
        <SelectField
          id="appearance_contrast"
          value={contrast}
          onChange={(e) => setContrast(e.target.value as ContrastChoice)}
          className="rounded-xl px-4 py-2.5 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          {CONTRAST_OPTIONS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </SelectField>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          Stronger text and borders in every theme. Saved in this browser.
        </p>
      </div>

      <div className="border-t pt-6 space-y-2" style={{ borderColor: "var(--border)" }}>
        <label htmlFor="appearance_motion" className="text-xs font-medium">
          Reduce motion
        </label>
        <SelectField
          id="appearance_motion"
          value={motion}
          onChange={(e) => setMotion(e.target.value as MotionChoice)}
          className="rounded-xl px-4 py-2.5 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          {MOTION_OPTIONS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </SelectField>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          On stills carousels, page transitions and animations; Off keeps them even if your device asks for less
          motion. Applies to this browser.
        </p>
      </div>

      <div className="border-t pt-6 space-y-2" style={{ borderColor: "var(--border)" }}>
        <label htmlFor="appearance_week_start" className="text-xs font-medium">
          Week starts on
        </label>
        <SelectField
          id="appearance_week_start"
          value={weekStart}
          onChange={(e) => {
            const next = e.target.value as WeekStartOverride;
            setWeekStart(next);
            setWeekStartOverride(next);
          }}
          className="rounded-xl px-4 py-2.5 text-sm"
          wrapperClassName="w-full"
          chevronSize={16}
        >
          {WEEK_START_OPTIONS.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </SelectField>
        <p className="text-xs" style={{ color: "var(--text-mute)" }}>
          The calendar lays its weeks out from this day. Saved to this device.
        </p>
      </div>

      <div className="border-t pt-6" style={{ borderColor: "var(--border)" }}>
        <h3 className="text-sm font-semibold" style={{ color: "var(--text)" }}>Install the app</h3>
        <p className="mt-1 text-sm" style={{ color: "var(--text-dim)" }}>
          {state === "installed"
            ? "You’re using Fetch as an installed app."
            : state === "needs-https"
              ? "Browsers allow installing, offline use and notifications only from an https:// address or localhost. Serve Fetch through a reverse proxy with a certificate to turn all three on."
              : "Installed, Fetch opens full screen, works offline and can notify you."}
        </p>
        {(state === "prompt" || state === "ios" || state === "unavailable") && (
          <button
            type="button"
            className="btn-secondary btn-sm mt-3"
            onClick={() =>
              void install().then((prompted) => {
                if (!prompted) setHint(state === "ios" ? MANUAL_INSTALL_HINT.ios : MANUAL_INSTALL_HINT.other);
              })
            }
          >
            <Download size={16} aria-hidden="true" />
            {state === "ios" ? "Add to Home Screen" : "Install Fetch"}
          </button>
        )}
        {hint && (
          <p role="status" className="mt-2 text-xs" style={{ color: "var(--text-dim)" }}>
            {hint}
          </p>
        )}
      </div>
    </div>
  );
}
