import type { Profile } from "../api";
import { avatarColor, initials } from "../utils/avatar";
import { avatarImageSources, avatarImageUrl, builtinAvatar, profileColor } from "../utils/builtinAvatars";

const SIZES = {
  // The rail's row: one letter at the 12px floor rather than two below it.
  xs: "h-6 w-6 text-2xs",
  sm: "h-8 w-8 text-xs",
  md: "h-10 w-10 text-sm",
  lg: "h-16 w-16 text-lg",
  // "Who's watching?": the illustrated avatars are the picker's hero, 96px on a
  // phone and 128px from `sm`.
  xl: "h-24 w-24 text-3xl sm:h-32 sm:w-32 sm:text-4xl",
} as const;

/**
 * A profile's circle, drawn the way the TV draws it: the chosen built-in
 * avatar on its own background, or the initials on the profile's colour. A
 * profile that has chosen neither falls back to the colour derived from its
 * name, as it always has.
 *
 * The one way a profile is drawn — the picker, Settings, the rail and the phone
 * header all use it, so the avatar chosen on the TV is the one seen everywhere.
 */
export function ProfileAvatar({
  profile,
  size = "sm",
}: {
  profile: Pick<Profile, "name" | "avatarColorHex" | "avatarId">;
  size?: keyof typeof SIZES;
}) {
  const avatar = builtinAvatar(profile.avatarId);
  const background = profile.avatarColorHex ? profileColor(profile.avatarColorHex) : (avatar?.bgColor ?? avatarColor(profile.name));
  return (
    <span
      aria-hidden="true"
      className={`flex flex-none items-center justify-center overflow-hidden rounded-full font-bold text-white ${SIZES[size]}`}
      style={{ backgroundColor: background }}
    >
      {avatar ? (
        <img
          // The picker's circles are up to 100px across: always the 128px file.
          {...(size === "xl" ? { src: avatarImageUrl(avatar.id, 128) } : avatarImageSources(avatar.id))}
          alt=""
          className="h-[78%] w-[78%] object-contain"
          loading="lazy"
        />
      ) : (
        size === "xs" ? initials(profile.name).charAt(0) : initials(profile.name)
      )}
    </span>
  );
}
