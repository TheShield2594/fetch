import { userMessage } from "../../utils/userMessage";
import { useCallback, useState } from "react";
import { DotSpinner } from "../DotSpinner";
import { AlertCircle, Globe, LogOut, Tv } from "lucide-react";
import { api, type SignIn } from "../../api";
import { useResource } from "../../hooks/useResource";
import { useToast } from "../../hooks/useToast";
import { timeAgo } from "../../utils/timeAgo";
import { describeUserAgent } from "../../utils/userAgent";
import { ConfirmReview } from "../ConfirmReview";

const formatDate = (iso: string) => new Date(iso).toLocaleDateString(undefined, { dateStyle: "medium" });

// The newest read wins: useResource drops an older answer that comes back
// late, so a signed-out row can't reappear.
const fetchSignIns = async () => (await api.getSignIns()).sessions;
const SIGN_INS_LOAD_MESSAGE = "Could not load where you're signed in.";

const nameOf = (signIn: SignIn) => (signIn.kind === "tv" ? signIn.name : describeUserAgent(signIn.userAgent));

function describeSignIn(signIn: SignIn): string {
  if (signIn.kind === "tv") {
    const seen = signIn.lastUsedAt ? `Last seen ${timeAgo(signIn.lastUsedAt)}` : "Not seen since pairing";
    return [`TV${signIn.appVersion ? ` · Fetch ${signIn.appVersion}` : ""}`, seen, `paired ${formatDate(signIn.createdAt)}`].join(" · ");
  }
  return [
    signIn.current ? "Active now" : `Last active ${timeAgo(signIn.lastUsedAt)}`,
    `signed in ${formatDate(signIn.createdAt)}`,
    signIn.ipAddress ? `from ${signIn.ipAddress}` : null,
  ]
    .filter(Boolean)
    .join(" · ");
}

function SignInRow({ signIn, onEnded }: { signIn: SignIn; onEnded: () => void }) {
  const [confirming, setConfirming] = useState(false);
  const [ending, setEnding] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const name = nameOf(signIn);

  const end = async () => {
    setEnding(true);
    setError(null);
    try {
      if (signIn.kind === "tv") await api.revokeDevice(signIn.id);
      else await api.revokeSession(signIn.id);
      onEnded();
    } catch (err) {
      setError(userMessage(err, "Could not sign that out."));
      setEnding(false);
    }
  };

  return (
    <li className="rounded-xl border px-3 py-2.5 border-line bg-page-1">
      <div className="flex items-center gap-3">
        {signIn.kind === "tv" ? (
          <Tv size={18} className="flex-none text-ink-mute" />
        ) : (
          <Globe size={18} className="flex-none text-ink-mute" />
        )}
        <div className="min-w-0 flex-1">
          <p className="truncate text-sm font-medium text-ink">
            {name}
            {signIn.current && <span className="ml-2 text-xs text-accent-text">This browser</span>}
          </p>
          <p className="text-xs text-ink-mute">{describeSignIn(signIn)}</p>
        </div>
        {!signIn.current && !confirming && (
          <button
            type="button"
            onClick={() => setConfirming(true)}
            aria-label={`Sign out ${name}`}
            className="btn-secondary btn-sm flex-none"
          >
            Sign out
          </button>
        )}
      </div>
      {confirming && (
        <ConfirmReview
          label={`Sign out ${name}?`}
          message={
            signIn.kind === "tv" ? (
              <>Sign out <strong>{name}</strong>? It will need pairing again to use this account.</>
            ) : (
              <>Sign out <strong>{name}</strong>? Whoever is using it will have to sign in again.</>
            )
          }
          confirmLabel="Sign out"
          icon={<LogOut size={14} />}
          onConfirm={() => void end()}
          onCancel={() => setConfirming(false)}
          busy={ending}
          error={error}
        />
      )}
    </li>
  );
}

/** What stopping an account's links means, wherever it is offered. */
export const STOP_LINKS =
  "Also stop my old links: Stremio addon and calendar addresses, shared lists and setups, the media server webhook key " +
  "and unused invites. Choose this if someone else may have copied them. You'll need to add the new ones where you use them.";

/**
 * Settings → Account → "Where you're signed in": every browser session and
 * every paired TV, each of which can be signed out, and a way to sign out
 * everywhere but here.
 */
export function SignInsSettings({ epoch = 0, onChanged }: { epoch?: number; onChanged?: () => void }) {
  // A new `epoch` (something else on the page changed the account) asks again.
  const loadSignIns = useCallback(() => fetchSignIns(), [epoch]); // eslint-disable-line react-hooks/exhaustive-deps
  const loaded = useResource(loadSignIns, SIGN_INS_LOAD_MESSAGE);
  const signIns = loaded.data;
  const error = loaded.error;
  const load = loaded.reload;
  const [confirmingAll, setConfirmingAll] = useState(false);
  const [includeTvs, setIncludeTvs] = useState(false);
  const [revokeAccessTokens, setRevokeAccessTokens] = useState(true);
  const [replaceLinks, setReplaceLinks] = useState(false);
  const [endingAll, setEndingAll] = useState(false);
  const [allError, setAllError] = useState<string | null>(null);
  const { showToast } = useToast();

  const others = signIns?.filter((s) => !s.current) ?? [];
  const otherBrowsers = others.filter((s) => s.kind === "browser").length;
  const tvs = others.filter((s) => s.kind === "tv").length;

  // With no other browser signed in, the only thing the bulk action can end is
  // the TVs, so it says so and does that rather than offering a default that
  // signs nothing out.
  const tvsOnly = otherBrowsers === 0;
  const endAll = async () => {
    setEndingAll(true);
    setAllError(null);
    try {
      const result = await api.revokeOtherSessions({
        includeTvs: tvsOnly || includeTvs,
        // "Sign out all TVs" says nothing about tokens, so it leaves them.
        revokeAccessTokens: !tvsOnly && revokeAccessTokens,
        replaceLinks: !tvsOnly && replaceLinks,
      });
      const parts = [
        result.browsers > 0 && `${result.browsers} ${result.browsers === 1 ? "browser" : "browsers"}`,
        result.tvs > 0 && `${result.tvs} ${result.tvs === 1 ? "TV" : "TVs"}`,
      ].filter(Boolean);
      const done = [
        parts.length > 0 && `signed out ${parts.join(" and ")}`,
        result.accessTokens > 0 &&
          `deleted ${result.accessTokens} access ${result.accessTokens === 1 ? "token" : "tokens"}`,
        !tvsOnly && replaceLinks && "stopped your old links",
      ]
        .filter(Boolean)
        .join(", ");
      showToast(done ? done.charAt(0).toUpperCase() + done.slice(1) : "Nothing else was signed in");
      setConfirmingAll(false);
      setIncludeTvs(false);
      setRevokeAccessTokens(true);
      setReplaceLinks(false);
      load();
      onChanged?.();
    } catch (err) {
      setAllError(userMessage(err, "Could not sign out everywhere."));
    } finally {
      setEndingAll(false);
    }
  };

  if (error) {
    return (
      <div className="space-y-2">
        <p role="alert" className="flex items-center gap-2 text-sm text-danger"><AlertCircle size={16} /> {error}</p>
        <button type="button" onClick={load} className="btn-secondary btn-sm">Try again</button>
      </div>
    );
  }
  if (!signIns) {
    return (
      <p className="flex items-center gap-2 text-sm text-ink-dim">
        <DotSpinner size={16} /> Loading…
      </p>
    );
  }

  return (
    <div className="space-y-3">
      <p className="text-sm text-ink-dim">
        Browsers stay signed in for 30 days after they were last used, and never more than 90 days. TVs stay signed in
        until you sign them out.
      </p>
      <ul className="space-y-2" aria-label="Where you're signed in">
        {signIns.map((signIn) => (
          <SignInRow
            key={`${signIn.kind}-${signIn.id}`}
            signIn={signIn}
            onEnded={() => {
              showToast(`Signed out ${nameOf(signIn)}`);
              load();
              onChanged?.();
            }}
          />
        ))}
      </ul>
      {others.length > 0 &&
        (confirmingAll ? (
          <ConfirmReview
            label={tvsOnly ? "Sign out all TVs?" : "Sign out everywhere else?"}
            className="space-y-3"
            message={
              tvsOnly ? (
                <>
                  Sign out {tvs === 1 ? "the TV" : `all ${tvs} TVs`}? {tvs === 1 ? "It" : "They"} will need pairing again.
                  This browser stays signed in.
                </>
              ) : (
                <>Sign out every other browser ({otherBrowsers})? This browser stays signed in.</>
              )
            }
            confirmLabel={tvsOnly ? "Sign out all TVs" : "Sign out everywhere else"}
            icon={<LogOut size={14} />}
            onConfirm={() => void endAll()}
            onCancel={() => {
              setConfirmingAll(false);
              setIncludeTvs(false);
              setRevokeAccessTokens(true);
              setReplaceLinks(false);
            }}
            busy={endingAll}
            error={allError}
          >
            {tvs > 0 && !tvsOnly && (
              <label className="flex items-start gap-2 text-sm text-ink-dim">
                <input type="checkbox" checked={includeTvs} onChange={(e) => setIncludeTvs(e.target.checked)} className="mt-0.5" />
                <span>
                  Sign out {tvs === 1 ? "the TV" : `all ${tvs} TVs`} too. {tvs === 1 ? "It" : "They"} will need pairing again.
                </span>
              </label>
            )}
            {!tvsOnly && (
              <label className="flex items-start gap-2 text-sm text-ink-dim">
                <input type="checkbox" checked={replaceLinks} onChange={(e) => setReplaceLinks(e.target.checked)} className="mt-0.5" />
                <span>{STOP_LINKS}</span>
              </label>
            )}
            {!tvsOnly && (
              <label className="flex items-start gap-2 text-sm text-ink-dim">
                <input
                  type="checkbox"
                  checked={revokeAccessTokens}
                  onChange={(e) => setRevokeAccessTokens(e.target.checked)}
                  className="mt-0.5"
                />
                <span>Delete my access tokens too. Any script using one stops working.</span>
              </label>
            )}
          </ConfirmReview>
        ) : (
          <button type="button" onClick={() => setConfirmingAll(true)} className="btn-secondary">
            <LogOut size={16} /> {tvsOnly ? "Sign out all TVs" : "Sign out everywhere else"}
          </button>
        ))}
    </div>
  );
}
