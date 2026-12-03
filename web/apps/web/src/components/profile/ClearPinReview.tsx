import { Unlock } from "lucide-react";
import { useState } from "react";
import { api, ApiError, type Profile } from "../../api";
import { userMessage } from "../../utils/userMessage";
import { ConfirmReview } from "../ConfirmReview";
import { PasswordField } from "../PasswordField";

/**
 * A forgotten PIN, cleared by the admin with their account password (the
 * server allows it only for a profile in the admin's own account). The
 * profile is then open to anyone using the account until a new PIN is set.
 *
 * Used from the profile's sheet in Settings and from the "Who's watching?"
 * gate, which is where a forgotten PIN is found out (#1145).
 */
export function ClearPinReview({ profile, onCleared, onCancel }: { profile: Profile; onCleared: (p: Profile) => void; onCancel: () => void }) {
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  // The password's own errors go on its field, where they mark it invalid
  // and are read with it; anything else is the review's.
  const [passwordError, setPasswordError] = useState<string | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);

  const clear = async () => {
    if (!password) {
      setPasswordError("Enter your account password.");
      return;
    }
    setBusy(true);
    setError(null);
    setPasswordError(undefined);
    try {
      const { profile: updated } = await api.clearProfilePin(profile.id, password);
      onCleared(updated);
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) setPasswordError("Incorrect password.");
      else setError(userMessage(err, "Could not clear the PIN."));
      setBusy(false);
    }
  };

  return (
    <ConfirmReview
      label={`Clear the PIN on ${profile.name}?`}
      message={
        <>
          Clear the PIN on <strong>{profile.name}</strong>? Anyone using this account will be able to open it until you
          set a new one.
        </>
      }
      confirmLabel="Clear PIN"
      icon={<Unlock size={14} />}
      onConfirm={() => void clear()}
      onCancel={onCancel}
      busy={busy}
      error={error}
    >
      <PasswordField
        label="Your account password"
        value={password}
        onChange={setPassword}
        error={passwordError}
        autoComplete="current-password"
        autoFocus
      />
    </ConfirmReview>
  );
}
