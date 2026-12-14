import { userMessage } from "../../utils/userMessage";
import {
  type DragEvent,
  type FocusEvent,
  type FormEvent,
  type KeyboardEvent,
  type PointerEvent,
  useEffect,
  useId,
  useRef,
  useState,
} from "react";
import { ArrowDown, ArrowUp, Ellipsis, GripVertical } from "lucide-react";
import { ApiError } from "../../api";

/**
 * What the TV panels share: moving a row within a list, and reading the errors their saves can
 * end in.
 *
 * A row moves by any of (#995):
 * - dragging it with a mouse (HTML drag-and-drop, from anywhere on the row);
 * - dragging its grip with a finger or pen (pointer events: HTML drag-and-drop doesn't fire on
 *   touch), the page scrolling when the finger nears the top or bottom;
 * - the keyboard on its grip: Space or Enter picks it up, the arrows (Home, End) move it, Space or
 *   Enter puts it down and Escape puts it back, each step read out;
 * - the up and down buttons, or "Move to" for the top, the bottom or a numbered place.
 */

/** A copy of `items` with the entry at `from` moved to `to`. Out-of-range moves return the list unchanged. */
export function moveItem<T>(items: readonly T[], from: number, to: number): T[] {
  if (from === to || from < 0 || to < 0 || from >= items.length || to >= items.length) return [...items];
  const next = [...items];
  const [moved] = next.splice(from, 1);
  next.splice(to, 0, moved as T);
  return next;
}

/** Says `text` to a screen reader, through one polite live region shared by every list. */
export function announce(text: string) {
  if (typeof document === "undefined") return;
  let region = document.getElementById("reorder-announcer");
  if (!region) {
    region = document.createElement("div");
    region.id = "reorder-announcer";
    region.className = "sr-only";
    region.setAttribute("aria-live", "polite");
    region.setAttribute("role", "status");
    document.body.appendChild(region);
  }
  region.textContent = text;
}

const LIST_ATTR = "data-reorder-list";
const INDEX_ATTR = "data-reorder-index";
const HANDLE_SELECTOR = "[data-reorder-handle]";
/** Closer to the window's top or bottom edge than this, a touch drag scrolls the page. */
const AUTOSCROLL_EDGE_PX = 56;
const AUTOSCROLL_STEP_PX = 12;

/** The index of the row of list `listId` under `element`, or null. */
function rowIndexOf(element: Element | null, listId: string): number | null {
  for (let node: Element | null = element; node; node = node.parentElement) {
    if (node.getAttribute(LIST_ATTR) === listId) {
      const index = Number(node.getAttribute(INDEX_ATTR));
      return Number.isInteger(index) ? index : null;
    }
  }
  return null;
}

/** How many rows list `listId` has, counted from one of them. */
function rowCount(row: Element, listId: string): number {
  const parent = row.parentElement;
  if (!parent) return 0;
  return Array.from(parent.children).filter((child) => child.getAttribute(LIST_ATTR) === listId).length;
}

/**
 * Props for each row of a reorderable list. `onMove(from, to)` runs on drop, or on each keyboard
 * step; `dragOverIndex` is where a dragged row would land, for styling. Pass `itemCount` when only
 * some rows are rendered, so End and the announced positions use the whole list.
 *
 * `disabled` while the list is being saved: a row moved then would be lost when the save's answer
 * replaced the list, or would land on a list the save is about to change (#1022). A drag already
 * under way when it turns on is dropped without moving anything, by mouse, touch or keyboard.
 */
export function useDragReorder(
  onMove: (from: number, to: number) => void,
  { disabled = false, itemCount }: { disabled?: boolean; itemCount?: number | undefined } = {}
) {
  const listId = useId();
  const [dragIndex, setDragIndex] = useState<number | null>(null);
  const [dragOverIndex, setDragOverIndex] = useState<number | null>(null);
  /** A row picked up with the keyboard: where it is now, and where it started. */
  const [grabbed, setGrabbed] = useState<{ index: number; origin: number } | null>(null);
  const pointer = useRef<{ id: number; from: number; over: number; row: Element; x: number; y: number } | null>(null);
  const scroll = useRef<{ timer: number | null; step: number }>({ timer: null, step: 0 });

  const stopScroll = () => {
    if (scroll.current.timer !== null) window.clearInterval(scroll.current.timer);
    scroll.current = { timer: null, step: 0 };
  };

  const endPointerDrag = () => {
    const active = pointer.current;
    pointer.current = null;
    stopScroll();
    if (active && active.row.hasPointerCapture?.(active.id)) active.row.releasePointerCapture(active.id);
    setDragIndex(null);
    setDragOverIndex(null);
  };

  // Escape drops a touch drag where it started.
  useEffect(() => {
    if (dragIndex === null || !pointer.current) return;
    const onKey = (event: globalThis.KeyboardEvent) => {
      if (event.key === "Escape") endPointerDrag();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- endPointerDrag only touches refs and setters
  }, [dragIndex]);
  // The scroll timer never outlives the list.
  useEffect(() => () => stopScroll(), []);

  /** Moves the drop target to the row under the finger, which scrolling can change too. */
  const hitTest = (clientX: number, clientY: number) => {
    const active = pointer.current;
    if (!active) return;
    active.x = clientX;
    active.y = clientY;
    const under = document.elementFromPoint?.(clientX, clientY) ?? null;
    const over = rowIndexOf(under, listId);
    if (over !== null && over !== active.over) {
      active.over = over;
      setDragOverIndex(over);
    }
  };

  const autoScroll = (clientY: number) => {
    const step =
      clientY < AUTOSCROLL_EDGE_PX ? -AUTOSCROLL_STEP_PX : clientY > window.innerHeight - AUTOSCROLL_EDGE_PX ? AUTOSCROLL_STEP_PX : 0;
    if (step === scroll.current.step) return;
    stopScroll();
    if (step === 0) return;
    scroll.current = {
      step,
      timer: window.setInterval(() => {
        window.scrollBy(0, step);
        const active = pointer.current;
        if (active) hitTest(active.x, active.y);
      }, 16),
    };
  };

  const keyboardMove = (event: KeyboardEvent, index: number, label: string) => {
    if (disabled) return;
    const count = itemCount ?? rowCount(event.currentTarget, listId);
    const place = (i: number) => `position ${i + 1} of ${count}`;
    if (!grabbed || grabbed.index !== index) {
      if (event.key !== " " && event.key !== "Enter") return;
      event.preventDefault();
      setGrabbed({ index, origin: index });
      announce(`${label} picked up, ${place(index)}. Use the arrow keys to move it, Space to put it down, Escape to cancel.`);
      return;
    }
    const target =
      event.key === "ArrowUp" ? index - 1
      : event.key === "ArrowDown" ? index + 1
      : event.key === "Home" ? 0
      : event.key === "End" ? count - 1
      : null;
    if (target !== null) {
      event.preventDefault();
      const to = Math.max(0, Math.min(count - 1, target));
      if (to !== index) onMove(index, to);
      setGrabbed({ index: to, origin: grabbed.origin });
      announce(`${label}, ${place(to)}.`);
    } else if (event.key === " " || event.key === "Enter") {
      event.preventDefault();
      setGrabbed(null);
      announce(`${label} put down at ${place(index)}.`);
    } else if (event.key === "Escape") {
      event.preventDefault();
      if (index !== grabbed.origin) onMove(index, grabbed.origin);
      setGrabbed(null);
      announce(`Move cancelled. ${label} is back at ${place(grabbed.origin)}.`);
    }
  };

  const rowProps = (index: number) => ({
    draggable: !disabled,
    [LIST_ATTR]: listId,
    [INDEX_ATTR]: index,
    "data-reorder-grabbed": grabbed?.index === index ? "" : undefined,
    "data-reorder-dragging": dragIndex === index && pointer.current ? "" : undefined,
    onDragStart: (event: DragEvent) => {
      // Not while saving, and not when a touch drag is already moving this row.
      if (disabled || pointer.current) {
        event.preventDefault();
        return;
      }
      setDragIndex(index);
      event.dataTransfer.effectAllowed = "move";
      // Firefox starts no drag without some data set.
      event.dataTransfer.setData("text/plain", String(index));
    },
    onDragOver: (event: DragEvent) => {
      if (dragIndex === null) return;
      event.preventDefault();
      setDragOverIndex(index);
    },
    onDrop: (event: DragEvent) => {
      event.preventDefault();
      if (dragIndex !== null && !disabled) onMove(dragIndex, index);
      setDragIndex(null);
      setDragOverIndex(null);
    },
    onDragEnd: () => {
      setDragIndex(null);
      setDragOverIndex(null);
    },
    // Touch and pen drags start on the grip only, so the rest of the row still scrolls the page.
    // A mouse keeps HTML drag-and-drop.
    onPointerDown: (event: PointerEvent) => {
      if (disabled || event.pointerType === "mouse" || event.button !== 0) return;
      const handle = (event.target as Element).closest?.(HANDLE_SELECTOR);
      if (!handle || handle.hasAttribute("disabled")) return;
      event.preventDefault();
      const row = event.currentTarget;
      // Capture keeps the moves coming if the finger strays off the row; without it the drag
      // still works. It throws NotFoundError for a pointer that is no longer active (lifted
      // before this ran, or a synthetic one), which must not abort the pick-up.
      try {
        row.setPointerCapture?.(event.pointerId);
      } catch {
        // Not capturing.
      }
      pointer.current = { id: event.pointerId, from: index, over: index, row, x: event.clientX, y: event.clientY };
      setDragIndex(index);
      setDragOverIndex(index);
    },
    onPointerMove: (event: PointerEvent) => {
      const active = pointer.current;
      if (!active || active.id !== event.pointerId) return;
      event.preventDefault();
      hitTest(event.clientX, event.clientY);
      autoScroll(event.clientY);
    },
    onPointerUp: (event: PointerEvent) => {
      const active = pointer.current;
      if (!active || active.id !== event.pointerId) return;
      // Where the finger lifts, after any scrolling since it last moved.
      hitTest(event.clientX, event.clientY);
      endPointerDrag();
      if (active.over !== active.from && !disabled) onMove(active.from, active.over);
    },
    // Only a touch drag ends here. Chromium also cancels the pointer the moment a mouse starts an
    // HTML drag, and ending then would forget the row being dragged before it could be dropped.
    onPointerCancel: () => {
      if (pointer.current) endPointerDrag();
    },
    onKeyDown: (event: KeyboardEvent) => {
      const handle = (event.target as Element).closest?.(HANDLE_SELECTOR);
      if (!handle || handle.hasAttribute("disabled")) return;
      keyboardMove(event, index, handle.getAttribute("data-reorder-label") ?? "Row");
    },
    // Leaving the grip puts a picked-up row down where it is.
    onBlur: (event: FocusEvent) => {
      if (grabbed?.index === index && (event.target as Element).closest?.(HANDLE_SELECTOR)) setGrabbed(null);
    },
  });

  /**
   * Drops any drag or keyboard pick-up without moving anything: for when the rows under it
   * changed (a refresh took one away), so the indices it holds no longer name the row it took.
   */
  const cancel = () => {
    endPointerDrag();
    setGrabbed(null);
  };

  return { rowProps, dragIndex, dragOverIndex, grabbedIndex: grabbed?.index ?? null, cancel };
}

const iconButton =
  "rounded-lg p-1.5 hover:bg-[var(--surface-strong)] disabled:opacity-30 disabled:hover:bg-transparent";
const menuItem = "block w-full rounded-lg px-3 py-1.5 text-left text-sm hover:bg-[var(--surface-strong)] disabled:opacity-40";

/**
 * The grip, the move-up / move-down buttons and "Move to" at the start of a row. The grip is what
 * a finger drags, and what the keyboard picks the row up with (see `useDragReorder`).
 */
export function ReorderControls({
  index,
  count,
  label,
  disabled = false,
  onMove,
}: {
  index: number;
  count: number;
  /** What the row is called, for the buttons' accessible names. */
  label: string;
  disabled?: boolean;
  onMove: (from: number, to: number) => void;
}) {
  const [menuOpen, setMenuOpen] = useState(false);
  const [position, setPosition] = useState("");
  const menuId = useId();
  const moveTo = (to: number) => {
    setMenuOpen(false);
    const target = Math.max(0, Math.min(count - 1, to));
    // The menu can still be open when a save starts; a move then would change what is being saved.
    if (!disabled && target !== index) {
      onMove(index, target);
      announce(`${label} moved to position ${target + 1} of ${count}.`);
    }
  };
  const submitPosition = (event: FormEvent) => {
    event.preventDefault();
    const n = Number(position);
    if (Number.isInteger(n) && n >= 1) moveTo(n - 1);
    setPosition("");
  };

  return (
    <span className="relative flex flex-none items-center text-ink-mute">
      <button
        type="button"
        data-reorder-handle=""
        data-reorder-label={label}
        disabled={disabled || count < 2}
        className={`${iconButton} cursor-grab touch-none active:cursor-grabbing`}
        aria-label={`Reorder ${label}`}
        aria-roledescription="drag handle"
        title="Drag to move, or press Space and use the arrow keys"
      >
        <GripVertical size={16} aria-hidden="true" />
      </button>
      <button
        type="button"
        className={iconButton}
        disabled={disabled || index === 0}
        onClick={() => onMove(index, index - 1)}
        aria-label={`Move ${label} up`}
        title="Move up"
      >
        <ArrowUp size={14} />
      </button>
      <button
        type="button"
        className={iconButton}
        disabled={disabled || index === count - 1}
        onClick={() => onMove(index, index + 1)}
        aria-label={`Move ${label} down`}
        title="Move down"
      >
        <ArrowDown size={14} />
      </button>
      {count > 2 && (
        <button
          type="button"
          className={iconButton}
          disabled={disabled}
          aria-label={`Move ${label} to…`}
          aria-haspopup="true"
          aria-expanded={menuOpen}
          aria-controls={menuOpen ? menuId : undefined}
          title="Move to…"
          onClick={() => setMenuOpen((open) => !open)}
        >
          <Ellipsis size={14} />
        </button>
      )}
      {menuOpen && (
        <div
          id={menuId}
          role="group"
          aria-label={`Move ${label} to`}
          className="absolute left-0 top-full z-20 mt-1 w-56 space-y-1 rounded-xl border p-2 shadow-e1 border-line-strong bg-surface-strong text-ink"
          onKeyDown={(event) => {
            if (event.key === "Escape") {
              event.stopPropagation();
              setMenuOpen(false);
            }
          }}
          onBlur={(event) => {
            if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setMenuOpen(false);
          }}
        >
          <button type="button" className={menuItem} disabled={index === 0} onClick={() => moveTo(0)}>
            Move to top
          </button>
          <button type="button" className={menuItem} disabled={index === count - 1} onClick={() => moveTo(count - 1)}>
            Move to bottom
          </button>
          <form className="flex items-center gap-2 px-3 pt-1" onSubmit={submitPosition}>
            <label className="text-xs text-ink-dim" htmlFor={`${menuId}-position`}>
              Position
            </label>
            <input
              id={`${menuId}-position`}
              type="number"
              inputMode="numeric"
              min={1}
              max={count}
              placeholder={`1–${count}`}
              value={position}
              onChange={(event) => setPosition(event.target.value)}
              className="w-20 rounded-lg border px-2 py-1 text-sm field-control border-line-field bg-page-1 text-ink"
            />
            <button type="submit" className="btn-secondary px-2 py-1 text-xs">
              Move
            </button>
          </form>
        </div>
      )}
    </span>
  );
}

/** True for the 412 a versioned save gets when someone else saved first. */
export const isVersionConflict = (error: unknown): boolean =>
  error instanceof ApiError && (error.status === 412 || error.code === "version_conflict");

/** As `userMessage`: a programming error gets the fallback, never its raw text. */
export const errorMessage = (error: unknown, fallback: string): string => userMessage(error, fallback);

export const inputClass =
  "w-full rounded-xl border px-4 py-2.5 text-sm field-control border-line-field text-ink bg-page-1";
export const labelClass = "mb-1 block text-xs font-medium text-ink-dim";
/** A reorderable row; `rowClass` adds its resting hairline, a row being dragged over takes the accent instead. */
export const rowBaseClass = "rounded-xl border p-3 bg-page-1";
export const rowClass = `${rowBaseClass} border-line`;
