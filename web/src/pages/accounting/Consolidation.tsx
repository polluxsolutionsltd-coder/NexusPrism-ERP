import { Fragment, useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { ErrorText, Loading, PageHeader } from '../../components/ui';

interface EntityColumn {
  id: string;
  code: string;
  name: string;
  currency: string;
  closingRate: number;
  averageRate: number;
  ratePeriodEnd: string | null;
}

interface Line {
  code: string | null;
  name: string;
  section: string;
  kind: string;
  amounts: number[];
  elimination: number;
  consolidated: number;
}

interface Consolidation {
  groupCurrency: string;
  from: string;
  to: string;
  entities: EntityColumn[];
  balanceSheet: Line[];
  profitAndLoss: Line[];
  intercompany: { receivables: number; payables: number; balanceDifference: number; revenue: number; expenses: number; tradingDifference: number };
  totals: { assets: number; liabilities: number; equity: number; income: number; expenses: number; profit: number; translationReserve: number };
  balanced: boolean;
  warnings: string[];
}

interface RateList {
  groupCurrency: string;
  currenciesNeeded: string[];
  rates: { currency: string; periodEnd: string; closingRate: number; averageRate: number }[];
}

const SECTIONS: Record<string, string> = {
  ASSET: 'Assets', LIABILITY: 'Liabilities', EQUITY: 'Equity', INCOME: 'Income', EXPENSE: 'Expenses',
};

function startOfYear() {
  return `${new Date().getFullYear()}-01-01`;
}

function blank(v: number) {
  return Number(v) ? money(v) : '';
}

/** The group's companies added together in the group currency, with intercompany taken out. */
export function Consolidation() {
  const { api, can } = useSession();
  const [from, setFrom] = useState(startOfYear());
  const [to, setTo] = useState(today());
  const report = useLoad(() => api.get<Consolidation>(`/api/v1/accounting/consolidation?from=${from}&to=${to}`), [from, to]);
  const rates = useLoad(() => api.get<RateList>('/api/v1/accounting/consolidation/rates'), []);
  const c = report.data;
  const cur = c?.groupCurrency ?? rates.data?.groupCurrency ?? '';
  return (
    <>
      <PageHeader title="Group consolidation">
        <label className="inline">From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label className="inline">To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
      </PageHeader>
      <p className="muted small">
        Every company added together in {cur || 'the group currency'}. Companies in another currency are translated with the
        rates below: balances at the closing rate, income and expenses at the average rate. Intercompany balances and
        trading are taken out; anything that does not cancel is shown as an intercompany difference.
      </p>
      <ErrorText error={report.error} />
      {!c ? (!report.error && <Loading />) : (
        <>
          <div className="stat-row">
            <div><span>Group profit for the period</span><strong>{cur} {money(c.totals.profit)}</strong></div>
            <div><span>Net assets</span><strong>{cur} {money(Number(c.totals.assets) - Number(c.totals.liabilities))}</strong></div>
            <div><span>Intercompany eliminated</span><strong>{cur} {money(c.intercompany.receivables)}</strong><span>receivables, plus {money(c.intercompany.revenue)} of trading</span></div>
            {Number(c.totals.translationReserve) !== 0 && <div><span>Translation reserve</span><strong>{cur} {money(c.totals.translationReserve)}</strong></div>}
          </div>
          {!c.balanced && <p className="notice">The consolidated balance sheet does not balance. Check each company's trial balance.</p>}
          {c.warnings.map((w) => <p key={w} className="notice">{w} {w.startsWith('Intercompany') && <a href="#/group">Open the reconciliation</a>}</p>)}
          <ConsolidatedTable title={`Profit and loss, ${c.from} to ${c.to}`} c={c} lines={c.profitAndLoss} sections={['INCOME', 'EXPENSE']}
            footer={['Profit for the period', c.totals.profit]} />
          <ConsolidatedTable title={`Balance sheet at ${c.to}`} c={c} lines={c.balanceSheet} sections={['ASSET', 'LIABILITY', 'EQUITY']}
            footer={['Liabilities and equity', Number(c.totals.liabilities) + Number(c.totals.equity)]} />
        </>
      )}
      <Rates data={rates.data} error={rates.error} canEdit={can('accounting.manage')} onChanged={() => { rates.reload(); report.reload(); }} />
    </>
  );
}

function ConsolidatedTable({ title, c, lines, sections, footer }: {
  title: string; c: Consolidation; lines: Line[]; sections: string[]; footer: [string, number];
}) {
  const span = c.entities.length + 3;
  return (
    <>
      <h3>{title}</h3>
      <div className="scroll-x">
        <table className="compact consolidation">
          <thead>
            <tr>
              <th>Account</th>
              {c.entities.map((e) => (
                <th key={e.id} className="num" title={e.ratePeriodEnd ? `${e.currency}: closing ${e.closingRate}, average ${e.averageRate} (rates of ${e.ratePeriodEnd})` : e.name}>
                  {e.code}{e.ratePeriodEnd && <span className="muted small"> {e.currency}</span>}
                </th>
              ))}
              <th className="num">Eliminations</th>
              <th className="num">Group</th>
            </tr>
          </thead>
          <tbody>
            {sections.map((s) => {
              const rows = lines.filter((l) => l.section === s && (l.kind === 'ACCOUNT' || l.amounts.some(Number) || Number(l.elimination)));
              if (rows.length === 0) return null;
              const total = rows.reduce((t, l) => t + Number(l.consolidated), 0);
              return (
                <Fragment key={s}>
                  <tr className="section-row"><th colSpan={span}>{SECTIONS[s]}</th></tr>
                  {rows.map((l) => (
                    <tr key={`${l.kind}-${l.code ?? l.name}`} className={l.kind === 'IC_DIFFERENCE' ? 'warn-row' : undefined}>
                      <td>{l.code && <span className="mono">{l.code} </span>}{l.code ? l.name : <em>{l.name}</em>}</td>
                      {l.amounts.map((a, i) => <td key={c.entities[i].id} className="num">{blank(a)}</td>)}
                      <td className="num">{blank(l.elimination)}</td>
                      <td className="num"><strong>{blank(l.consolidated)}</strong></td>
                    </tr>
                  ))}
                  <tr className="total-row"><td colSpan={span - 1}>Total {SECTIONS[s].toLowerCase()}</td><td className="num">{money(total)}</td></tr>
                </Fragment>
              );
            })}
            <tr className="total-row"><td colSpan={span - 1}>{footer[0]}</td><td className="num">{money(footer[1])}</td></tr>
          </tbody>
        </table>
      </div>
    </>
  );
}

function Rates({ data, error, canEdit, onChanged }: { data: RateList | null | undefined; error: string | null; canEdit: boolean; onChanged: () => void }) {
  const { api } = useSession();
  const [currency, setCurrency] = useState('');
  const [periodEnd, setPeriodEnd] = useState(today());
  const [closingRate, setClosing] = useState('');
  const [averageRate, setAverage] = useState('');
  const [busy, setBusy] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);

  async function save(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setSaveError(null);
    try {
      await api.put('/api/v1/accounting/consolidation/rates', { currency: currency || data?.currenciesNeeded[0], periodEnd, closingRate, averageRate });
      setClosing('');
      setAverage('');
      onChanged();
    } catch (err) {
      setSaveError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  async function remove(c: string, d: string) {
    if (!window.confirm(`Delete the ${c} rates of ${d}?`)) return;
    try {
      await api.del(`/api/v1/accounting/consolidation/rates/${c}/${d}`);
      onChanged();
    } catch (err) {
      setSaveError((err as Error).message);
    }
  }

  return (
    <>
      <h3>Translation rates</h3>
      <ErrorText error={error} />
      {data && (
        <>
          <p className="muted small">
            {data.currenciesNeeded.length === 0
              ? `Every company keeps its books in ${data.groupCurrency}, so no rates are needed.`
              : `One unit of each currency in ${data.groupCurrency}. The report uses the latest rates dated on or before its end date. Needed for: ${data.currenciesNeeded.join(', ')}.`}
          </p>
          {data.rates.length > 0 && (
            <table className="compact">
              <thead><tr><th>Currency</th><th>Period end</th><th className="num">Closing rate</th><th className="num">Average rate</th>{canEdit && <th />}</tr></thead>
              <tbody>
                {data.rates.map((r) => (
                  <tr key={`${r.currency}-${r.periodEnd}`}>
                    <td>{r.currency}</td><td>{r.periodEnd}</td>
                    <td className="num">{Number(r.closingRate)}</td><td className="num">{Number(r.averageRate)}</td>
                    {canEdit && <td><button className="link" onClick={() => remove(r.currency, r.periodEnd)}>Delete</button></td>}
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {canEdit && data.currenciesNeeded.length > 0 && (
            <form className="inline-form" onSubmit={save}>
              <label>Currency
                <select value={currency || data.currenciesNeeded[0]} onChange={(e) => setCurrency(e.target.value)}>
                  {data.currenciesNeeded.map((c) => <option key={c}>{c}</option>)}
                </select>
              </label>
              <label>Period end<input type="date" value={periodEnd} onChange={(e) => setPeriodEnd(e.target.value)} required /></label>
              <label>Closing rate<AmountInput value={closingRate} onChange={(e) => setClosing(e.target.value)} required /></label>
              <label>Average rate<AmountInput value={averageRate} onChange={(e) => setAverage(e.target.value)} required /></label>
              <button disabled={busy}>Save rates</button>
            </form>
          )}
          <ErrorText error={saveError} />
        </>
      )}
    </>
  );
}
