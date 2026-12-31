import type { Prisma } from "@prisma/client";

/** More lists than anyone keeps. It stops an account from filling the database with copies. */
export const MAX_LISTS_PER_PROFILE = 500;

/** How many titles a copy of a list takes: the most one reorder can arrange (routes/lists.ts). */
export const MAX_COPIED_ITEMS = 5_000;

export const TOO_MANY_LISTS_RESPONSE = {
  error: `A profile can have at most ${MAX_LISTS_PER_PROFILE} lists. Delete one first.`,
  code: "too_many_lists",
} as const;

export const COPY_TOO_LONG_RESPONSE = {
  error: `This list has more than ${MAX_COPIED_ITEMS.toLocaleString("en-US")} titles, too many to copy.`,
  code: "list_too_long",
} as const;

export const hasMostLists = async (client: Pick<Prisma.TransactionClient, "list">, profileId: string): Promise<boolean> =>
  (await client.list.count({ where: { profileId } })) >= MAX_LISTS_PER_PROFILE;
