/**
 * "1 day", "3 days", "1,204 episodes": a count with its noun agreeing. [many] defaults to
 * [one] with an s, for the regular nouns most callers count.
 */
export const plural = (n: number, one: string, many = `${one}s`): string =>
  `${n.toLocaleString()} ${n === 1 ? one : many}`;
