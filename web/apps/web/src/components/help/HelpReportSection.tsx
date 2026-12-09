import type { HelpReport, HelpReportRow } from "../../api";
import { timeAgo } from "../../utils/timeAgo";

const TONE: Record<
  HelpReportRow["tone"],
  { label: string; dot: string; style?: { background: string } }
> = {
  good: { label: "Good", dot: "bg-success" },
  attention: { label: "Needs a look", dot: "bg-warning" },
  checking: {
    label: "Still checking",
    dot: "",
    style: { background: "var(--text-mute)" },
  },
};

/**
 * The TV's Check everything screen, as it last sent it. Every word here came
 * from the TV, so it is drawn as text and nothing else.
 */
export function HelpReportSection({
  report,
  reportAt,
  deviceName,
}: {
  report: HelpReport | null;
  reportAt: string | null;
  deviceName: string;
}) {
  if (!report) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        {deviceName} hasn&apos;t sent its check yet. It shows here as soon as it
        does.
      </p>
    );
  }

  return (
    <div className="space-y-3">
      <p className="text-xs" style={{ color: "var(--text-mute)" }}>
        {reportAt ? `Last updated ${timeAgo(reportAt)}` : "Not dated"}
        {report.appVersion ? ` · Fetch ${report.appVersion} on the TV` : ""}
      </p>
      {report.rows.length === 0 ? (
        <p className="text-sm" style={{ color: "var(--text-dim)" }}>
          The TV&apos;s check came back empty.
        </p>
      ) : (
        <ul className="space-y-2" aria-label="What the TV checked">
          {report.rows.map((row) => {
            const tone = TONE[row.tone] ?? TONE.checking;
            return (
              <li
                key={row.key}
                data-tone={row.tone}
                className="flex items-start gap-3 rounded-xl border px-4 py-3"
                style={{
                  borderColor: "var(--border)",
                  background: "var(--bg-1)",
                }}
              >
                <span
                  aria-hidden="true"
                  className={`mt-1.5 h-2.5 w-2.5 flex-none rounded-full ${tone.dot}`}
                  style={tone.style}
                />
                <span className="min-w-0">
                  <span
                    className="block text-sm font-medium"
                    style={{ color: "var(--text)" }}
                  >
                    <span className="sr-only">{tone.label}: </span>
                    {row.title}
                  </span>
                  {row.detail && (
                    <span
                      className="mt-0.5 block whitespace-pre-line text-xs leading-relaxed"
                      style={{ color: "var(--text-dim)" }}
                    >
                      {row.detail}
                    </span>
                  )}
                </span>
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}
