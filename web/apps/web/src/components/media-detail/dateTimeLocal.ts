/** Reading and writing an `<input type="datetime-local">`, which has no time zone. */

/** `d` as a `datetime-local` value: local wall-clock time to the minute. */
export function toDateTimeLocalValue(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

/**
 * A `datetime-local` value as an ISO instant, or null when it is not one.
 *
 * The field has no zone, and the person filling it in means the clock on their
 * wall — so it is read as local time, which is what `new Date("YYYY-MM-DDTHH:mm")`
 * does.
 */
export function isoFromDateTimeLocal(value: string): string | null {
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(value)) return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}
