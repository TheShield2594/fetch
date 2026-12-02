import { PROFILE_COLORS } from "./builtinAvatars";

/**
 * What a profile looks like when it has chosen neither a colour nor a picture
 * (see `ProfileAvatar`, which prefers those).
 *
 * Two byte-identical copies of this lived in `ProfileSwitcher.tsx` and
 * `settings/ProfileSettings.tsx`, which is two places for a colour to drift and
 * for the same profile to be drawn in two different ones on two screens.
 */

/** The same palette a profile picks from, so a derived colour is one it could have chosen. */
const AVATAR_COLORS = PROFILE_COLORS.map((color) => color.hex) as [string, ...string[]];

/**
 * A stable colour for `name`, picked from a small palette.
 *
 * Derived rather than stored, for the profiles that predate `avatarColorHex`:
 * hashing the name means the same profile is the same colour on every device
 * without anything being synced.
 */
export function avatarColor(name: string): string {
  let hash = 0;
  for (let i = 0; i < name.length; i++) hash = (hash * 31 + name.charCodeAt(i)) | 0;
  return AVATAR_COLORS[Math.abs(hash) % AVATAR_COLORS.length] ?? AVATAR_COLORS[0];
}

/** The letters drawn inside the circle. */
export function initials(name: string): string {
  return name.trim().slice(0, 2).toUpperCase();
}
