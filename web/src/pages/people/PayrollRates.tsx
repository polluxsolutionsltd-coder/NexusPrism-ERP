import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import type { Band, ContributionRule, CountryRates, Rates } from './payTypes';
import { AmountInput } from '../../components/AmountInput';
import { num as parseNum } from '../../format';

const pct = (n: number) => `${Number(n)}%`;

/** The statutory rates payroll uses, by the date they took effect. */
export function PayrollRates() {
  const { entity } = useSession();
  const pack = entity?.countryPack;
  if (pack && pack.code !== 'KE') {
    if (!pack.payroll) return <p className="notice">Payroll is not available for companies in {pack.name} yet.</p>;
    return <CountryPayrollRates country={pack.code} name={pack.name} />;
  }
  return <KenyaPayrollRates />;
}

function KenyaPayrollRates() {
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

const BASES: Record<string, string> = { GROSS: 'gross pay', TAXABLE: 'taxable pay', NET: 'net pay after tax' };

/** Rates for a country other than Kenya: income tax bands, relief, and each contribution or levy. */
function CountryPayrollRates({ country, name }: { country: string; name: string }) {
  const { api, can } = useSession();
  const list = useLoad(() => api.get<CountryRates[]>(`/api/v1/payroll/country-rates?country=${country}`), [country]);
  const [editing, setEditing] = useState<CountryRates | null>(null);
  return (
    <>
      <PageHeader title={`Statutory rates · ${name}`}>
        {can('payroll.manage') && list.data?.[0] && !editing && <button onClick={() => setEditing({ ...list.data![0], effectiveFrom: '', notes: '' })}>New rates from a date</button>}
      </PageHeader>
      <p className="inline-note">Each month is worked out with the rates in force on its last day. These were set up from published rates in late 2026: have a local adviser check them before the first run, and add new rates when the law changes.</p>
      {editing && <CountryRatesForm rates={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); list.reload(); }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.map((r) => (
        <div key={r.effectiveFrom} className="panel">
          <div className="panel-head"><h3>From {r.effectiveFrom}</h3>{can('payroll.manage') && <button className="link" onClick={() => setEditing(r)}>Correct</button>}</div>
          {r.notes && <p className="inline-note">{r.notes}</p>}
          <div className="detail-grid">
            <div><span>Income tax bands a month</span>{r.payeBands.map((b, i) => <div key={i}>{b.upTo == null ? 'Above' : `Up to ${money(b.upTo)}`}: {pct(b.rate)}</div>)}</div>
            {Number(r.personalRelief) > 0 && <div><span>Personal relief</span>{money(r.personalRelief)} a month</div>}
            {r.contributions.map((c) => (
              <div key={c.code}><span>{c.label}</span>
                {Number(c.employeeRate) > 0 && `Employee ${pct(c.employeeRate)}`}{Number(c.employeeRate) > 0 && Number(c.employerRate) > 0 && ', '}
                {Number(c.employerRate) > 0 && `${Number(c.employeeRate) > 0 ? 'employer' : 'Employer'} ${pct(c.employerRate)}`} of {BASES[c.base]}
                {c.cap != null && Number(c.cap) > 0 && `, up to ${money(c.cap)}`}
                {c.deductible && '; comes off pay before tax'}
                {c.minEmployees != null && `; employers with ${c.minEmployees} or more staff`}
              </div>
            ))}
          </div>
        </div>
      ))}
    </>
  );
}

function CountryRatesForm({ rates, onClose, onSaved }: { rates: CountryRates; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({ effectiveFrom: rates.effectiveFrom, notes: rates.notes ?? '', personalRelief: String(rates.personalRelief ?? 0) });
  const [bands, setBands] = useState(rates.payeBands.map((b) => ({ upTo: b.upTo == null ? '' : String(b.upTo), rate: String(b.rate) })));
  const [items, setItems] = useState(rates.contributions.map((c) => ({ ...c, employeeRate: String(c.employeeRate), employerRate: String(c.employerRate),
    cap: c.cap == null ? '' : String(c.cap), minEmployees: c.minEmployees == null ? '' : String(c.minEmployees) })));
  const [error, setError] = useState<string | null>(null);
  type Item = (typeof items)[number];
  const setItem = (i: number, patch: Partial<Item>) => setItems(items.map((x, j) => (j === i ? { ...x, ...patch } : x)));
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const payeBands: Band[] = bands.map((b) => ({ upTo: b.upTo === '' ? null : parseNum(b.upTo), rate: Number(b.rate) }));
    const contributions: ContributionRule[] = items.map((c) => ({ ...c, code: c.code.toUpperCase(), employeeRate: Number(c.employeeRate || 0),
      employerRate: Number(c.employerRate || 0), cap: c.cap === '' ? null : parseNum(c.cap), minEmployees: c.minEmployees === '' ? null : Number(c.minEmployees) }));
    try {
      await api.post('/api/v1/payroll/country-rates', { countryCode: rates.countryCode, effectiveFrom: f.effectiveFrom, notes: f.notes,
        personalRelief: parseNum(f.personalRelief) || 0, payeBands, contributions });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={rates.effectiveFrom ? `Correct rates from ${rates.effectiveFrom}` : 'New rates'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>In force from<input type="date" value={f.effectiveFrom} onChange={(e) => setF({ ...f, effectiveFrom: e.target.value })} disabled={!!rates.effectiveFrom} required /></label>
        <label>Personal relief a month<AmountInput value={f.personalRelief} onChange={(e) => setF({ ...f, personalRelief: e.target.value })} /></label>
        <label className="wide">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} placeholder="e.g. Finance Act 2027" /></label>
        <div className="full">
          <h4 className="group-title">Income tax bands a month</h4>
          <table className="lines">
            <thead><tr><th>Up to (blank for the top band)</th><th>Rate %</th><th /></tr></thead>
            <tbody>
              {bands.map((b, i) => (
                <tr key={i}>
                  <td><AmountInput className="num" value={b.upTo} onChange={(e) => setBands(bands.map((x, j) => (j === i ? { ...x, upTo: e.target.value } : x)))} /></td>
                  <td><input className="num" type="number" step="0.01" value={b.rate} onChange={(e) => setBands(bands.map((x, j) => (j === i ? { ...x, rate: e.target.value } : x)))} required /></td>
                  <td><button type="button" className="link" onClick={() => setBands(bands.filter((_, j) => j !== i))}>Remove</button></td>
                </tr>
              ))}
            </tbody>
          </table>
          <button type="button" className="link" onClick={() => setBands([...bands.slice(0, -1), { upTo: '', rate: '' }, ...bands.slice(-1)])}>Add a band</button>
        </div>
        <div className="full">
          <h4 className="group-title">Contributions and levies</h4>
          <table className="lines">
            <thead><tr><th>Code</th><th>Name</th><th>Employee %</th><th>Employer %</th><th>On</th><th>Before tax</th><th>Pay limit</th><th>Min. staff</th><th /></tr></thead>
            <tbody>
              {items.map((c, i) => (
                <tr key={i}>
                  <td><input value={c.code} onChange={(e) => setItem(i, { code: e.target.value.toUpperCase() })} required size={8} /></td>
                  <td><input value={c.label} onChange={(e) => setItem(i, { label: e.target.value })} required /></td>
                  <td><input className="num" type="number" step="0.01" value={c.employeeRate} onChange={(e) => setItem(i, { employeeRate: e.target.value })} /></td>
                  <td><input className="num" type="number" step="0.01" value={c.employerRate} onChange={(e) => setItem(i, { employerRate: e.target.value })} /></td>
                  <td><select value={c.base} onChange={(e) => setItem(i, { base: e.target.value as ContributionRule['base'] })}>
                    <option value="GROSS">Gross pay</option><option value="TAXABLE">Taxable pay</option><option value="NET">Net pay</option></select></td>
                  <td><input type="checkbox" checked={c.deductible} disabled={c.base === 'NET'} onChange={(e) => setItem(i, { deductible: e.target.checked })} /></td>
                  <td><AmountInput className="num" value={c.cap} onChange={(e) => setItem(i, { cap: e.target.value })} placeholder="none" /></td>
                  <td><input className="num" type="number" value={c.minEmployees} onChange={(e) => setItem(i, { minEmployees: e.target.value })} placeholder="any" /></td>
                  <td><button type="button" className="link" onClick={() => setItems(items.filter((_, j) => j !== i))}>Remove</button></td>
                </tr>
              ))}
            </tbody>
          </table>
          <button type="button" className="link" onClick={() => setItems([...items, { code: '', label: '', employeeRate: '0', employerRate: '0', base: 'GROSS', deductible: false, cap: '', minEmployees: '' }])}>Add a contribution</button>
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save rates</button></div>
      </form>
    </Panel>
  );
}
