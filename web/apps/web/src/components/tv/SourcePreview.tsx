import { userMessage } from "../../utils/userMessage";
import { createContext, useContext, useEffect, useState } from "react";
import { AlertCircle } from "lucide-react";
import { api, type CatalogMeta, type CollectionSource } from "../../api";
import { Poster } from "../Poster";
import { addonBaseUrl, describeSource, rememberAddonUrl, rememberedAddonUrl } from "../../utils/collections";
import { inputClass, inputStyle } from "./reorder";
import { request as apiRequest } from "../../api/client";

function PreviewSkeleton({ count = 8 }: { count?: number }) {
  return (
    <div aria-hidden="true" className="flex gap-2 overflow-hidden">
      {Array.from({ length: count }, (_, i) => (
        <div key={i} className="skeleton aspect-[2/3] w-[4.5rem] flex-none rounded-lg" />
      ))}
    </div>
  );
}

// ─── Preview ───

/**
 * Set while the TV page sets up another profile: that profile's own lists are
 * only found as it, so previews are asked for as it (`x-profile-id`; a
 * profile with no PIN lets any signed-in member do that). Here rather than in
 * a module of its own, which would be one more file a cold start lists.
 */
export const PreviewAsProfile = createContext<string | null>(null);

/**
 * What one source yields, drawn as the row it will be on the TV. Used inline
 * under each folder (its first source, so the folder's shape is visible while
 * it is edited) and on demand for a source that hasn't been added yet.
 */
export function SourcePreview({ source, compact = false }: { source: CollectionSource; compact?: boolean }) {
  const [metas, setMetas] = useState<CatalogMeta[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [addonUrl, setAddonUrl] = useState(() => rememberedAddonUrl(source.addonId) ?? "");
  const [attempt, setAttempt] = useState(0);

  // A source made by a current TV or this page carries its addon's address; an
  // older one only has the id, and needs the address typed once.
  const knownAddonUrl = source.addonUrl ?? rememberedAddonUrl(source.addonId);
  const needsAddonUrl = source.provider === "addon" && !knownAddonUrl;
  const sourceKey = JSON.stringify(source);
  const asProfileId = useContext(PreviewAsProfile);

  useEffect(() => {
    if (needsAddonUrl || source.provider === "local") return;
    let cancelled = false;
    const request = source.provider === "addon" ? { ...source, addonUrl: knownAddonUrl! } : source;
    (asProfileId
      ? apiRequest<{ metas: CatalogMeta[] }>("/collections/preview", {
          method: "POST",
          body: JSON.stringify({ source: request }),
          headers: { "x-profile-id": asProfileId },
        })
      : api.previewCollectionSource(request)
    ).then(
      (result) => { if (!cancelled) setMetas(result.metas); },
      (err: unknown) => { if (!cancelled) setError(userMessage(err, "Could not load a preview.")); }
    );
    return () => { cancelled = true; };
    // `sourceKey` stands for `source`, which a parent rebuilds every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [sourceKey, needsAddonUrl, knownAddonUrl, attempt, asProfileId]);

  if (source.provider === "local") {
    return <p className="text-xs" style={{ color: "var(--text-mute)" }}>Kept on the TV — it can only be previewed there.</p>;
  }
  if (needsAddonUrl) {
    return (
      <form
        className="flex gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          if (!addonUrl.trim() || !source.addonId) return;
          rememberAddonUrl(source.addonId, addonBaseUrl(addonUrl));
          setMetas(null);
          setError(null);
          setAttempt((n) => n + 1);
        }}
      >
        <input
          value={addonUrl}
          onChange={(e) => setAddonUrl(e.target.value)}
          placeholder={`Manifest URL for ${source.addonId}`}
          aria-label="Addon manifest URL"
          className={inputClass}
          style={inputStyle}
        />
        <button type="submit" className="btn-secondary btn-sm">Load</button>
      </form>
    );
  }
  if (error) {
    return <p role="alert" className="flex items-center gap-1.5 text-sm text-danger"><AlertCircle size={14} /> {error}</p>;
  }
  if (!metas) return <PreviewSkeleton count={compact ? 6 : 8} />;
  if (metas.length === 0) {
    return <p className="text-xs" style={{ color: "var(--text-mute)" }}>Nothing yet — this would be an empty row.</p>;
  }
  return (
    <ul aria-label={`Preview of ${describeSource(source)}`} className="scrollbar-hide content-in flex gap-2 overflow-x-auto pb-1">
      {metas.map((meta) => (
        <li
          key={`${meta.type}:${meta.id}`}
          title={meta.year ? `${meta.name} (${meta.year})` : meta.name}
          className={`flex-none ${compact ? "w-[4.5rem]" : "w-[5.5rem]"}`}
        >
          <Poster src={meta.poster} alt={meta.name} sizes="96px" className="aspect-[2/3] w-full rounded-lg" />
          {!compact && <p className="mt-1 truncate text-2xs" style={{ color: "var(--text-dim)" }}>{meta.name}</p>}
        </li>
      ))}
    </ul>
  );
}
