/**
 * Collaborative lists (#1016): sharing a custom list with the other profiles
 * in the account, and leaving one shared with this profile. Apart from
 * `api/lists.ts`, which every page's first load carries, because only the
 * Lists page, the title panel's Add to list and the rail's own lazy rows make
 * these calls.
 */

import { request } from "./client";
import type { CatalogList, ItemListMembership, ListMember, ListMemberRole, ListMembersResponse } from "./types";

export const listMembersApi = {
  /**
   * The lists other profiles in the account shared with this one, each with
   * its `role` and `owner`. Covers only when asked for, as `getLists`. Never
   * part of `getLists`: the TV and Stremio read that.
   */
  getSharedLists(signal?: AbortSignal, options?: { covers?: boolean }) {
    return request<{ lists: CatalogList[] }>(options?.covers ? "/lists/shared" : "/lists/shared?fields=summary", { signal });
  },
  /**
   * `getItemLists` with the lists shared with this profile that hold the
   * title too, each marked `shared`: the title panel's Add to list.
   */
  getItemListsWithShared(imdbId: string) {
    return request<{ lists: ItemListMembership[] }>(`/items/${encodeURIComponent(imdbId)}/lists?include=shared`);
  },
  /** Leaves a list shared with this profile. */
  leaveList(listId: string) {
    return request<void>(`/lists/${encodeURIComponent(listId)}/membership`, { method: "DELETE" });
  },
  /** Who the owner's list is shared with, and who else in the account it could be. */
  getListMembers(listId: string, signal?: AbortSignal) {
    return request<ListMembersResponse>(`/lists/${encodeURIComponent(listId)}/members`, { signal });
  },
  /** Shares the list with a profile, or changes its role. */
  setListMember(listId: string, profileId: string, role: ListMemberRole) {
    return request<{ member: ListMember }>(
      `/lists/${encodeURIComponent(listId)}/members/${encodeURIComponent(profileId)}`,
      { method: "PUT", body: JSON.stringify({ role }) }
    );
  },
  removeListMember(listId: string, profileId: string) {
    return request<void>(`/lists/${encodeURIComponent(listId)}/members/${encodeURIComponent(profileId)}`, {
      method: "DELETE",
    });
  },
};
