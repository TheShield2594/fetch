import { useState, type ReactNode } from "react";
import { Unplug } from "lucide-react";
import { ConfirmReview } from "../ConfirmReview";
import { useSettingsHealth } from "../../hooks/useSettingsHealth";
import { userMessage } from "../../utils/userMessage";

/**
 * "Remove key", asked first.
 *
 * It removed the key on one click, with nothing said after: for TMDB that
 * stops search and artwork for every account on the server. It now asks with
 * what will stop, as Disconnect and Refresh stalest metadata do, and tells the page
 * header and sidebar once it is gone, so they don't go on saying Ready.
 */
export function RemoveKeyButton({
  service,
  consequence,
  onRemove,
}: {
  /** "TMDB", "OMDb"… */
  service: string;
  /** What stops working without it, said in the confirm. */
  consequence: ReactNode;
  /** Removes the key; throws on failure. */
  onRemove: () => Promise<void>;
}) {
  const [confirming, setConfirming] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const { refresh } = useSettingsHealth();

  if (!confirming) {
    return (
      <button
        type="button"
        onClick={() => { setError(null); setConfirming(true); }}
        className="btn-secondary hover:bg-danger/15 hover:text-danger"
      >
        <Unplug size={16} /> Remove key
      </button>
    );
  }

  return (
    <ConfirmReview
      label={`Remove the ${service} key`}
      message={<>Remove the {service} key? {consequence} You can add a key again at any time.</>}
      confirmLabel="Remove key"
      icon={<Unplug size={14} />}
      busy={busy}
      error={error}
      onCancel={() => setConfirming(false)}
      onConfirm={() => {
        setBusy(true);
        void onRemove()
          .then(() => {
            setConfirming(false);
            refresh();
          })
          .catch((err: unknown) => setError(userMessage(err, `Couldn't remove the ${service} key.`)))
          .finally(() => setBusy(false));
      }}
      className="w-full space-y-3 rounded-xl border p-3"
    />
  );
}
