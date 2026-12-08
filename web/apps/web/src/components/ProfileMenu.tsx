import { lazy, Suspense, useRef, useState } from "react";
import { useLocation } from "react-router";
import { useHistoryOverlay } from "../hooks/useHistoryOverlay";
import { useProfile } from "../hooks/useProfile";
import { ProfileAvatar } from "./ProfileAvatar";
import { KidsChip } from "./profile/ProfileBadges";
import { RAIL_LABEL_FADE, railLabelStyle } from "../utils/railLabel";
import { useTranslation } from "react-i18next";

const loadPanel = () => import("./ProfileMenuPanel");
// Off the cold start: fetched as the pointer or focus reaches the button, so
// it is usually here before the click.
const ProfileMenuPanel = lazy(() => loadPanel().then((m) => ({ default: m.ProfileMenuPanel })));

/**
 * The profile, as one control: its avatar, which opens a menu to switch
 * profile, change the theme, install the app, manage profiles and sign out.
 *
 * It replaces three things that each answered part of "who is this, and how
 * do I change how it looks": a palette button and an install pair in the
 * header of every page, and two different drawings of the profile — a generic
 * person on an accent gradient in the rail, the initial on the same gradient
 * on a phone — neither of which was the avatar the person chose on the TV.
 *
 * `header` is the phone's top-bar circle; `rail` is the desktop rail's footer
 * row, whose name shows when the rail is open.
 */
export function ProfileMenu({ variant, expanded = true }: { variant: "header" | "rail"; expanded?: boolean }) {
  const { t } = useTranslation();
  const { profile } = useProfile();
  // Open is a history entry, so Back closes the menu (#1075); one per variant,
  // since the rail's and the header's are both mounted. Mounted from the moment
  // it opens until its exit has played, which can outlast the entry.
  const menu = useHistoryOverlay(`profile-menu-${variant}`);
  const open = menu.isOpen;
  const [mounted, setMounted] = useState(open);
  const [wasOpen, setWasOpen] = useState(open);
  if (open !== wasOpen) {
    setWasOpen(open);
    if (open) setMounted(true);
  }
  const triggerRef = useRef<HTMLButtonElement>(null);
  const name = profile?.name ?? t("shell.profileMenu.fallbackName");
  // The profile's own page has no row in the rail or the tab bar: this control
  // is the way there, so it is what says you are on it (#1071).
  const current = useLocation().pathname === "/profile";

  const close = (refocus: boolean) => {
    setMounted(false);
    // Gone already if Back closed it, or a link replaced it with its page.
    menu.close();
    if (refocus) triggerRef.current?.focus();
  };

  return (
    <>
      <button
        ref={triggerRef}
        type="button"
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-current={current ? "page" : undefined}
        aria-label={profile ? t("shell.profileMenu.labelWithName", { name: profile.name }) : t("shell.profileMenu.label")}
        title={variant === "rail" && !expanded ? name : undefined}
        onClick={open ? menu.close : menu.open}
        onPointerEnter={() => void loadPanel()}
        onFocus={() => void loadPanel()}
        className={
          variant === "header"
            ? // The Settings circle's size and outline beside it, so the two read
              // as one pair and both are a full 44px under a finger (#1099).
              "tap-target flex h-11 w-11 flex-none items-center justify-center rounded-full transition-transform duration-fast active:scale-95 focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
            : "rail-row flex w-full items-center gap-2.5 rounded-lg px-2 py-[0.3125rem] text-footnote transition-colors hover:bg-[var(--surface)] focus:outline-none focus-visible:ring-2 focus-visible:ring-focus focus-ring-offset"
        }
        // Current, it looks like a current rail row (the fill the rail's
        // marker draws), and on a phone the circle takes an accent ring.
        style={
          variant === "rail"
            ? current
              ? { color: "var(--text)", background: "var(--surface-strong)" }
              : { color: "var(--text-dim)" }
            : { border: current ? "2px solid var(--accent)" : "1px solid var(--border-strong)", background: "var(--surface)" }
        }
      >
        {profile ? (
          <ProfileAvatar profile={profile} size={variant === "header" ? "sm" : "xs"} />
        ) : (
          // A neutral circle while the profile is still in flight: a coloured
          // one would be somebody's colour.
          <span
            aria-hidden="true"
            className={`flex-none rounded-full ${variant === "header" ? "h-8 w-8" : "h-6 w-6"}`}
            style={{ background: "var(--surface-strong)" }}
          />
        )}
        {variant === "rail" && (
          <span className={`flex min-w-0 items-center gap-1.5 whitespace-nowrap ${RAIL_LABEL_FADE}`} style={railLabelStyle(expanded)}>
            <span className="truncate">{name}</span>
            {profile?.parental?.isKidsProfile && <KidsChip />}
          </span>
        )}
      </button>
      {mounted && (
        <Suspense fallback={null}>
          <ProfileMenuPanel open={open} variant={variant} triggerRef={triggerRef} onClose={close} />
        </Suspense>
      )}
    </>
  );
}
