import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import type { Band, Rates } from './payTypes';

const pct = (n: number) => `${Number(n)}%`;

/** The statutory rates payroll uses, by the date they took effect. */
export function PayrollRates() {
  const { api, can } = useSession();
  const list = useLoad(() => api.get<Rates[]>('/api/v1/payroll/rates'), []);
  const [editing, setEditing] = useState<Rates | null>(null);
  return (
    <>
      <PageHeader title="Statutory rates">
        {can('payroll.manage') && list.data?.[0] && !editing && <button onClick={() => setEditing({ ...list.data![0], effectiveFrom: '', notes: '' })}>New rates from a date</button>}
      </PageHeader>
      <p className="inline-note">Each month is worked out with the rates in force on its last day. When the law changes, add new rates from the date they apply; approved runs keep the figures they were approved with. Check these against KRA, NSSF and SHA notices.</p>
      {editing && <RatesForm rates={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); list.reload(); }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.map((r) => (
        <div key={r.effectiveFrom} className="panel">
          <div className="panel-head"><h3>From {r.effectiveFrom}{r.notes && ` · ${r.notes}`}</h3>{can('payroll.manage') && <button className="link" onClick={() => setEditing(r)}>Correct</button>}</div>
          <div className="detail-grid">
            <div><span>PAYE bands a month</span>{r.payeBands.map((b, i) => <div key={i}>{b.upTo == null ? 'Above' : `Up to ${money(b.upTo)}`}: {pct(b.rate)}</div>)}</div>
            <div><span>Personal relief</span>{money(r.personalRelief)} a month</div>
            <div><span>NSSF</span>{pct(r.nssfRate)} each, employee and employer; tier I to {money(r.nssfLowerLimit)}, tier II to {money(r.nssfUpperLimit)}</div>
            <div><span>SHIF</span>{pct(r.shifRate)} of gross, at least {money(r.shifMinimum)}</div>
            <div><span>Housing levy</span>{pct(r.housingRate)} each, employee and employer</div>
            <div><span>NITA</span>{money(r.nitaPerHead)} per employee, employer</div>
          </div>
        </div>
      ))}
    </>
  );
}

function RatesForm({ rates, onClose, onSaved }: { rates: Rates; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({ ...rates });
  const [bands, setBands] = useState<{ upTo: string; rate: string }[]>(rates.payeBands.map((b) => ({ upTo: b.upTo == null ? '' : String(b.upTo), rate: String(b.rate) })));
  const [error, setError] = useState<string | null>(null);
  const num = (k: keyof Rates) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value as unknown as number });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const payeBands: Band[] = bands.map((b) => ({ upTo: b.upTo === '' ? null : Number(b.upTo), rate: Number(b.rate) }));
    try {
      await api.post('/api/v1/payroll/rates', { ...f, payeBands });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={rates.effectiveFrom ? `Correct rates from ${rates.effectiveFrom}` : 'New rates'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>In force from<input type="date" value={f.effectiveFrom} onChange={(e) => setF({ ...f, effectiveFrom: e.target.value })} disabled={!!rates.effectiveFrom} required /></label>
        <label className="wide">Notes<input value={f.notes ?? ''} onChange={(e) => setF({ ...f, notes: e.target.value })} placeholder="e.g. Finance Act 2027" /></label>
        <div className="full">
          <h4 className="group-title">PAYE bands a month</h4>
          <table className="lines">
            <thead><tr><th>Up to (blank for the top band)</th><th>Rate %</th><th /></tr></thead>
            <tbody>
              {bands.map((b, i) => (
                <tr key={i}>
                  <td><input className="num" type="number" value={b.upTo} onChange={(e) => setBands(bands.map((x, j) => (j === i ? { ...x, upTo: e.target.value } : x)))} /></td>
                  <td><input className="num" type="number" step="0.01" value={b.rate} onChange={(e) => setBands(bands.map((x, j) => (j === i ? { ...x, rate: e.target.value } : x)))} required /></td>
                  <td><button type="button" className="link" onClick={() => setBands(bands.filter((_, j) => j !== i))}>Remove</button></td>
                </tr>
              ))}
            </tbody>
          </table>
          <button type="button" className="link" onClick={() => setBands([...bands.slice(0, -1), { upTo: '', rate: '' }, ...bands.slice(-1)])}>Add a band</button>
        </div>
        <label>Personal relief a month<input type="number" step="0.01" value={f.personalRelief} onChange={num('personalRelief')} required /></label>
        <label>NSSF rate %<input type="number" step="0.01" value={f.nssfRate} onChange={num('nssfRate')} required /></label>
        <label>NSSF lower limit<input type="number" value={f.nssfLowerLimit} onChange={num('nssfLowerLimit')} required /></label>
        <label>NSSF upper limit<input type="number" value={f.nssfUpperLimit} onChange={num('nssfUpperLimit')} required /></label>
        <label>SHIF rate %<input type="number" step="0.01" value={f.shifRate} onChange={num('shifRate')} required /></label>
        <label>SHIF minimum<input type="number" value={f.shifMinimum} onChange={num('shifMinimum')} required /></label>
        <label>Housing levy %<input type="number" step="0.01" value={f.housingRate} onChange={num('housingRate')} required /></label>
        <label>NITA per employee<input type="number" value={f.nitaPerHead} onChange={num('nitaPerHead')} required /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save rates</button></div>
      </form>
    </Panel>
  );
}
