import { useState } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import { money, today } from '../format';
import { Empty, ErrorText, Loading, PageHeader } from './ui';
import { BusinessLineFilter } from './pickers';
import { useAccountingLookups } from '../pages/accounting/lookups';

interface AgingRow {
  partyId: string;
  partyName: string;
  current: number;
  days1To30: number;
  days31To60: number;
  days61To90: number;
  over90: number;
  total: number;
}

const COLUMNS: [keyof AgingRow, string][] = [
  ['current', 'Not yet due'],
  ['days1To30', '1–30 days'],
  ['days31To60', '31–60 days'],
  ['days61To90', '61–90 days'],
  ['over90', 'Over 90 days'],
  ['total', 'Total'],
];

/** Receivables or payables ageing, in the company's base currency. */
export function AgingReport({ path, title, party }: { path: string; title: string; party: string }) {
  const { api, entity } = useSession();
  const { businessLines } = useAccountingLookups();
  const [asOf, setAsOf] = useState(today());
  const [line, setLine] = useState('');
  const rows = useLoad(
    () => api.get<AgingRow[]>(`${path}?entityId=${entity!.id}&asOf=${asOf}${line ? `&businessLineId=${line}` : ''}`),
    [entity!.id, asOf, line],
  );
  const sum = (k: keyof AgingRow) => (rows.data ?? []).reduce((s, r) => s + Number(r[k]), 0);
  return (
    <>
      <PageHeader title={`${title} · ${entity!.name} (${entity!.baseCurrency})`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <label className="inline">As of<input type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} /></label>
      </PageHeader>
      <ErrorText error={rows.error} />
      {!rows.data ? <Loading /> : rows.data.length === 0 ? <Empty>Nothing outstanding.</Empty> : (
        <table>
          <thead><tr><th>{party}</th>{COLUMNS.map(([k, l]) => <th key={k} className="num">{l}</th>)}</tr></thead>
          <tbody>
            {rows.data.map((r) => (
              <tr key={r.partyId}><td>{r.partyName}</td>{COLUMNS.map(([k]) => <td key={k} className="num">{Number(r[k]) ? money(r[k] as number) : ''}</td>)}</tr>
            ))}
          </tbody>
          <tfoot><tr><td><strong>Total</strong></td>{COLUMNS.map(([k]) => <td key={k} className="num"><strong>{money(sum(k))}</strong></td>)}</tr></tfoot>
        </table>
      )}
    </>
  );
}
