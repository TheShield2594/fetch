import { type ItemType, Prisma } from "@prisma/client";

/** Longest title kept: names above this are not names. */
const MAX_TITLE_LENGTH = 300;

/** A sent title as it is kept, or undefined for none. */
export const cleanItemTitle = (title: string | null | undefined): string | undefined =>
  title?.trim().slice(0, MAX_TITLE_LENGTH).trim() || undefined;

/**
 * Makes sure each title has its `Item` row, keeping a name sent with it only
 * where the row has none. The row is every account's, so a name from one
 * account must not replace what the others see.
 */
export const ensureItems = async (
  tx: Pick<Prisma.TransactionClient, "item" | "$executeRaw">,
  refs: { type: ItemType; imdbId: string; title?: string | null | undefined }[]
): Promise<void> => {
  const items = refs.map(({ type, imdbId, title }) => ({ type, imdbId, title: cleanItemTitle(title) }));
  await tx.item.createMany({
    data: items.map(({ type, imdbId, title }) => ({ type, imdbId, ...(title ? { title } : {}) })),
    skipDuplicates: true,
  });
  const titled = items.filter((item) => item.title);
  if (titled.length === 0) return;
  await tx.$executeRaw(Prisma.sql`
    UPDATE "Item" i
    SET title = v.title
    FROM unnest(
      ${titled.map((item) => item.type)}::text[],
      ${titled.map((item) => item.imdbId)}::text[],
      ${titled.map((item) => item.title!)}::text[]
    ) AS v(type, "imdbId", title)
    WHERE i.type::text = v.type AND i."imdbId" = v."imdbId" AND COALESCE(i.title, '') = ''
  `);
};
