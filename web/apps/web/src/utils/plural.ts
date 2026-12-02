/** "1 day", "3 days", "1,204 episodes": a count with its noun agreeing. */
export const plural = (n: number, one: string, many: string): string => `${n.toLocaleString()} ${n === 1 ? one : many}`;
