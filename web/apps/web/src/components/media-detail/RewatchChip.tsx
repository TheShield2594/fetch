import { RotateCcw } from "lucide-react";

/** Says a play is a rewatch (#1306): the API's `rewatch` flag, on History's rows and the panel's. */
export function RewatchChip() {
  return (
    <span
      className="inline-flex items-center gap-1 rounded-full bg-accent-500/10 px-1.5 py-px text-[11px] font-medium leading-4 text-accent-text"
      title="You'd watched this before"
    >
      <RotateCcw aria-hidden="true" className="h-3 w-3" />
      Rewatch
    </span>
  );
}
