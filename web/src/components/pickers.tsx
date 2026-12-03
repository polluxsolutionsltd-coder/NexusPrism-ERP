import type { Account, BusinessLine } from '../pages/accounting/types';

export function AccountSelect({
  accounts,
  value,
  onChange,
  filter,
  required,
}: {
  accounts: Account[];
  value: string;
  onChange: (id: string) => void;
  filter?: (a: Account) => boolean;
  required?: boolean;
}) {
  const list = accounts.filter((a) => a.isActive && (!filter || filter(a)));
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)} required={required}>
      <option value="">Choose account…</option>
      {list.map((a) => (
        <option key={a.id} value={a.id}>
          {a.code} · {a.name}
        </option>
      ))}
    </select>
  );
}

export function BusinessLineSelect({
  lines,
  value,
  onChange,
  emptyLabel = 'No business line',
  required,
}: {
  lines: BusinessLine[];
  value: string;
  onChange: (id: string) => void;
  emptyLabel?: string;
  required?: boolean;
}) {
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)} required={required}>
      <option value="">{emptyLabel}</option>
      {lines
        .filter((l) => l.isActive || l.id === value)
        .map((l) => (
          <option key={l.id} value={l.id}>
            {l.name}
          </option>
        ))}
    </select>
  );
}

/** A business line filter for lists and reports: all lines, or one. */
export function BusinessLineFilter({ lines, value, onChange }: { lines: BusinessLine[]; value: string; onChange: (id: string) => void }) {
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)} aria-label="Business line">
      <option value="">All business lines</option>
      {lines.map((l) => (
        <option key={l.id} value={l.id}>
          {l.name}
        </option>
      ))}
    </select>
  );
}
