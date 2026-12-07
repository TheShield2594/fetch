import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties } from "react";
import { createPortal } from "react-dom";
import { Link } from "react-router";
import { ChevronRight, Download, Lock, LogOut, Palette, Users, UserCog, Keyboard } from "lucide-react";
import { api } from "../api";
import { lockActiveProfile, useIsKidsProfile, useProfile } from "../hooks/useProfile";
import { useEscapeKey } from "../hooks/useEscapeKey";
import { openShortcutsSheet } from "./ShortcutsSheet";
import { MANUAL_INSTALL_HINT, useInstallOffer } from "../hooks/useInstallOffer";
import { ProfileAvatar } from "./ProfileAvatar";
import { ThemePicker } from "./ThemePicker";
import { KidsChip } from "./profile/ProfileBadges";

const ROW =
  "flex w-full items-center gap-3 rounded-lg px-3 py-2 text-left text-sm transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:bg-[var(--surface-strong)] focus-visible:ring-2 focus-visible:ring-focus";

/** The menu itself, fetched when the profile button is first pointed at or opened. */
export function ProfileMenuPanel({
  variant,
  triggerRef,
  onClose,
}: {
  variant: "header" | "rail";
  triggerRef: React.RefObject<HTMLButtonElement | null>;
  onClose: (refocus: boolean) => void;
}) {
  const { profile, openSwitcher } = useProfile();
  // A kids profile is kept out of Settings (see KidsGate): no rows into it.
  const isKids = useIsKidsProfile();
  const { state: installState, install } = useInstallOffer();
  const [installHint, setInstallHint] = useState<string | null>(null);
  const [signingOut, setSigningOut] = useState(false);
  // Sign out asks first, in place (#1214): one click used to end the session.
  const [confirmingSignOut, setConfirmingSignOut] = useState(false);
  const confirmingRef = useRef(false);
  const signingOutRef = useRef(false);
  useEffect(() => {
    confirmingRef.current = confirmingSignOut;
    signingOutRef.current = signingOut;
  }, [confirmingSignOut, signingOut]);
  const signOutRowRef = useRef<HTMLButtonElement>(null);
  const cancelSignOutRef = useRef<HTMLButtonElement>(null);
  // Set when the confirm closes by Cancel or Esc, so focus goes back to the row.
  const refocusSignOut = useRef(false);
  const panelRef = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState<CSSProperties>({ visibility: "hidden" });

  // The latest close, read when an event needs it, so the listeners below are
  // added once — re-adding them on every render also re-ran the focus move.
  const onCloseRef = useRef(onClose);
  useEffect(() => {
    onCloseRef.current = onClose;
  }, [onClose]);

  const cancelSignOut = () => {
    refocusSignOut.current = true;
    setConfirmingSignOut(false);
  };

  // Esc backs out of the sign-out question first, then closes the menu.
  useEscapeKey(() => {
    if (confirmingRef.current) {
      // A sign-out already sent can't be taken back: Esc leaves it showing
      // busy, as its disabled Cancel does.
      if (!signingOutRef.current) cancelSignOut();
      return;
    }
    onCloseRef.current(true);
  });

  // Into the question on Cancel, the safe choice under a keyboard; back to the
  // row when it is withdrawn.
  useEffect(() => {
    if (confirmingSignOut) {
      cancelSignOutRef.current?.focus();
    } else if (refocusSignOut.current) {
      refocusSignOut.current = false;
      signOutRowRef.current?.focus();
    }
  }, [confirmingSignOut]);

  // Fixed to the trigger and portalled to <body>: the rail clips its own
  // overflow, so a menu opened inside it would be cut at the rail's edge.
  useLayoutEffect(() => {
    const place = () => {
      const rect = triggerRef.current?.getBoundingClientRect();
      if (!rect) return;
      setPosition(
        variant === "header"
          ? { top: rect.bottom + 8, right: Math.max(8, window.innerWidth - rect.right) }
          : { bottom: Math.max(8, window.innerHeight - rect.bottom), left: rect.right + 8 }
      );
    };
    place();
    window.addEventListener("resize", place);
    return () => window.removeEventListener("resize", place);
  }, [triggerRef, variant]);

  // Into the menu once it is placed and visible: before that it is
  // `visibility: hidden`, which can't take focus, so a focus on mount went
  // nowhere and left keyboard users on the trigger with the menu open at the
  // end of <body>, 25 tabs away.
  const placed = position.visibility !== "hidden";
  useEffect(() => {
    if (placed) panelRef.current?.querySelector<HTMLElement>("button, a, input")?.focus();
  }, [placed]);

  // Up and down through the items, Home and End to either end, as a menu
  // moves; Tab still leaves, which closes it (below).
  const onMenuKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(e.key)) return;
    // Only what is showing: some rows are hidden under a finger.
    const items = Array.from(panelRef.current?.querySelectorAll<HTMLElement>("button:not(:disabled), a[href]") ?? []).filter(
      (el) => getComputedStyle(el).display !== "none"
    );
    if (items.length === 0) return;
    e.preventDefault();
    const at = items.indexOf(document.activeElement as HTMLElement);
    const next =
      e.key === "Home" ? 0
      : e.key === "End" ? items.length - 1
      : e.key === "ArrowDown" ? (at + 1) % items.length
      : (at - 1 + items.length) % items.length;
    items[next]?.focus();
  };

  useEffect(() => {
    const onPointerDown = (e: PointerEvent) => {
      const target = e.target as Node;
      if (panelRef.current?.contains(target) || triggerRef.current?.contains(target)) return;
      onCloseRef.current(false);
    };
    // Tabbing out of the panel closes it rather than leaving it open behind
    // the focus.
    const panel = panelRef.current;
    const onFocusOut = (e: FocusEvent) => {
      const next = e.relatedTarget as Node | null;
      if (next && !panel?.contains(next) && !triggerRef.current?.contains(next)) onCloseRef.current(false);
    };
    document.addEventListener("pointerdown", onPointerDown);
    panel?.addEventListener("focusout", onFocusOut);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      panel?.removeEventListener("focusout", onFocusOut);
    };
  }, [triggerRef]);

  const signOut = async () => {
    setSigningOut(true);
    try {
      await api.logout();
    } catch {
      // Signed out on this device regardless; the server forgets the session
      // when it next expires.
    } finally {
      window.dispatchEvent(new Event("fetch:unauthorized"));
    }
  };

  const canInstall = installState === "prompt" || installState === "ios";

  return createPortal(
    <div
      ref={panelRef}
      role="dialog"
      aria-label="Profile"
      onKeyDown={onMenuKeyDown}
      className="overlay-dialog fixed z-[60] w-[17rem] max-w-[calc(100vw-1rem)] rounded-2xl p-1.5 shadow-e2"
      style={{
        ...position,
        background: "var(--bg-1)",
        border: "1px solid var(--border-strong)",
        transformOrigin: variant === "header" ? "top right" : "bottom left",
      }}
    >
      {/* Who this is, and the way to their own page: totals, lists,
          connected services and export. */}
      {profile && (
        <Link
          to="/profile"
          onClick={() => onClose(false)}
          className="flex items-center gap-3 rounded-lg px-3 pb-2.5 pt-2 transition-colors hover:bg-[var(--surface-strong)] focus:outline-none focus-visible:bg-[var(--surface-strong)] focus-visible:ring-2 focus-visible:ring-focus"
        >
          <ProfileAvatar profile={profile} size="md" />
          <span className="min-w-0 flex-1">
            <span className="flex items-center gap-1.5">
              <span className="truncate text-callout font-semibold" style={{ color: "var(--text)" }}>{profile.name}</span>
              {isKids && <KidsChip />}
            </span>
            <span className="block text-xs" style={{ color: "var(--text-mute)" }}>Your profile</span>
          </span>
          <ChevronRight className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-mute)" }} />
        </Link>
      )}

      <button
        type="button"
        className={ROW}
        style={{ color: "var(--text)" }}
        onClick={() => {
          onClose(false);
          openSwitcher();
        }}
      >
        <Users className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
        Switch profile
      </button>
      {/* Only a PIN profile has anything to lock: without a PIN the picker
          would open it again with a tap. Locking keeps the account signed in. */}
      {profile?.hasPin && (
        <button
          type="button"
          className={ROW}
          style={{ color: "var(--text)" }}
          onClick={() => {
            onClose(false);
            lockActiveProfile();
          }}
        >
          <Lock className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          Lock {profile.name}
        </button>
      )}
      {!isKids && (
        <Link
          to="/settings?section=profile"
          className={ROW}
          style={{ color: "var(--text)" }}
          onClick={() => onClose(false)}
        >
          <UserCog className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          Manage profiles
        </Link>
      )}

      <div className="my-1.5 border-t" style={{ borderColor: "var(--border)" }} />

      <div className="px-3 pb-1 pt-1.5">
        <p className="mb-2 text-xs font-medium" style={{ color: "var(--text-dim)" }}>
          Theme
        </p>
        <ThemePicker layout="dots" />
      </div>
      {!isKids && (
        <Link
          to="/settings?section=appearance"
          className={ROW}
          style={{ color: "var(--text)" }}
          onClick={() => onClose(false)}
        >
          <Palette className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          Appearance
        </Link>
      )}
      {/* Where someone looking for a quicker way would look; not on a touch
          screen, which has no keys to press. */}
      {!isKids && (
        <button
          type="button"
          className={`${ROW} hidden [@media(pointer:fine)]:flex`}
          style={{ color: "var(--text)" }}
          onClick={() => {
            onClose(false);
            openShortcutsSheet();
          }}
        >
          <Keyboard className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          <span className="flex-1">Keyboard shortcuts</span>
          <kbd className="rounded px-1.5 text-2xs font-medium" style={{ background: "var(--surface-strong)", color: "var(--text-dim)" }}>?</kbd>
        </button>
      )}
      {canInstall && (
        <button
          type="button"
          className={ROW}
          style={{ color: "var(--text)" }}
          onClick={() =>
            void install().then((prompted) => {
              if (prompted) onClose(false);
              else setInstallHint(installState === "ios" ? MANUAL_INSTALL_HINT.ios : MANUAL_INSTALL_HINT.other);
            })
          }
        >
          <Download className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          {installState === "ios" ? "Add to Home Screen" : "Install app"}
        </button>
      )}
      {installHint && (
        <p role="status" className="px-3 pb-1.5 text-xs" style={{ color: "var(--text-dim)" }}>
          {installHint}
        </p>
      )}

      <div className="my-1.5 border-t" style={{ borderColor: "var(--border)" }} />

      {confirmingSignOut ? (
        <div role="group" aria-label="Sign out?" className="space-y-2 px-3 py-2">
          <p className="text-sm" style={{ color: "var(--text)" }}>Sign out?</p>
          <div className="flex gap-2">
            <button type="button" className="btn-danger btn-sm" disabled={signingOut} onClick={() => void signOut()}>
              <LogOut size={14} aria-hidden="true" /> Sign out
            </button>
            <button
              ref={cancelSignOutRef}
              type="button"
              className="btn-secondary btn-sm"
              disabled={signingOut}
              onClick={cancelSignOut}
            >
              Cancel
            </button>
          </div>
        </div>
      ) : (
        <button
          ref={signOutRowRef}
          type="button"
          className={ROW}
          style={{ color: "var(--text)" }}
          onClick={() => setConfirmingSignOut(true)}
        >
          <LogOut className="h-4 w-4 flex-none" aria-hidden="true" style={{ color: "var(--text-dim)" }} />
          Sign out
        </button>
      )}
    </div>,
    document.body
  );
}
