import { type List, ListKind, ListMemberRole } from "@prisma/client";
import type { FastifyReply } from "fastify";
import { prisma } from "./prisma.js";

/*
 * Who may do what to a list (#1016). A list belongs to one profile, its owner;
 * a custom list can also be shared with other profiles in the owner's account,
 * each either to view it or to edit it (add, remove and arrange its titles).
 * Everything else about a list (its name, its description and sort, deleting
 * it, linking it to a service, its public link) stays the owner's.
 *
 * Only the routes a collaborator opens a shared list through read this. Every
 * other list query in the API (GET /lists, Stremio, Home folders, collections,
 * export) is still scoped to the profile's own lists, so a shared list never
 * shows on a collaborator's TV or in their Stremio catalogs.
 */

export type ListRole = "owner" | "edit" | "view";
export type ListAccess = ListRole | "none";

const RANK: Record<ListAccess, number> = { none: 0, view: 1, edit: 2, owner: 3 };

/** Whether `access` covers what `needed` asks for: an owner can do anything an editor can, an editor anything a viewer can. */
export const allows = (access: ListAccess, needed: ListRole): boolean => RANK[access] >= RANK[needed];

type ProfileFacts = { accountId: string | null; isKidsProfile: boolean };

/**
 * Whether a membership row counts: the list is a custom one, both profiles are
 * in the same account (a profile from before accounts, with none, shares with
 * nobody), and neither is a kids profile. Checked on every read rather than
 * when the row is written, so a profile that later moves or becomes a kids
 * profile loses access without the row being touched.
 */
export const membershipCounts = (list: { kind: ListKind }, owner: ProfileFacts, member: ProfileFacts): boolean =>
  list.kind === ListKind.custom &&
  owner.accountId !== null &&
  owner.accountId === member.accountId &&
  !owner.isKidsProfile &&
  !member.isKidsProfile;

const PROFILE_FACTS = { select: { accountId: true, isKidsProfile: true } } as const;

/**
 * The list shared with `profileId`, and the role it was shared with, or null
 * when it isn't (or the share no longer counts). One query: the row, the
 * list, and both profiles.
 */
export const sharedListFor = async (
  listId: string,
  profileId: string
): Promise<{ list: List; role: "edit" | "view" } | null> => {
  const row = await prisma.listMember.findUnique({
    where: { listId_profileId: { listId, profileId } },
    include: { list: { include: { profile: PROFILE_FACTS } }, profile: PROFILE_FACTS },
  });
  if (!row) return null;
  const { profile: owner, ...list } = row.list;
  if (!membershipCounts(list, owner, row.profile)) return null;
  return { list, role: row.role === ListMemberRole.edit ? "edit" : "view" };
};

/** What `profileId` may do to the list: `owner`, `edit`, `view` or `none` (including a list that doesn't exist). */
export const listAccess = async (listId: string, profileId: string): Promise<ListAccess> => {
  const own = await prisma.list.findFirst({ where: { id: listId, profileId }, select: { id: true } });
  if (own) return "owner";
  return (await sharedListFor(listId, profileId))?.role ?? "none";
};

export const OWNER_ONLY = "Only the list's owner can do that";
export const VIEW_ONLY = "This list is shared with you to view, not to edit";

/**
 * The list, for a route that needs `needed` on it, or null once the reply is
 * sent: 404 when the profile has no access at all (a list shared with nobody
 * here reads as missing, as it did before sharing), 403 when it has some but
 * not enough. The owner's own list is looked up first, as every route did
 * before sharing, so the common case is the one query it always was.
 */
export const requireListAccess = async (
  reply: FastifyReply,
  listId: string,
  profileId: string,
  needed: ListRole
): Promise<{ list: List; access: ListRole } | null> => {
  const own = await prisma.list.findFirst({ where: { id: listId, profileId } });
  if (own) return { list: own, access: "owner" };
  const shared = await sharedListFor(listId, profileId);
  if (!shared) {
    reply.code(404).send({ error: "List not found" });
    return null;
  }
  if (!allows(shared.role, needed)) {
    reply.code(403).send({ error: needed === "owner" ? OWNER_ONLY : VIEW_ONLY });
    return null;
  }
  return { list: shared.list, access: shared.role };
};

/**
 * For the owner-only routes that hand the list to a helper scoped to the
 * owner (linking, sharing): answers 403 for a collaborator, so they are told
 * it isn't theirs to change rather than that the list is missing. True when
 * the reply was sent. Anyone else falls through to the helper's own 404.
 */
export const refuseCollaborator = async (reply: FastifyReply, listId: string, profileId: string): Promise<boolean> => {
  const access = await listAccess(listId, profileId);
  if (access === "edit" || access === "view") {
    reply.code(403).send({ error: OWNER_ONLY });
    return true;
  }
  return false;
};
