/** CSV parsing shared by the CSV and external-service imports (#1436). */

import { MAX_IMPORT_ROWS } from "../import-validation.js";

/**
 * The most rows (the header beside them) and cells one file may hold. Counted
 * while parsing: a body of nothing but line breaks or commas would otherwise
 * fill gigabytes before anything could refuse it. The widest export read here
 * has about 20 columns.
 */
const MAX_CSV_ROWS = MAX_IMPORT_ROWS + 1;
const MAX_CSV_CELLS = MAX_IMPORT_ROWS * 40;

/** The file's rows without its blank lines, or null when it holds more than an import takes. */
export function parseCsv(input: string, limits = { rows: MAX_CSV_ROWS, cells: MAX_CSV_CELLS }): string[][] | null {
  const rows: string[][] = [];
  let cells = 0;
  let row: string[] = [];
  let field = "";
  let inQuotes = false;

  for (let i = 0; i < input.length; i++) {
    const ch = input[i];

    if (inQuotes) {
      if (ch === '"') {
        if (input[i + 1] === '"') {
          field += '"';
          i++;
        } else {
          inQuotes = false;
        }
      } else {
        field += ch;
      }
      continue;
    }

    if (ch === '"') {
      inQuotes = true;
    } else if (ch === ",") {
      if (++cells > limits.cells) return null;
      row.push(field);
      field = "";
    } else if (ch === "\n" || ch === "\r") {
      if (ch === "\r" && input[i + 1] === "\n") i++;
      if (field === "" && row.length === 0) continue;
      if (++cells > limits.cells || rows.length >= limits.rows) return null;
      row.push(field);
      rows.push(row);
      row = [];
      field = "";
    } else {
      field += ch;
    }
  }

  if (field.length > 0 || row.length > 0) {
    if (rows.length >= limits.rows) return null;
    row.push(field);
    rows.push(row);
  }

  return rows;
}
