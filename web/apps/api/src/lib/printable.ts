/**
 * Text someone else typed, made safe to print in the operator's terminal: a
 * name holding an escape sequence or a line break could clear the screen,
 * forge other lines, or drive the terminal. Bidirectional overrides reorder
 * what is read, so they go too.
 */
export const printable = (text: string): string =>
  // eslint-disable-next-line no-control-regex
  text.replace(/[\u0000-\u001f\u007f-\u009f\u2028\u2029\u202a-\u202e\u2066-\u2069]/g, "?");
