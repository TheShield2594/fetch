/**
 * Copies `text` to the clipboard and resolves once it is there; rejects when it
 * could not be copied.
 *
 * `navigator.clipboard` only exists in a secure context, and a plain-http LAN
 * install (`http://192.168.x.x:7002`, the README's default layout) is not one,
 * so a bare `navigator.clipboard.writeText(...)` throws before any `.catch` and
 * the caller never learns the copy failed. Falls back to a hidden textarea and
 * `document.execCommand("copy")`, which still works there.
 */
export async function copyText(text: string): Promise<void> {
  const clipboard = typeof navigator !== "undefined" ? navigator.clipboard : undefined;
  if (clipboard && typeof clipboard.writeText === "function") {
    try {
      await clipboard.writeText(text);
      return;
    } catch {
      // Permission denied or no user activation: try the legacy path below.
    }
  }
  if (!legacyCopy(text)) throw new Error("Copy failed");
}

function legacyCopy(text: string): boolean {
  if (typeof document === "undefined" || typeof document.execCommand !== "function") return false;
  const area = document.createElement("textarea");
  area.value = text;
  area.setAttribute("readonly", "");
  area.style.position = "fixed";
  area.style.top = "0";
  area.style.left = "0";
  area.style.opacity = "0";
  area.style.pointerEvents = "none";
  const active = document.activeElement as HTMLElement | null;
  document.body.appendChild(area);
  try {
    area.select();
    area.setSelectionRange(0, text.length);
    return document.execCommand("copy");
  } catch {
    return false;
  } finally {
    area.remove();
    active?.focus?.();
  }
}
