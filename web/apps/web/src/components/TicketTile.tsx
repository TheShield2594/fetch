import { MICRO_LABEL } from "./typography";
export function MiniBarChart({ data, active = true }: { data: number[]; active?: boolean }) {
  const max = Math.max(...data, 1);
  const barW = 10;
  const gap = 4;
  const chartH = 40;
  const totalW = data.length * barW + (data.length - 1) * gap;

  return (
    <svg width={totalW} height={chartH} aria-hidden="true">
      {data.map((v, i) => {
        const barH = Math.max((v / max) * chartH, 2);
        const x = i * (barW + gap);
        const isLatest = i === data.length - 1;
        return (
          <rect
            key={i}
            x={x}
            y={chartH - barH}
            width={barW}
            height={barH}
            rx={3}
            fill={isLatest && active ? "var(--accent)" : "var(--surface-strong)"}
          />
        );
      })}
    </svg>
  );
}

/** A "ticket stub" shaped stat tile — Fetch's signature collectible-stat motif. */
export function TicketTile({
  icon: Icon,
  label,
  value,
  sub,
  bars,
}: {
  icon: React.ElementType;
  label: string;
  value: string | number;
  sub?: string;
  bars?: number[];
}) {
  return (
    <div
      className="glass-panel rounded-2xl px-4 py-4 flex flex-col gap-2"
      style={{ border: "1px solid var(--border)", borderTop: "3px solid var(--accent)", background: "var(--bg-1)" }}
    >
      <div className="flex items-center gap-1.5">
        <Icon className="h-3.5 w-3.5 text-accent-text" />
        <span className={MICRO_LABEL} style={{ color: "var(--text-mute)" }}>
          {label}
        </span>
      </div>
      {/* Proportional figures. Tabular ones would hold five tiles' digits to
          one width, but this face gives "," and "." a digit's width with them,
          and "1,204" reads "1 , 204". Lining figures keep the heights level. */}
      <span className="truncate text-large-title font-extrabold leading-none tracking-[-0.02em] lining-nums" style={{ color: "var(--text)" }}>
        {typeof value === "number" ? value.toLocaleString() : value}
      </span>
      {bars && bars.length > 0 ? (
        <MiniBarChart data={bars} />
      ) : sub ? (
        <p className="meta-row" style={{ color: "var(--text-dim)" }}>{sub}</p>
      ) : null}
    </div>
  );
}
