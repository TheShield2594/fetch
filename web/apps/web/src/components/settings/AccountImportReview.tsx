import { useMemo, useState } from "react";
import { Upload } from "lucide-react";
import type { AccountImportPreview, AccountImportResult } from "../../api";
import { fileDigest, importAccountInBatches, importKeyFor } from "../../api/accountData";
import { userMessage } from "../../utils/userMessage";
import { ConfirmReview } from "../ConfirmReview";
import { SelectField } from "../SelectField";

type Entry = AccountImportPreview["entries"][number];

const SKIP = "skip";
const NEW = "new";

/** Why a row starts out not imported, in words. */
export function blockedReason(entry: Entry): string | null {
  const target = entry.match?.name ?? "";
  switch (entry.blocked) {
    case "kids_target":
      return `${target} is a kids profile, so it can't take a grown-up's lists and history. Pick another profile.`;
    case "pin_locked":
      return `${target} has a PIN that wasn't entered on this browser. Switch to it first, or pick another profile.`;
    case "parental_authority":
      return "Creating a profile takes a grown-up's profile. Switch to one, or pick an existing profile.";
    case "unreadable":
      return entry.error ?? "This part of the file can't be read.";
    case "ambiguous":
      return `More than one profile could take ${entry.name}. Pick the one it goes into.`;
    default:
      return null;
  }
}

/** Where a row starts: its match or a new profile, or nowhere when that's blocked. */
export const initialTarget = (entry: Entry): string => (entry.blocked ? SKIP : (entry.match?.id ?? NEW));

/**
 * The review step of an account import: one row per profile in the file, each
 * with the profile it goes into (the one of the same name, a new one, or
 * another picked here). A target the server would refuse — a kids profile for
 * a grown-up's entry, a PIN profile not unlocked here — is shown but can't be
 * picked. Nothing is sent until Import.
 */
/** Under the server's 24-hour hold on import keys, with an hour to spare. */
const REVIEW_MAX_AGE_MS = 23 * 60 * 60_000;

export function AccountImportReview({
  fileName,
  file,
  preview,
  onCancel,
  onImported,
  onBusyChange,
}: {
  fileName: string;
  file: unknown;
  preview: AccountImportPreview;
  onCancel: () => void;
  onImported: (result: AccountImportResult) => void;
  /** While the import runs, so the page can keep the file from being replaced under it. */
  onBusyChange?: (busy: boolean) => void;
}) {
  const [targets, setTargets] = useState<string[]>(() => preview.entries.map(initialTarget));
  // Each entry's key comes from the file, the entry and its target, so
  // importing again after a failure or a timeout, from this review or from the
  // same file picked again, can't make an entry's profile twice.
  const digest = useMemo(() => fileDigest(file), [file]);
  // The server keeps those keys for a day; past that, a retry could make the
  // profiles again, so an old review has to be opened afresh instead.
  const [openedAt] = useState(() => Date.now());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const mapping = preview.entries.flatMap((entry, i) =>
    targets[i] && targets[i] !== SKIP
      ? [{ entryIndex: entry.index, targetProfileId: targets[i], importKey: importKeyFor(digest, entry.index, targets[i]) }]
      : []
  );

  const runImport = async () => {
    if (Date.now() - openedAt > REVIEW_MAX_AGE_MS) {
      setError("This review has been open too long to import safely. Pick the file again to see what's already in.");
      return;
    }
    setBusy(true);
    onBusyChange?.(true);
    setError(null);
    try {
      onImported(await importAccountInBatches(file, mapping, preview.maxEntriesPerImport));
    } catch (err) {
      setError(
        `${userMessage(err, "Import failed")} Importing again won't repeat the profiles that already went in.`
      );
    } finally {
      setBusy(false);
      onBusyChange?.(false);
    }
  };

  const count = preview.entries.length;
  return (
    <ConfirmReview
      label={`Import ${fileName}?`}
      message={
        <>
          <strong>{fileName}</strong> holds {count === 1 ? "1 profile" : `${count} profiles`}. Each is added to the
          profile you pick: nothing already there is deleted, and a profile that isn&apos;t here yet is created.
          {preview.skipped.length > 0 && <> Not in the file, for their PIN: {preview.skipped.join(", ")}.</>}
        </>
      }
      confirmLabel="Import"
      icon={<Upload size={14} />}
      tone="primary"
      onConfirm={() => void runImport()}
      onCancel={onCancel}
      busy={busy}
      disabled={mapping.length === 0}
      error={error}
      className="space-y-3 rounded-xl border p-3"
    >
      <ul className="space-y-3">
        {preview.entries.map((entry, i) => {
          const reason = targets[i] === SKIP ? blockedReason(entry) : null;
          return (
            <li key={entry.index} className="space-y-1">
              <div className="flex flex-wrap items-center gap-3">
                <span className="text-sm font-medium" style={{ color: "var(--text)" }}>
                  {entry.name}
                  {entry.isKidsProfile && <span style={{ color: "var(--text-dim)" }}> (kids)</span>}
                </span>
                <SelectField
                  aria-label={`Import ${entry.name} into`}
                  value={targets[i]}
                  disabled={busy || entry.blocked === "unreadable"}
                  onChange={(e) => setTargets((current) => current.map((t, j) => (j === i ? e.target.value : t)))}
                  className="rounded-xl px-3 py-2 text-sm"
                >
                  <option value={SKIP}>Don&apos;t import</option>
                  <option value={NEW} disabled={!preview.canCreateProfiles}>
                    New profile “{entry.name}”
                  </option>
                  {preview.profiles.map((profile) => {
                    const kidsOnly = profile.isKidsProfile && !entry.isKidsProfile;
                    const note = profile.locked ? " (PIN not entered)" : kidsOnly ? " (kids profile)" : "";
                    return (
                      <option key={profile.id} value={profile.id} disabled={profile.locked || kidsOnly}>
                        {profile.name}
                        {note}
                      </option>
                    );
                  })}
                </SelectField>
              </div>
              {reason && (
                <p className="text-xs" style={{ color: "var(--text-dim)" }}>
                  {reason}
                </p>
              )}
            </li>
          );
        })}
      </ul>
    </ConfirmReview>
  );
}
