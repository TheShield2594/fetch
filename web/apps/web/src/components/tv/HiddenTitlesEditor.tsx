import { useMemo, useState } from "react";
import { RotateCcw } from "lucide-react";
import { readHiddenTitles, type TvSettingsDocument } from "@fetch/shared/tv-settings";

/**
 * The profile's "Not interested" titles, as the TV hides them (#650): one row
 * per hidden title, newest first, each with a Restore. A restore is an edit like
 * any other — the form saves it with its Save button and merges it with what
 * another device saved in between.
 */
export function HiddenTitlesEditor({
  document,
  onRestore,
}: {
  document: TvSettingsDocument;
  /** Takes the title's `title:<kind>:<id>` key out of `hidden_titles`. */
  onRestore: (key: string) => void;
}) {
  const titles = useMemo(() => readHiddenTitles(document), [document]);
  if (titles.length === 0) {
    return (
      <p className="text-sm" style={{ color: "var(--text-dim)" }}>
        Nothing is marked Not interested on the TV.
      </p>
    );
  }
  return (
    <ul className="space-y-2">
      {titles.map((title) => (
        <HiddenTitleRow key={title.key} title={title} onRestore={onRestore} />
      ))}
    </ul>
  );
}

function HiddenTitleRow({
  title,
  onRestore,
}: {
  title: ReturnType<typeof readHiddenTitles>[number];
  onRestore: (key: string) => void;
}) {
  const [posterFailed, setPosterFailed] = useState(false);
  const details = [
    title.type,
    title.hiddenAt > 0 ? `hidden ${new Date(title.hiddenAt).toLocaleDateString()}` : null,
  ].filter(Boolean);
  return (
    <li
      className="flex items-start gap-3 rounded-xl border p-3"
      style={{ borderColor: "var(--border)", background: "var(--bg-1)" }}
    >
      {title.poster && !posterFailed ? (
        // onError is a load event, not a user interaction.
        // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions
        <img
          src={title.poster}
          alt=""
          className="mt-0.5 h-12 w-8 flex-none rounded object-cover"
          referrerPolicy="no-referrer"
          onError={() => setPosterFailed(true)}
        />
      ) : null}
      <div className="min-w-0 flex-1">
        <p className="truncate text-sm font-medium" style={{ color: "var(--text)" }}>
          {title.name}
        </p>
        {details.length > 0 && (
          <p className="text-xs" style={{ color: "var(--text-mute)" }}>
            {details.join(" · ")}
          </p>
        )}
      </div>
      <button
        type="button"
        className="btn-secondary btn-sm flex-none"
        aria-label={`Restore ${title.name}`}
        onClick={() => onRestore(title.key)}
      >
        <RotateCcw size={14} /> Restore
      </button>
    </li>
  );
}
