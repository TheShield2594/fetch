import { useState } from "react";
import { setSingleKeyShortcuts, singleKeyShortcutsOn } from "../utils/shortcut";

/** Turns "/", "?" and the G sequences on or off, in the shortcuts sheet and Settings → Appearance. */
export function SingleKeyShortcutsSwitch({ id }: { id: string }) {
  const [on, setOn] = useState(singleKeyShortcutsOn);
  return (
    <div className="flex items-start justify-between gap-4">
      <div>
        <label htmlFor={id} className="text-xs font-medium text-ink">
          Single-key shortcuts
        </label>
        <p id={`${id}-what`} className="text-xs text-ink-mute">
          /, ? and G then a letter. Turn off if you use speech input. Applies to this browser.
        </p>
      </div>
      <input
        id={id}
        type="checkbox"
        role="switch"
        className="switch-control flex-none"
        aria-describedby={`${id}-what`}
        checked={on}
        onChange={(e) => {
          setOn(e.target.checked);
          setSingleKeyShortcuts(e.target.checked);
        }}
      />
    </div>
  );
}
