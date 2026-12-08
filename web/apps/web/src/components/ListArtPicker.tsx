import { useEffect, useId, useState } from "react";
import { Check, LayoutGrid } from "lucide-react";
import type { ListArtChoices } from "../api";
import { Poster } from "./Poster";
import { DotSpinner } from "./DotSpinner";

/**
 * A list's cover and backdrop pickers (#1006), inside the list's details
 * dialog: "Cover", a grid of the list's posters, and "Backdrop", a grid of
 * its titles' backgrounds, each led by "Automatic" (the 2×2 of the first
 * posters, and no backdrop). The choices are read when the dialog opens; a
 * list with none to offer says so instead.
 *
 * Each grid is a radio group of real radio buttons, so the arrow keys move
 * through it and a screen reader says which title's art each choice is.
 */
export type ListArtSelection = { coverUrl: string | null; backdropUrl: string | null };

export function ListArtPicker({
  load,
  value,
  onChange,
}: {
  load: (signal: AbortSignal) => Promise<ListArtChoices>;
  value: ListArtSelection;
  onChange: (next: ListArtSelection) => void;
}) {
  const [choices, setChoices] = useState<ListArtChoices | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    // Through a resolved promise, so a load that throws before it returns
    // one still lands in the failure branch.
    Promise.resolve()
      .then(() => load(controller.signal))
      .then(
        (loaded) => {
          if (!controller.signal.aborted) setChoices(loaded);
        },
        () => {
          if (!controller.signal.aborted) setFailed(true);
        }
      );
    return () => controller.abort();
  }, [load]);

  if (failed) {
    return (
      <p className="meta" style={{ color: "var(--text-mute)" }}>
        The list's art couldn't be loaded, so its cover and backdrop can't be changed right now.
      </p>
    );
  }
  if (!choices) {
    return (
      <p className="meta flex items-center gap-2" style={{ color: "var(--text-mute)" }}>
        <DotSpinner size={12} /> Loading the list's art…
      </p>
    );
  }

  return (
    <div className="space-y-4">
      <ArtGroup
        legend="Cover"
        variant="poster"
        choices={choices.posters}
        selected={value.coverUrl}
        onSelect={(coverUrl) => onChange({ ...value, coverUrl })}
        empty="Add titles with posters to choose a cover."
      />
      <ArtGroup
        legend="Backdrop"
        variant="backdrop"
        choices={choices.backdrops}
        selected={value.backdropUrl}
        onSelect={(backdropUrl) => onChange({ ...value, backdropUrl })}
        empty="None of this list's titles has a backdrop yet."
      />
    </div>
  );
}

function ArtGroup({
  legend,
  variant,
  choices,
  selected,
  onSelect,
  empty,
}: {
  legend: string;
  variant: "poster" | "backdrop";
  choices: ListArtChoices["posters"];
  selected: string | null;
  onSelect: (url: string | null) => void;
  empty: string;
}) {
  const name = useId();
  // A choice stored before its title left the list is still the list's art;
  // it stays selected, as a choice of its own, until something else is picked.
  const kept = selected !== null && !choices.some((choice) => choice.url === selected);
  const options: { url: string | null; label: string }[] = [
    { url: null, label: "Automatic" },
    ...(kept ? [{ url: selected, label: "Current choice" }] : []),
    ...choices.map((choice) => ({
      url: choice.url,
      label: `${variant === "poster" ? "Poster" : "Backdrop"} of ${choice.name}`,
    })),
  ];
  const tile = variant === "poster" ? "aspect-poster" : "aspect-video";

  return (
    <fieldset>
      <legend className="mb-1.5 block text-xs font-medium" style={{ color: "var(--text-dim)" }}>
        {legend}
      </legend>
      <div
        className={`grid max-h-48 gap-1.5 overflow-y-auto overscroll-contain p-0.5 ${
          variant === "poster" ? "grid-cols-5" : "grid-cols-3"
        }`}
      >
        {options.map((option) => {
          const checked = option.url === selected;
          return (
            <label
              key={option.url ?? "automatic"}
              title={option.label}
              className={`relative block cursor-pointer overflow-hidden rounded-lg ${tile} focus-within:ring-2 focus-within:ring-focus`}
              style={{
                background: "var(--surface)",
                outline: checked ? "2px solid var(--accent)" : undefined,
                outlineOffset: 1,
              }}
            >
              <input
                type="radio"
                name={name}
                className="sr-only"
                checked={checked}
                onChange={() => onSelect(option.url)}
                aria-label={option.label}
              />
              {option.url === null ? (
                <span
                  className="flex h-full w-full flex-col items-center justify-center gap-1 text-2xs font-medium"
                  style={{ color: "var(--text-dim)" }}
                >
                  <LayoutGrid className="h-4 w-4" aria-hidden="true" />
                  Auto
                </span>
              ) : (
                <Poster src={option.url} alt="" variant={variant} className="h-full w-full" sizes="80px" />
              )}
              {checked && (
                <span
                  aria-hidden="true"
                  className="absolute right-1 top-1 flex h-4 w-4 items-center justify-center rounded-full bg-accent-500 text-accent-on"
                >
                  <Check className="h-3 w-3" strokeWidth={3} />
                </span>
              )}
            </label>
          );
        })}
      </div>
      {choices.length === 0 && (
        <p className="meta mt-1" style={{ color: "var(--text-mute)" }}>
          {empty}
        </p>
      )}
    </fieldset>
  );
}
