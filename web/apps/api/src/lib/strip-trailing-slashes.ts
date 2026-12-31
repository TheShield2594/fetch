/**
 * `value` without the slashes at its end. For any address a person or another
 * server supplies: `replace(/\/+$/, "")` retries from every slash in a run that
 * isn't at the end, so 200,000 of them hold the event loop for over ten seconds.
 */
export const stripTrailingSlashes = (value: string): string => {
  let end = value.length;
  while (end > 0 && value[end - 1] === "/") end--;
  return value.slice(0, end);
};
