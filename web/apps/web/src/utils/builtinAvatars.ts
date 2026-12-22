/**
 * The avatars a profile can wear, the same set the TV ships in its APK
 * (`BundledAvatars.kt`), so a picture chosen here is the one the TV draws. The
 * images are copied into `public/avatars/` from the app's assets.
 *
 * Artwork: made for Fetch with Higgsfield, see `docs/avatars.md` at the repo root.
 */

export type BuiltinAvatar = { id: string; name: string; category: "animals" | "characters" | "fun"; bgColor: string };

export const BUILTIN_AVATARS: BuiltinAvatar[] = [
  { id: "fetch:fox", name: "Fox", category: "animals", bgColor: "#F4511E" },
  { id: "fetch:cat", name: "Cat", category: "animals", bgColor: "#8E24AA" },
  { id: "fetch:dog", name: "Dog", category: "animals", bgColor: "#8D6E63" },
  { id: "fetch:panda", name: "Panda", category: "animals", bgColor: "#43A047" },
  { id: "fetch:koala", name: "Koala", category: "animals", bgColor: "#78909C" },
  { id: "fetch:lion", name: "Lion", category: "animals", bgColor: "#00897B" },
  { id: "fetch:tiger", name: "Tiger", category: "animals", bgColor: "#00838F" },
  { id: "fetch:frog", name: "Frog", category: "animals", bgColor: "#00897B" },
  { id: "fetch:owl", name: "Owl", category: "animals", bgColor: "#5C6BC0" },
  { id: "fetch:penguin", name: "Penguin", category: "animals", bgColor: "#1E88E5" },
  { id: "fetch:unicorn", name: "Unicorn", category: "animals", bgColor: "#D81B60" },
  { id: "fetch:dragon", name: "Dragon", category: "animals", bgColor: "#C62828" },
  { id: "fetch:octopus", name: "Octopus", category: "animals", bgColor: "#8E24AA" },
  { id: "fetch:monkey", name: "Monkey", category: "animals", bgColor: "#00796B" },
  { id: "fetch:rabbit", name: "Rabbit", category: "animals", bgColor: "#EC407A" },
  { id: "fetch:bear", name: "Bear", category: "animals", bgColor: "#A86400" },
  { id: "fetch:hamster", name: "Hamster", category: "animals", bgColor: "#5C6BC0" },
  { id: "fetch:sloth", name: "Sloth", category: "animals", bgColor: "#558B2F" },
  { id: "fetch:dinosaur", name: "Dinosaur", category: "animals", bgColor: "#C25E00" },
  { id: "fetch:butterfly", name: "Butterfly", category: "animals", bgColor: "#00838F" },
  { id: "fetch:robot", name: "Robot", category: "characters", bgColor: "#546E7A" },
  { id: "fetch:alien", name: "Alien", category: "characters", bgColor: "#7B1FA2" },
  { id: "fetch:ghost", name: "Ghost", category: "characters", bgColor: "#5E35B1" },
  { id: "fetch:space_invader", name: "Space Invader", category: "characters", bgColor: "#0277BD" },
  { id: "fetch:cool", name: "Cool", category: "characters", bgColor: "#1E88E5" },
  { id: "fetch:pumpkin", name: "Pumpkin", category: "characters", bgColor: "#4527A0" },
  { id: "fetch:rocket", name: "Rocket", category: "fun", bgColor: "#F4511E" },
  { id: "fetch:star", name: "Star", category: "fun", bgColor: "#3949AB" },
  { id: "fetch:pizza", name: "Pizza", category: "fun", bgColor: "#00897B" },
  { id: "fetch:popcorn", name: "Popcorn", category: "fun", bgColor: "#1E88E5" },
  { id: "fetch:controller", name: "Controller", category: "fun", bgColor: "#455A64" },
  { id: "fetch:guitar", name: "Guitar", category: "fun", bgColor: "#6A1B9A" },
  { id: "fetch:soccer", name: "Soccer", category: "fun", bgColor: "#43A047" },
  { id: "fetch:basketball", name: "Basketball", category: "fun", bgColor: "#3949AB" },
  { id: "fetch:rainbow", name: "Rainbow", category: "fun", bgColor: "#00796B" },
  { id: "fetch:cactus", name: "Cactus", category: "fun", bgColor: "#558B2F" },
  { id: "fetch:sun", name: "Sun", category: "fun", bgColor: "#1565C0" },
  { id: "fetch:crystal_ball", name: "Crystal Ball", category: "fun", bgColor: "#263238" },
  { id: "fetch:clapper", name: "Clapper", category: "fun", bgColor: "#37474F" },
  { id: "fetch:donut", name: "Donut", category: "fun", bgColor: "#D81B60" },
];

const BY_ID = new Map(BUILTIN_AVATARS.map((avatar) => [avatar.id, avatar]));

export const builtinAvatar = (id: string | null | undefined): BuiltinAvatar | null => (id ? BY_ID.get(id) ?? null : null);

/** The two sizes the web ships (see `scripts/avatars/web_sizes.py`). */
export type AvatarSize = 64 | 128;

export const avatarImageUrl = (id: string, size: AvatarSize = 64): string =>
  `/avatars/${size}/${id.replace(/^fetch:/, "")}.webp`;

/**
 * `src` and `srcSet` for an avatar drawn at most 64 CSS px across: the 64px
 * file, and the 128px one on a 2x screen.
 */
export const avatarImageSources = (id: string) => ({
  src: avatarImageUrl(id, 64),
  srcSet: `${avatarImageUrl(id, 64)} 1x, ${avatarImageUrl(id, 128)} 2x`,
});

/**
 * The colours a profile can pick, on every client (`PROFILE_AVATAR_COLORS` in
 * :shared). Muted mid-tones that each carry a white initial at 5:1 or better,
 * and none of them the accent, so a profile chip never reads as a button.
 */
export const PROFILE_COLORS: { hex: string; name: string }[] = [
  { hex: "#9A3F36", name: "Crimson" },
  { hex: "#35577F", name: "Ocean" },
  { hex: "#5B4A86", name: "Violet" },
  { hex: "#2F6B4A", name: "Emerald" },
  { hex: "#8A6416", name: "Amber" },
  { hex: "#8A3F62", name: "Rose" },
  { hex: "#2A6A73", name: "Cyan" },
  { hex: "#6D4C41", name: "Brown" },
];

/** The palette before it was muted, in the same order. */
const LEGACY_PROFILE_COLORS = ["#E53935", "#1E88E5", "#8E24AA", "#43A047", "#FFB300", "#D81B60", "#00ACC1", "#6D4C41"];

/**
 * Avatars' backgrounds from when their pictures were in full colour, and the
 * shade each has now: white pictures don't show on the old ones, and profiles
 * set up on a TV still have them saved. Mirrors :shared.
 */
const RETIRED_AVATAR_BACKGROUNDS: Record<string, string> = {
  "#F9A825": "#C25E00",
  "#7CB342": "#558B2F",
  "#689F38": "#558B2F",
  "#26A69A": "#00796B",
};

/**
 * The colour to draw for a stored hex: one from the old bright palette takes
 * its muted shade, and an avatar's old background its darker one, so a profile
 * made before the change matches one made after.
 */
export function profileColor(hex: string): string {
  const stored = hex.trim().toUpperCase();
  const index = LEGACY_PROFILE_COLORS.indexOf(stored);
  return (index >= 0 ? PROFILE_COLORS[index]?.hex : RETIRED_AVATAR_BACKGROUNDS[stored]) ?? hex;
}
