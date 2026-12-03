import { useId, useMemo, useState } from "react";
import { AlertTriangle, Check, X } from "lucide-react";
import {
  AUTO_PLAY_PATTERN_PRESETS,
  AUTO_PLAY_TEST_FIXTURES,
  autoPlayPatternIssueText,
  compileAutoPlayPattern,
} from "@fetch/shared/auto-play-pattern";
import { SelectField } from "../SelectField";
import { inputClass, inputStyle, labelClass, labelStyle } from "./reorder";

/** Lines the tester tries at most: release names, not a document. */
const MAX_TEST_LINES = 50;

/**
 * The "Regex match" auto-play pattern (#1024): the TV's presets, a check that the TV can run the
 * pattern, and a tester that marks which release names it picks and where it matched. Both use
 * the TV's own matching (`@fetch/shared/auto-play-pattern`, RE2 like the TV), so what passes here
 * auto-plays there, and no pattern can stall the page.
 */
export function AutoPlayPatternEditor({
  label,
  value,
  placeholder,
  onChange,
}: {
  label: string;
  value: string;
  placeholder?: string | undefined;
  onChange: (value: string) => void;
}) {
  const id = useId();
  const issueId = useId();
  const testerId = useId();
  const [testText, setTestText] = useState(() => AUTO_PLAY_TEST_FIXTURES.join("\n"));
  const check = useMemo(() => compileAutoPlayPattern(value), [value]);
  const preset = AUTO_PLAY_PATTERN_PRESETS.find((p) => p.pattern === value.trim());

  const lines = useMemo(() => testText.split("\n").filter((line) => line.trim() !== ""), [testText]);
  const results = useMemo(() => {
    if (!check.ok) return [];
    return lines.slice(0, MAX_TEST_LINES).map((line) => ({ line, ...check.pattern.test(line) }));
  }, [check, lines]);
  const untested = Math.max(0, lines.length - MAX_TEST_LINES);
  const matchedCount = results.filter((r) => r.matched).length;

  return (
    <div className="space-y-3 sm:col-span-2">
      <div className="grid gap-3 sm:grid-cols-[1fr_minmax(0,16rem)]">
        <div>
          <label htmlFor={id} className={labelClass} style={labelStyle}>
            {label}
          </label>
          <input
            id={id}
            type="text"
            value={value}
            placeholder={placeholder}
            spellCheck={false}
            autoCapitalize="off"
            autoComplete="off"
            aria-invalid={!check.ok}
            aria-describedby={issueId}
            onChange={(e) => onChange(e.target.value)}
            // The TV ignores spaces around the pattern; saving it trimmed keeps the two the same.
            onBlur={() => {
              if (value !== value.trim()) onChange(value.trim());
            }}
            className={`${inputClass} font-mono`}
            style={inputStyle}
          />
        </div>
        <div>
          <label htmlFor={`${id}-preset`} className={labelClass} style={labelStyle}>
            Preset
          </label>
          <SelectField
            id={`${id}-preset`}
            value={preset?.pattern ?? ""}
            onChange={(e) => {
              if (e.target.value !== "") onChange(e.target.value);
            }}
            className="w-full rounded-xl px-4 py-2.5 text-sm"
            wrapperClassName="w-full"
            chevronSize={16}
          >
            <option value="">{preset ? preset.label : "Start from a preset…"}</option>
            {AUTO_PLAY_PATTERN_PRESETS.map((p) => (
              <option key={p.label} value={p.pattern}>
                {p.label}
              </option>
            ))}
          </SelectField>
        </div>
      </div>

      <p id={issueId} className="flex items-start gap-1.5 text-xs" style={{ color: check.ok ? "var(--text-mute)" : undefined }}>
        {check.ok ? (
          <>
            <Check size={14} className="mt-px flex-none text-success" aria-hidden="true" />
            The TV can run this. Matching ignores case, as on the TV.
          </>
        ) : (
          <span role="alert" className="flex items-start gap-1.5 text-danger">
            <AlertTriangle size={14} className="mt-px flex-none" aria-hidden="true" />
            {autoPlayPatternIssueText(check.issue)}
          </span>
        )}
      </p>

      <div>
        <label htmlFor={testerId} className={labelClass} style={labelStyle}>
          Try it on release names, one per line
        </label>
        <textarea
          id={testerId}
          value={testText}
          rows={4}
          spellCheck={false}
          onChange={(e) => setTestText(e.target.value)}
          className={`${inputClass} font-mono text-xs`}
          style={inputStyle}
        />
        {check.ok && results.length > 0 && (
          <>
            <p className="mt-2 text-xs" style={{ color: "var(--text-mute)" }} aria-live="polite">
              {matchedCount === 0
                ? untested > 0
                  ? `None of the first ${MAX_TEST_LINES} non-blank lines would auto-play.`
                  : "None of these would auto-play."
                : `${matchedCount} of ${results.length} would auto-play; the TV plays the first in its list.`}
              {untested > 0 && ` Only the first ${MAX_TEST_LINES} non-blank lines are tested; ${untested} more were left out.`}
            </p>
            <ul className="mt-1 space-y-1" aria-label="Test results">
              {results.map((result, index) => (
                <li key={index} className="flex items-start gap-2 font-mono text-xs break-all">
                  {result.matched ? (
                    <Check size={14} className="mt-px flex-none text-success" aria-label="Matches" />
                  ) : (
                    <X size={14} className="mt-px flex-none" style={{ color: "var(--text-mute)" }} aria-label="No match" />
                  )}
                  <span style={{ color: result.matched ? "var(--text)" : "var(--text-mute)" }}>
                    {result.matched && result.start !== undefined && result.end !== undefined && result.end > result.start ? (
                      <>
                        {result.line.slice(0, result.start)}
                        <mark className="rounded px-0.5" style={{ background: "rgb(var(--accent-rgb) / 0.25)", color: "inherit" }}>
                          {result.line.slice(result.start, result.end)}
                        </mark>
                        {result.line.slice(result.end)}
                      </>
                    ) : (
                      result.line
                    )}
                  </span>
                </li>
              ))}
            </ul>
          </>
        )}
      </div>
    </div>
  );
}
