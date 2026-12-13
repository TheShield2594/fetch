/** A pill saying whether something is working. `bad` is for a fault the reader has to fix, such as an expired sign-in. */
export function StatusBadge({ ok, label, bad = false }: { ok: boolean; label: string; bad?: boolean }) {
  const faulty = !ok && bad;
  return (
    <span
      className={`inline-flex items-center gap-1.5 rounded-full px-3 py-1 text-xs font-medium ${
        ok ? "bg-success/10 text-success ring-1 ring-success/20" : faulty ? "bg-danger/10 text-danger ring-1 ring-danger/20" : "bg-surface-strong text-ink-mute ring-1 ring-inset ring-line-strong"
      }`}
    >
      <span
        className={`h-1.5 w-1.5 rounded-full ${ok ? "bg-success" : faulty ? "bg-danger" : "bg-ink-mute"}`}
      />
      {label}
    </span>
  );
}
