import { describe, expect, it } from "vitest";
import { classifyImportLink } from "./HomeFoldersTransfer";

describe("classifyImportLink", () => {
  it("reads a setup code or a shared setup link as a setup share", () => {
    expect(classifyImportLink(" ABCD-EFGH-JKLM ")).toEqual({ kind: "setup", link: "ABCD-EFGH-JKLM" });
    expect(classifyImportLink("https://fetch.example/shared/setup/ABCD-EFGH-JKLM")).toEqual({
      kind: "setup",
      link: "https://fetch.example/shared/setup/ABCD-EFGH-JKLM",
    });
  });

  it("turns a share's TV import address back into its setup link", () => {
    expect(classifyImportLink("https://api.example/v1/shared/setups/ABCD-EFGH-JKLM/home-folders.json")).toEqual({
      kind: "setup",
      link: `https://api.example/shared/setup/ABCD-EFGH-JKLM?api=${encodeURIComponent("https://api.example/v1")}`,
    });
  });

  it("sends any other web address to be fetched, and refuses the rest", () => {
    expect(classifyImportLink("https://gist.example/me/folders.json")).toEqual({ kind: "url", url: "https://gist.example/me/folders.json" });
    expect(classifyImportLink("")).toBeNull();
    expect(classifyImportLink("not a link")).toBeNull();
    expect(classifyImportLink("ftp://files.example/folders.json")).toBeNull();
  });
});
