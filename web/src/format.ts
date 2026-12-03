const moneyFormat = new Intl.NumberFormat('en-KE', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** 1234.5 → "1,234.50"; blank for null. */
export function money(value: number | string | null | undefined): string {
  if (value === null || value === undefined || value === '') return '';
  return moneyFormat.format(Number(value));
}

export function today(): string {
  return new Date().toISOString().slice(0, 10);
}

export function firstOfMonth(): string {
  const d = new Date();
  return new Date(Date.UTC(d.getFullYear(), d.getMonth(), 1)).toISOString().slice(0, 10);
}

export function addDays(date: string, days: number): string {
  const d = new Date(`${date}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

/** Rounds to cents, avoiding binary floating point drift in running totals. */
export function round2(n: number): number {
  return Math.round((n + Number.EPSILON) * 100) / 100;
}

/** Reads a number typed by a person, allowing thousands separators: "1,250,000.50" → 1250000.5. */
export function num(value: string | number | null | undefined): number {
  if (value === null || value === undefined) return NaN;
  return Number(String(value).replace(/[,\s_]/g, ''));
}
