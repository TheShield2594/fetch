/*
 * What a state is and how its dot is drawn: all the shell needs to put a dot on
 * Settings. Reading and wording the states is `health.ts`, which the shell only
 * loads once the page that was opened has settled (hooks/useSettingsHealth.tsx).
 */

/**
 * Four states, not three. The trio the app's --status-* tokens describe is
 * about things that are *working or not*; a source nobody has set up is doing
 * exactly what it was asked to and must not borrow the colour of a fault. That
 * distinction is also what makes the summary count meaningful — 5 of 6 healthy
 * says something; 5 of 18 would just be a list of features not in use.
 */
export type HealthTone = "ok" | "warn" | "bad" | "idle";

export type SectionHealth = {
  tone: HealthTone;
  /** Short enough for a row: "4m ago", "Token expired", "Not set up". */
  label: string;
  /**
   * The deployment's environment already supplies this, so there is nothing to
   * set here: Settings leaves the section out, and with it the board's tile and
   * its place in the summary count. The rail's worst-state dot still reads it.
   */
  setByServer?: true;
};

/**
 * The worst state any section is in, if it is one someone should act on: what
 * the single dot on Settings says (the rail's row and the phone's gear). Each
 * reader only has the sections they can fix, so a friend never gets a dot for
 * the admin's keys.
 */
export function worstHealthTone(sections: Record<string, SectionHealth>): "bad" | "warn" | null {
  const tones = Object.values(sections).map((section) => section.tone);
  return tones.includes("bad") ? "bad" : tones.includes("warn") ? "warn" : null;
}

/** What the dot means, for a screen reader and a tooltip. */
export const worstHealthLabel = (tone: "bad" | "warn"): string =>
  tone === "bad" ? "something isn't working" : "something needs a look";

/** The status-dot modifier for a tone. `idle` takes the unmodified dot. */
export const healthDotClass = (tone: HealthTone): string =>
  tone === "ok" ? "status-dot status-dot--ok"
    : tone === "warn" ? "status-dot status-dot--warn"
      : tone === "bad" ? "status-dot status-dot--bad"
        : "status-dot";
