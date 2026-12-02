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
}: {
  lines: BusinessLine[];
  value: string;
  onChange: (id: string) => void;
}) {
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">No business line</option>
      {lines
        .filter((l) => l.isActive)
        .map((l) => (
          <option key={l.id} value={l.id}>
            {l.name}
          </option>
        ))}
    </select>
  );
}
