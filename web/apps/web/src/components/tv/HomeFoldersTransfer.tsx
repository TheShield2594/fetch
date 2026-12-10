import { useId, useMemo, useState } from "react";
import { Link } from "react-router";
import { AlertCircle, Download, FileUp, Link2, Share2, X } from "lucide-react";
import {
  addonUrlLooksPersonal,
  type HomeFoldersMergeMode,
  type HomeFoldersRead,
  mergeImportedHomeFolders,
  prepareHomeFoldersForSharing,
  readHomeFolders,
  readHomeFoldersText,
} from "@fetch/shared/home-folders";
import { ApiError, type Collection } from "../../api";
import { homeFoldersApi } from "../../api/homeFolders";
import { homeFoldersJsonUrl, setupShareLink, setupSharesApi, type SetupShare } from "../../api/setupShares";
import { userMessage } from "../../utils/userMessage";
import { downloadFile } from "../../utils/listExport";
import { copyText } from "../../utils/copyText";
import { CopyLinkField } from "../CopyLinkField";
import { DotSpinner } from "../DotSpinner";
import { SegmentedControl } from "../SegmentedControl";
import { inputClass, inputStyle, labelClass, labelStyle } from "./reorder";

/*
 * Moving Home folders in and out of the website: the Import and Share panels
 * the Home folders page opens under its toolbar. Both read and write the TV's
 * own export format (`@fetch/shared/home-folders`), which Nuvio's collections
 * export also uses, so a file from either, a link from another Fetch website,
 * and the address a TV imports from all work.
 *
 * Panels rather than dialogs: neither needs to stop the rest of the page, and
 * the board stays in view to show what an import changed.
 */

const panelClass = "space-y-4 rounded-xl border p-4";
const panelStyle = { borderColor: "var(--border-strong)", background: "var(--bg-1)" };

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

function PanelHeader({ title, onClose, children }: { title: string; onClose: () => void; children?: React.ReactNode }) {
  return (
    <div className="flex items-start gap-3">
      <div className="min-w-0 flex-1">
        <h2 className="text-base font-semibold" style={{ color: "var(--text)" }}>{title}</h2>
        {children && <p className="mt-1 max-w-[62ch] text-sm leading-relaxed" style={{ color: "var(--text-dim)" }}>{children}</p>}
      </div>
      <button
        type="button"
        onClick={onClose}
        aria-label={`Close ${title.toLowerCase()}`}
        className="flex-none rounded-lg p-1.5 hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus"
        style={{ color: "var(--text-mute)" }}
      >
        <X size={16} />
      </button>
    </div>
  );
}

/** One row's line in a pick list: its title, and the folders it holds. */
function RowChoice({
  row,
  checked,
  onToggle,
  detail,
}: {
  row: Collection;
  checked: boolean;
  onToggle: () => void;
  detail?: string | undefined;
}) {
  const names = row.folders.slice(0, 4).map((folder) => folder.title).join(", ");
  const more = row.folders.length > 4 ? ` and ${row.folders.length - 4} more` : "";
  return (
    <li>
      <label className="flex cursor-pointer items-start gap-3 rounded-lg px-2 py-2 hover:bg-[var(--surface)]">
        <input type="checkbox" checked={checked} onChange={onToggle} className="mt-0.5 h-4 w-4 flex-none accent-[var(--accent)]" />
        <span className="min-w-0 flex-1">
          <span className="block truncate text-sm font-semibold" style={{ color: "var(--text)" }}>{row.title}</span>
          <span className="block truncate text-xs" style={{ color: "var(--text-mute)" }}>
            {row.folders.length === 0 ? "No folders" : `${names}${more}`}
          </span>
          {detail && <span className="mt-0.5 block text-xs" style={{ color: "var(--text-dim)" }}>{detail}</span>}
        </span>
        <span className="flex-none text-xs tabular-nums" style={{ color: "var(--text-mute)" }}>
          {plural(row.folders.length, "folder", "folders")}
        </span>
      </label>
    </li>
  );
}

// ─── Import ───

type ImportFrom = "file" | "paste" | "link";
const IMPORT_FROM: { value: ImportFrom; label: string }[] = [
  { value: "file", label: "File" },
  { value: "paste", label: "Paste" },
  { value: "link", label: "Link" },
];
const MERGE_MODES: { value: HomeFoldersMergeMode; label: string }[] = [
  { value: "add", label: "Add to mine" },
  { value: "replace", label: "Replace mine" },
];

/** As Import setup words it: a wrong link counts toward a short lockout. */
function openErrorMessage(err: unknown): string {
  if (err instanceof ApiError && err.status === 429) return "Too many wrong links. Wait a few minutes and try again.";
  return userMessage(err, "Couldn't open that link. Try again in a moment.");
}

const SETUP_CODE = /^[A-Za-z0-9]{4}-?[A-Za-z0-9]{4}-?[A-Za-z0-9]{4}$/;

/**
 * What a typed link is. A Fetch setup link, or its bare code, opens through
 * Share my setup, which knows how to ask another website for it. The TV's
 * `home-folders.json` address for one does too, rewritten as its link, so a
 * website on the same network as the sharer's (where this server may not fetch
 * private addresses) still opens it. Anything else is a file on the web.
 */
export function classifyImportLink(raw: string): { kind: "setup"; link: string } | { kind: "url"; url: string } | null {
  const text = raw.trim();
  if (!text) return null;
  if (SETUP_CODE.test(text)) return { kind: "setup", link: text };
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return null;
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") return null;
  if (/\/shared\/setup\/[A-Za-z0-9-]+\/?$/.test(url.pathname)) return { kind: "setup", link: text };
  const json = /^(.*)\/shared\/setups\/([A-Za-z0-9-]+)\/home-folders\.json$/.exec(url.pathname);
  if (json) {
    const api = `${url.origin}${json[1]}`;
    return { kind: "setup", link: `${url.origin}/shared/setup/${json[2]}?api=${encodeURIComponent(api)}` };
  }
  return { kind: "url", url: text };
}

/** What an import's notes say, as sentences; empty when there is nothing to say. */
function importNotes(read: Extract<HomeFoldersRead, { ok: true }>, addonFolders: number): string[] {
  const { skippedSources, overLimit, foreignListSources } = read.notes;
  return [
    foreignListSources > 0 &&
      `${plural(foreignListSources, "source reads", "sources read")} from someone else's lists, which only they can see, so ${foreignListSources === 1 ? "it was" : "they were"} left out.`,
    skippedSources > 0 && `${plural(skippedSources, "source", "sources")} couldn't be read and ${skippedSources === 1 ? "was" : "were"} left out.`,
    overLimit > 0 && `${plural(overLimit, "item was", "items were")} past what a TV holds and left out.`,
    addonFolders > 0 &&
      `${plural(addonFolders, "folder fills", "folders fill")} from an addon. ${addonFolders === 1 ? "It shows" : "They show"} titles on a TV that has that addon, or when the file brought the addon's address.`,
  ].filter((note): note is string => Boolean(note));
}

export function ImportPanel({
  current,
  knownListIds,
  onImport,
  onClose,
}: {
  current: Collection[];
  /** This account's website lists: a source naming another account's is dropped. */
  knownListIds: ReadonlySet<string>;
  onImport: (next: Collection[], summary: string) => void;
  onClose: () => void;
}) {
  const [from, setFrom] = useState<ImportFrom>("file");
  const [text, setText] = useState("");
  const [link, setLink] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [read, setRead] = useState<Extract<HomeFoldersRead, { ok: true }> | null>(null);
  const [origin, setOrigin] = useState<string>("");
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [mode, setMode] = useState<HomeFoldersMergeMode>("add");
  const fileId = useId();

  const take = (result: HomeFoldersRead, from: string) => {
    if (!result.ok) {
      setRead(null);
      setError(result.error);
      return;
    }
    setError(null);
    setRead(result);
    setOrigin(from);
    setChosen(new Set(result.rows.map((row) => row.id)));
  };

  const readFile = async (file: File | undefined) => {
    if (!file) return;
    if (file.size > 1024 * 1024) {
      setError("That file is too large to be Home folders (the most is 1 MB).");
      return;
    }
    take(readHomeFoldersText(await file.text(), { knownListIds }), file.name);
  };

  const readLink = async () => {
    const what = classifyImportLink(link);
    if (!what) {
      setError("Paste a web address, a Fetch setup link, or its twelve-character code.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      if (what.kind === "setup") {
        const { share } = await setupSharesApi.openSetupShare(what.link);
        if (!share.homeFolders?.length) {
          setRead(null);
          setError("That link has no Home folders in it. Its addons and settings open on Import setup.");
          return;
        }
        take(readHomeFolders(share.homeFolders, { knownListIds }), `${share.label}'s link`);
      } else {
        const { body } = await homeFoldersApi.readHomeFoldersUrl(what.url);
        take(readHomeFoldersText(body, { knownListIds }), new URL(what.url).hostname);
      }
    } catch (err) {
      setRead(null);
      setError(what.kind === "setup" ? openErrorMessage(err) : userMessage(err, "Couldn't read that address. Check it and try again."));
    } finally {
      setBusy(false);
    }
  };

  const picked = useMemo(() => (read ? (read.rows as Collection[]).filter((row) => chosen.has(row.id)) : []), [read, chosen]);
  const addonFolders = picked.reduce(
    (n, row) => n + row.folders.filter((folder) => (folder.sources ?? []).some((s) => s.provider === "addon" && !s.addonUrl)).length,
    0
  );
  const replacing = current.filter((row) => picked.some((p) => p.id === row.id)).length;

  const apply = () => {
    if (picked.length === 0) return;
    const next = mergeImportedHomeFolders(current, picked, mode);
    const rows = plural(picked.length, "folder row", "folder rows");
    const summary =
      mode === "replace"
        ? `Replaced your Home folders with ${rows}`
        : replacing > 0
          ? `Imported ${rows}, ${replacing} updating ${replacing === 1 ? "one" : "ones"} you had`
          : `Imported ${rows}`;
    onImport(next, summary);
  };

  return (
    <section className={panelClass} style={panelStyle} aria-label="Import Home folders">
      <PanelHeader title="Import Home folders" onClose={onClose}>
        From a file the TV exported, a Nuvio collection, or a Fetch setup link. Nothing changes until you import and
        then save.
      </PanelHeader>

      <SegmentedControl label="Import from" options={IMPORT_FROM} value={from} onChange={(next) => { setFrom(next); setError(null); }} className="max-w-[18rem]" />

      {from === "file" && (
        <div>
          <label htmlFor={fileId} className="btn-secondary btn-sm inline-flex cursor-pointer">
            <FileUp size={14} /> Choose a .json file
          </label>
          <input
            id={fileId}
            type="file"
            accept="application/json,.json"
            className="sr-only"
            onChange={(e) => { void readFile(e.target.files?.[0]); e.target.value = ""; }}
          />
          <p className="mt-2 text-xs" style={{ color: "var(--text-mute)" }}>
            On the TV: Settings → Customise Home → Edit folders → Export file. Nuvio: Collections → Export.
          </p>
        </div>
      )}

      {from === "paste" && (
        <div className="space-y-2">
          <label className="block">
            <span className={labelClass} style={labelStyle}>Home folders JSON</span>
            <textarea
              value={text}
              onChange={(e) => setText(e.target.value)}
              rows={6}
              spellCheck={false}
              placeholder='[{ "id": "…", "title": "Studios", "folders": [ … ] }]'
              className={`${inputClass} font-mono text-xs`}
              style={inputStyle}
            />
          </label>
          <button type="button" className="btn-secondary btn-sm" disabled={!text.trim()} onClick={() => take(readHomeFoldersText(text, { knownListIds }), "what you pasted")}>
            Read
          </button>
        </div>
      )}

      {from === "link" && (
        <form className="flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); void readLink(); }}>
          <input
            value={link}
            onChange={(e) => setLink(e.target.value)}
            placeholder="https://… or ABCD-EFGH-JKMN"
            aria-label="Link or code"
            inputMode="url"
            className={`${inputClass} min-w-[14rem] flex-1`}
            style={inputStyle}
          />
          <button type="submit" className="btn-secondary btn-sm flex-none" disabled={busy || !link.trim()}>
            {busy ? <DotSpinner size={14} /> : <Link2 size={14} />} Open
          </button>
        </form>
      )}

      {error && (
        <p role="alert" className="flex items-start gap-1.5 text-sm text-danger">
          <AlertCircle size={14} className="mt-0.5 flex-none" /> {error}
        </p>
      )}

      {read && (
        <div className="space-y-3 border-t pt-4" style={{ borderColor: "var(--border)" }}>
          <p className="text-sm" style={{ color: "var(--text-dim)" }}>
            {plural(read.rows.length, "folder row", "folder rows")} in {origin}. Untick any you don&apos;t want.
          </p>
          <ul className="-mx-2 max-h-72 space-y-0.5 overflow-y-auto" aria-label="Folder rows to import">
            {(read.rows as Collection[]).map((row) => (
              <RowChoice
                key={row.id}
                row={row}
                checked={chosen.has(row.id)}
                detail={current.some((mine) => mine.id === row.id) && mode === "add" ? "Updates the row you already have" : undefined}
                onToggle={() =>
                  setChosen((was) => {
                    const next = new Set(was);
                    if (next.has(row.id)) next.delete(row.id);
                    else next.add(row.id);
                    return next;
                  })
                }
              />
            ))}
          </ul>
          {importNotes(read, addonFolders).map((note) => (
            <p key={note} className="text-xs leading-relaxed" style={{ color: "var(--text-mute)" }}>{note}</p>
          ))}
          <div className="flex flex-wrap items-center gap-3">
            <SegmentedControl label="How to import" options={MERGE_MODES} value={mode} onChange={setMode} className="max-w-[16rem]" />
            {mode === "replace" && current.length > 0 && (
              <span className="text-xs" style={{ color: "var(--text-dim)" }}>
                Your {plural(current.length, "row", "rows")} go. Undo by discarding before you save.
              </span>
            )}
          </div>
          <button type="button" className="btn-primary btn-sm" disabled={picked.length === 0} onClick={apply}>
            Import {plural(picked.length, "row", "rows")}
          </button>
        </div>
      )}
    </section>
  );
}

// ─── Share ───

export function SharePanel({
  profileId,
  saved,
  dirty,
  onClose,
}: {
  profileId: string | null;
  /** The rows as last saved: a link shares what the server has. */
  saved: Collection[];
  dirty: boolean;
  onClose: () => void;
}) {
  const [chosen, setChosen] = useState<Set<string>>(() => new Set(saved.map((row) => row.id)));
  const [keepAddonUrls, setKeepAddonUrls] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [share, setShare] = useState<SetupShare | null>(null);
  const [copied, setCopied] = useState(false);

  const picked = saved.filter((row) => chosen.has(row.id));
  const prepared = useMemo(() => prepareHomeFoldersForSharing(picked, { keepAddonUrls }), [picked, keepAddonUrls]);
  const addonUrls = picked.flatMap((row) => row.folders.flatMap((f) => (f.sources ?? []).flatMap((s) => (s.provider === "addon" && s.addonUrl ? [s.addonUrl] : []))));
  const personal = addonUrls.filter((url) => addonUrlLooksPersonal(url)).length;
  // What each row would lose, so a row left empty says so before it is shared.
  const emptyAfter = (row: Collection) => prepareHomeFoldersForSharing([row]).rows.length === 0;

  const json = JSON.stringify(prepared.rows, null, 2);
  const { removedListSources, removedAddonUrls } = prepared.notes;
  const notes: { text: string; warn: boolean }[] = [];
  if (removedListSources > 0) {
    notes.push({
      warn: false,
      text: `${plural(removedListSources, "source reads", "sources read")} from your own lists, which only you can see. ${removedListSources === 1 ? "It's" : "They're"} left out, with any folder left empty.`,
    });
  }
  if (removedAddonUrls > 0) {
    notes.push({
      warn: false,
      text: "Addon folders go without the addon's address, so they fill on a TV that has the addon. Addresses often hold your debrid or account key.",
    });
  }
  if (keepAddonUrls && personal > 0) {
    notes.push({
      warn: true,
      text: `${plural(personal, "addon address looks", "addon addresses look")} like ${personal === 1 ? "it carries" : "they carry"} a key or settings. Anyone with the link can use ${personal === 1 ? "it" : "them"}.`,
    });
  }

  const createLink = async () => {
    if (!profileId) return;
    setBusy(true);
    setError(null);
    try {
      const { share: made } = await setupSharesApi.createSetupShare(profileId, {
        addonIds: [],
        includeSettings: false,
        homeFolderIds: picked.map((row) => row.id),
        keepAddonUrls,
      });
      setShare(made);
    } catch (err) {
      setError(userMessage(err, "Couldn't make a link. Try again."));
    } finally {
      setBusy(false);
    }
  };

  const link = share ? setupShareLink(share) : null;
  const tvUrl = share ? homeFoldersJsonUrl(share) : null;

  return (
    <section className={panelClass} style={panelStyle} aria-label="Share Home folders">
      <PanelHeader title="Share Home folders" onClose={onClose}>
        A link anyone can open on their own Fetch website or import straight on a TV. It lasts a week, and you can
        turn it off sooner.
      </PanelHeader>

      {share ? (
        <div className="space-y-4">
          {link && (
            <div>
              <p className={labelClass} style={labelStyle}>For a Fetch website: Home folders → Import → Link</p>
              <CopyLinkField label="Share link" url={link} />
              {share.code && (
                <p className="mt-1.5 text-xs" style={{ color: "var(--text-mute)" }}>
                  On this website the code alone works: <span className="font-mono tabular-nums" style={{ color: "var(--text)" }}>{share.code}</span>
                </p>
              )}
            </div>
          )}
          {tvUrl && (
            <div>
              <p className={labelClass} style={labelStyle}>For a TV: Edit folders → Import → URL</p>
              <CopyLinkField label="TV import address" url={tvUrl} />
            </div>
          )}
          <p className="text-xs" style={{ color: "var(--text-mute)" }}>
            Lasts until {new Date(share.expiresAt).toLocaleDateString(undefined, { weekday: "long", month: "long", day: "numeric" })}.
            Turn it off in <Link to="/share-setup" className="underline underline-offset-2 hover:text-[var(--text)]">Share my setup</Link>.
          </p>
          <button type="button" className="btn-secondary btn-sm" onClick={() => setShare(null)}>Make another</button>
        </div>
      ) : (
        <>
          {saved.length === 0 ? (
            <p className="text-sm" style={{ color: "var(--text-dim)" }}>Save a folder row first, then share it here.</p>
          ) : (
            <ul className="-mx-2 max-h-72 space-y-0.5 overflow-y-auto" aria-label="Folder rows to share">
              {saved.map((row) => (
                <RowChoice
                  key={row.id}
                  row={row}
                  checked={chosen.has(row.id)}
                  detail={emptyAfter(row) ? "Only your own lists fill it, so it would arrive empty and is left out" : undefined}
                  onToggle={() =>
                    setChosen((was) => {
                      const next = new Set(was);
                      if (next.has(row.id)) next.delete(row.id);
                      else next.add(row.id);
                      return next;
                    })
                  }
                />
              ))}
            </ul>
          )}

          {addonUrls.length > 0 && (
            <label className="flex items-start gap-2 text-sm" style={{ color: "var(--text)" }}>
              <input type="checkbox" role="switch" className="switch-control mt-0.5" checked={keepAddonUrls} onChange={(e) => setKeepAddonUrls(e.target.checked)} />
              <span>
                Include addon addresses
                <span className="block text-xs" style={{ color: "var(--text-mute)" }}>
                  So addon folders fill on a TV without the addon. Leave off unless the addons are public.
                </span>
              </span>
            </label>
          )}

          {notes.map((note) => (
            <p
              key={note.text}
              role={note.warn ? "alert" : undefined}
              className={`text-xs leading-relaxed ${note.warn ? "flex items-start gap-1.5 text-danger" : ""}`}
              style={note.warn ? undefined : { color: "var(--text-mute)" }}
            >
              {note.warn && <AlertCircle size={13} className="mt-0.5 flex-none" />}
              {note.text}
            </p>
          ))}

          {dirty && (
            <p className="flex items-start gap-1.5 text-xs" style={{ color: "var(--text-dim)" }}>
              <AlertCircle size={13} className="mt-0.5 flex-none" /> You have unsaved changes. The link and the file share what is saved.
            </p>
          )}
          {error && <p role="alert" className="text-sm text-danger">{error}</p>}

          <div className="flex flex-wrap gap-2">
            <button type="button" className="btn-primary btn-sm" disabled={busy || !profileId || prepared.rows.length === 0} onClick={() => void createLink()}>
              {busy ? <DotSpinner size={14} /> : <Share2 size={14} />} Create link
            </button>
            <button
              type="button"
              className="btn-secondary btn-sm"
              disabled={prepared.rows.length === 0}
              onClick={() => downloadFile(json, "home-folders.json", "application/json")}
            >
              <Download size={14} /> Download file
            </button>
            <button
              type="button"
              className="btn-secondary btn-sm"
              disabled={prepared.rows.length === 0}
              onClick={() => {
                void copyText(json).then(() => {
                  setCopied(true);
                  window.setTimeout(() => setCopied(false), 2000);
                });
              }}
            >
              {copied ? "Copied" : "Copy JSON"}
            </button>
          </div>
        </>
      )}
    </section>
  );
}
