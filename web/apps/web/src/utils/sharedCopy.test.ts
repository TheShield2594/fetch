import { beforeEach, describe, expect, it } from "vitest";
import {
  afterSignIn,
  copySharedHref,
  forgetSharedCopy,
  parseCopyShared,
  pendingSharedCopy,
  rememberSharedCopy,
  rememberSharedCopyFromAddress,
  resumeSharedCopyAddress,
} from "./sharedCopy";

const ID = "22222222-2222-4222-8222-222222222222";
const KEY = "aB3_-".repeat(8) + "xyz";

describe("sharedCopy (#1258)", () => {
  beforeEach(() => window.sessionStorage.clear());

  it("reads only <uuid>/<43-character key>", () => {
    expect(KEY).toHaveLength(43);
    expect(parseCopyShared(`${ID}/${KEY}`)).toEqual({ listId: ID, key: KEY });
    for (const bad of [null, "", ID, `${ID}/short`, `not-a-uuid/${KEY}`, `${ID}/${KEY}/extra`, `${ID}/${KEY.slice(1)}!`]) {
      expect(parseCopyShared(bad)).toBeNull();
    }
  });

  it("builds the Lists page address the page acts on", () => {
    expect(copySharedHref(ID, KEY)).toBe(`/lists?copyShared=${ID}/${KEY}`);
  });

  it("keeps a pending copy for this tab until it is forgotten, and ignores junk", () => {
    expect(pendingSharedCopy()).toBeNull();
    rememberSharedCopy(`${ID}/${KEY}`);
    expect(pendingSharedCopy()).toBe(`${ID}/${KEY}`);
    forgetSharedCopy();
    expect(pendingSharedCopy()).toBeNull();
    window.sessionStorage.setItem("fetch:pending-shared-copy", "junk");
    expect(pendingSharedCopy()).toBeNull();
  });

  it("sends a sign-in on to a noted copy, and nowhere when there is none", () => {
    expect(afterSignIn()).toBeUndefined();
    rememberSharedCopy(`${ID}/${KEY}`);
    expect(afterSignIn()).toBe(`/lists?copyShared=${ID}/${KEY}`);
  });

  it("notes the copy an address asks for, in the tab that will sign in", () => {
    window.history.replaceState(null, "", "/lists?copyShared=nonsense");
    rememberSharedCopyFromAddress();
    expect(pendingSharedCopy()).toBeNull();
    window.history.replaceState(null, "", `/lists?copyShared=${ID}/${KEY}`);
    rememberSharedCopyFromAddress();
    expect(pendingSharedCopy()).toBe(`${ID}/${KEY}`);
  });

  it("opens the app at the noted copy after single sign-on, and leaves the address alone without one", () => {
    window.history.replaceState(null, "", "/");
    resumeSharedCopyAddress();
    expect(window.location.pathname + window.location.search).toBe("/");
    rememberSharedCopy(`${ID}/${KEY}`);
    resumeSharedCopyAddress();
    expect(window.location.pathname + window.location.search).toBe(`/lists?copyShared=${ID}/${KEY}`);
  });
});
