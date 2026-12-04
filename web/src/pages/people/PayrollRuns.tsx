import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { DocumentActions } from '../../components/DocumentActions';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import type { Account } from '../accounting/types';
import { employerCost, monthName, type Run, type RunDetail, type SlipDetail } from './payTypes';

const go = (id?: string, slip?: string) => (window.location.hash = `#/people/payroll${id ? `/${id}` : ''}${slip ? `/${slip}` : ''}`);

function nextPeriod(runs: Run[]): string {
  const d = new Date();
  const latest = runs[0]?.period;
  if (latest) {
    const [y, m] = latest.split('-').map(Number);
    return `${m === 12 ? y + 1 : y}-${String(m === 12 ? 1 : m + 1).padStart(2, '0')}-01`;
  }
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`;
}

/** Monthly payroll runs: prepare, check, approve and pay. */
export function PayrollRuns() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const list = useLoad(() => api.get<Run[]>(`/api/v1/payroll/runs?entityId=${entity!.id}`), [entity!.id]);
  const [creating, setCreating] = useState(false);
  if (route[2]) return <RunView key={route[2]} id={route[2]} slipId={route[3]} onChanged={list.reload} />;
  return (
    <>
      <PageHeader title={`Payroll · ${entity!.name}`}>
        {can('payroll.manage') && !creating && <button onClick={() => setCreating(true)}>New payroll run</button>}
      </PageHeader>
      {creating && list.data && <NewRun period={nextPeriod(list.data)} onClose={() => setCreating(false)} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="payroll runs" /> : list.data.length === 0 ? <Empty>No payroll runs yet. Set each employee's pay under Pay, then start a run for the month.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Run</th><th>Month</th><th>Pay date</th><th className="num">People</th><th className="num">Gross pay</th><th className="num">PAYE</th><th className="num">Net pay</th><th className="num">Cost to company</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((r) => (
              <tr key={r.id} onClick={() => go(r.id)}>
                <td>{r.number}</td><td>{monthName(r.period)}</td><td>{r.payDate}</td><td className="num">{r.people}</td>
                <td className="num">{money(r.grossPay)}</td><td className="num">{money(r.paye)}</td><td className="num">{money(r.netPay)}</td>
                <td className="num">{money(employerCost(r))}</td><td><StatusTag status={r.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function NewRun({ period, onClose }: { period: string; onClose: () => void }) {
  const { api, entity } = useSession();
  const [f, setF] = useState({ period: period.slice(0, 7), payDate: '', notes: '' });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const lastDay = (ym: string) => {
    const [y, m] = ym.split('-').map(Number);
    return new Date(Date.UTC(y, m, 0)).toISOString().slice(0, 10);
  };
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      const d = await api.post<RunDetail>('/api/v1/payroll/runs', { entityId: entity!.id, period: `${f.period}-01`, payDate: f.payDate || lastDay(f.period), notes: f.notes || null });
      go(d.run.id);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Panel title="New payroll run" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Month<input type="month" value={f.period} onChange={(e) => setF({ ...f, period: e.target.value })} required /></label>
        <label>Pay date<input type="date" value={f.payDate} onChange={(e) => setF({ ...f, payDate: e.target.value })} placeholder={lastDay(f.period)} /></label>
        <label className="wide">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <p className="inline-note full">Salaried staff get their monthly salary, pro rata if they joined or left in the month and less any unpaid leave; hourly staff get their approved timesheet hours. Recurring allowances and deductions are added. You can add one-off lines before approving.</p>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Working it out…' : 'Prepare draft'}</button></div>
      </form>
    </Panel>
  );
}

async function downloadCsv(api: ReturnType<typeof useSession>['api'], path: string, name: string) {
  const blob = await api.blob(path);
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 60000);
}

const FILES: [string, string][] = [['paye', 'PAYE (P10)'], ['nssf', 'NSSF'], ['shif', 'SHIF'], ['housing', 'Housing levy'], ['payments', 'Bank and M-PESA list']];
const GENERAL_FILES: [string, string][] = [['paye', 'Income tax'], ['contributions', 'Contributions and levies'], ['payments', 'Payment list']];

function RunView({ id, slipId, onChanged }: { id: string; slipId?: string; onChanged: () => void }) {
  const { api, entity, can } = useSession();
  const d = useLoad(() => api.get<RunDetail>(`/api/v1/payroll/runs/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [paying, setPaying] = useState(false);
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    setBusy(true);
    try {
      await fn();
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const { run: r, payslips, warnings } = d.data;
  const draft = r.status === 'DRAFT';
  const kenya = (entity!.countryCode ?? 'KE') === 'KE';
  // Outside Kenya, one column per contribution the employee pays.
  const codes: [string, string][] = [];
  for (const s of payslips) for (const c of s.statutory ?? []) if (Number(c.employee) && !codes.some(([k]) => k === c.code)) codes.push([c.code, c.label]);
  const employeePart = (s: { statutory: { code: string; employee: number }[] }, code: string) => Number((s.statutory ?? []).find((c) => c.code === code)?.employee ?? 0);
  return (
    <>
      <PageHeader title={`${r.number} · ${monthName(r.period)}`}>
        <button className="secondary" onClick={() => go()}>All runs</button>
        {draft && can('payroll.manage') && <button className="secondary" disabled={busy} onClick={() => act(() => api.post(`/api/v1/payroll/runs/${id}/recalculate`))}>Work out again</button>}
        {draft && can('payroll.manage') && <button className="secondary" disabled={busy} onClick={() => confirm('Delete this draft run?') && act(async () => { await api.del(`/api/v1/payroll/runs/${id}`); go(); })}>Delete draft</button>}
        {draft && can('payroll.approve') && <button disabled={busy || payslips.length === 0} onClick={() => confirm(`Approve ${r.number}? It will be posted to the ledger and can no longer be changed.`) && act(() => api.post(`/api/v1/payroll/runs/${id}/approve`))}>Approve and post</button>}
        {r.status === 'APPROVED' && can('payroll.approve') && !paying && <button onClick={() => setPaying(true)}>Record payment</button>}
      </PageHeader>
      <ErrorText error={error} />
      {paying && <PayForm runId={id} net={r.netPay} onClose={() => setPaying(false)} onPaid={() => { setPaying(false); d.reload(); onChanged(); }} />}
      <div className="stat-row">
        <div><span>Status</span><strong><StatusTag status={r.status} /></strong></div>
        <div><span>People</span><strong>{r.people}</strong></div>
        <div><span>Gross pay</span><strong>{money(r.grossPay)}</strong></div>
        <div><span>PAYE</span><strong>{money(r.paye)}</strong></div>
        {kenya ? <>
          <div><span>NSSF (both)</span><strong>{money(Number(r.nssf) + Number(r.employerNssf))}</strong></div>
          <div><span>SHIF</span><strong>{money(r.shif)}</strong></div>
          <div><span>Housing levy (both)</span><strong>{money(Number(r.housingLevy) + Number(r.employerHousing))}</strong></div>
        </> : <div><span>Contributions and levies (both)</span><strong>{money(Number(r.statutoryEmployee) + Number(r.statutoryEmployer))}</strong></div>}
        <div><span>Net pay</span><strong>{money(r.netPay)}</strong></div>
        <div><span>Cost to company</span><strong>{money(employerCost(r))}</strong></div>
      </div>
      <div className="detail-grid">
        <div><span>Pay date</span>{r.payDate}</div>
        {r.journalNumber && <div><span>Posted as</span>{r.journalNumber}</div>}
        {r.approvedByName && <div><span>Approved by</span>{r.approvedByName}</div>}
        {r.paidOn && <div><span>Paid</span>{r.paidOn} · {r.paymentNumber}</div>}
        {r.notes && <div><span>Notes</span>{r.notes}</div>}
      </div>
      {warnings.length > 0 && (
        <div className="panel warn-box">
          <strong>{draft ? 'Check before approving' : 'Notes on this run'}</strong>
          <ul className="plain">{warnings.map((w, i) => <li key={i}><a href={`#/people/employees/${w.staffId}`}>{w.staffName}</a>: {w.message}</li>)}</ul>
        </div>
      )}
      {slipId && <SlipView key={slipId} id={slipId} editable={draft && can('payroll.manage')} onClose={() => go(id)} onChanged={d.reload} />}
      {payslips.length === 0 ? <Empty>Nobody is on this run. Set pay terms under Pay and work it out again.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Employee</th><th className="num">Gross</th>{kenya ? <><th className="num">NSSF</th><th className="num">SHIF</th><th className="num">Housing</th></> : codes.map(([k, l]) => <th key={k} className="num">{l}</th>)}<th className="num">PAYE</th><th className="num">Other</th><th className="num">Net pay</th><th>Paid by</th></tr></thead>
            <tbody>
              {payslips.map((s) => (
                <tr key={s.id} onClick={() => go(id, s.id)} className={s.id === slipId ? 'selected' : ''}>
                  <td>{s.staffName}<div className="inline-note">{s.staffCode}{s.payBasis === 'HOURLY' && ` · ${Number(s.hours)} h`}{Number(s.unpaidDays) > 0 && ` · ${Number(s.unpaidDays)} unpaid days`}</div></td>
                  <td className="num">{money(s.grossPay)}</td>
                  {kenya ? <><td className="num">{money(Number(s.nssfTier1) + Number(s.nssfTier2))}</td><td className="num">{money(s.shif)}</td><td className="num">{money(s.housingLevy)}</td></>
                    : codes.map(([k]) => <td key={k} className="num">{money(employeePart(s, k))}</td>)}
                  <td className="num">{money(s.paye)}</td><td className="num">{Number(s.otherDeductions) ? money(s.otherDeductions) : ''}</td>
                  <td className="num"><strong>{money(s.netPay)}</strong></td><td>{({ BANK: 'Bank', MPESA: 'M-PESA', CASH: 'Cash' } as Record<string, string>)[s.paymentMethod]}</td>
                </tr>
              ))}
            </tbody>
            <tfoot>
              <tr><td>Total</td><td className="num">{money(r.grossPay)}</td>
                {kenya ? <><td className="num">{money(r.nssf)}</td><td className="num">{money(r.shif)}</td><td className="num">{money(r.housingLevy)}</td></>
                  : codes.map(([k]) => <td key={k} className="num">{money(payslips.reduce((t, s) => t + employeePart(s, k), 0))}</td>)}
                <td className="num">{money(r.paye)}</td><td className="num">{money(r.otherDeductions)}</td><td className="num"><strong>{money(r.netPay)}</strong></td><td /></tr>
            </tfoot>
          </table>
        </div>
      )}
      {payslips.length > 0 && (
        <>
          <h4 className="group-title">Returns and payment files</h4>
          <div className="actions">
            {(kenya ? FILES : GENERAL_FILES).map(([k, l]) => <button key={k} className="secondary" onClick={() => downloadCsv(api, `/api/v1/payroll/runs/${id}/files/${k}.csv`, `${entity!.code}-${r.number}-${k}.csv`).catch((e) => setError(e.message))}>{l}</button>)}
          </div>
          <p className="inline-note">{kenya
            ? 'CSV files with the figures for KRA iTax (P10), NSSF, SHA and the housing levy returns, and the list for the bank or M-PESA bulk payment. PAYE, SHIF, NSSF and the housing levy are due by the 9th of the following month.'
            : `CSV files with each person's income tax and contributions for the returns to ${entity!.countryPack?.taxAuthority ?? 'the tax authority'} and the social security fund, and the payment list. Check the deadlines and the authority's own templates.`}</p>
        </>
      )}
    </>
  );
}

function PayForm({ runId, net, onClose, onPaid }: { runId: string; net: number; onClose: () => void; onPaid: () => void }) {
  const { api, entity } = useSession();
  const accounts = useLoad(() => api.get<Account[]>(`/api/v1/accounting/accounts?entityId=${entity!.id}`), [entity!.id]);
  const banks = (accounts.data ?? []).filter((a) => a.isBank && a.isActive);
  const [f, setF] = useState({ bankAccountId: '', paidOn: today(), reference: '' });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post(`/api/v1/payroll/runs/${runId}/pay`, { ...f, bankAccountId: f.bankAccountId || banks[0]?.id });
      onPaid();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={`Record payment of ${money(net)} net salaries`} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Paid from
          <select value={f.bankAccountId || banks[0]?.id || ''} onChange={(e) => setF({ ...f, bankAccountId: e.target.value })}>
            {banks.map((a) => <option key={a.id} value={a.id}>{a.code} · {a.name}</option>)}
          </select>
        </label>
        <label>Paid on<input type="date" value={f.paidOn} onChange={(e) => setF({ ...f, paidOn: e.target.value })} required /></label>
        <label className="wide">Reference<input value={f.reference} onChange={(e) => setF({ ...f, reference: e.target.value })} placeholder="e.g. EFT batch number" /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Record payment</button></div>
      </form>
    </Panel>
  );
}

function SlipView({ id, editable, onClose, onChanged }: { id: string; editable: boolean; onClose: () => void; onChanged: () => void }) {
  const { api } = useSession();
  const d = useLoad(() => api.get<SlipDetail>(`/api/v1/payroll/payslips/${id}`), [id]);
  const [f, setF] = useState({ kind: 'EARNING', name: '', amount: '', taxable: true });
  const [error, setError] = useState<string | null>(null);
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const s = d.data?.payslip;
  return (
    <Panel title={s ? `Payslip · ${s.staffName}` : 'Payslip'} onClose={onClose}>
      <ErrorText error={error ?? d.error} />
      {d.data && s && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/payslips/${id}.pdf`} number={`${d.data.run.number}-${s.staffCode}`} /></div>
          <div className="slip-grid">
            <table>
              <thead><tr><th>Earnings</th><th className="num">Amount</th>{editable && <th />}</tr></thead>
              <tbody>
                {d.data.lines.filter((l) => l.kind === 'EARNING').map((l) => (
                  <tr key={l.id}><td>{l.name}{!l.taxable && <span className="inline-note"> · not taxable</span>}</td><td className="num">{money(l.amount)}</td>
                    {editable && <td>{l.source === 'ONE_OFF' && <button className="link" onClick={() => act(() => api.del(`/api/v1/payroll/payslips/${id}/lines/${l.id}`))}>Remove</button>}</td>}</tr>
                ))}
              </tbody>
              <tfoot><tr><td>Gross pay</td><td className="num">{money(s.grossPay)}</td>{editable && <td />}</tr></tfoot>
            </table>
            <table>
              <thead><tr><th>Deductions</th><th className="num">Amount</th>{editable && <th />}</tr></thead>
              <tbody>
                {s.countryCode === 'KE' ? <>
                  <tr><td>NSSF tier I and II</td><td className="num">{money(Number(s.nssfTier1) + Number(s.nssfTier2))}</td>{editable && <td />}</tr>
                  <tr><td>SHIF</td><td className="num">{money(s.shif)}</td>{editable && <td />}</tr>
                  <tr><td>Housing levy</td><td className="num">{money(s.housingLevy)}</td>{editable && <td />}</tr>
                </> : s.statutory.filter((c) => Number(c.employee)).map((c) => (
                  <tr key={c.code}><td>{c.label}</td><td className="num">{money(c.employee)}</td>{editable && <td />}</tr>
                ))}
                <tr><td>PAYE <span className="inline-note">({money(s.taxCharged)} on {money(s.taxablePay)} taxable, less {money(s.personalRelief)} relief)</span></td><td className="num">{money(s.paye)}</td>{editable && <td />}</tr>
                {d.data.lines.filter((l) => l.kind === 'DEDUCTION').map((l) => (
                  <tr key={l.id}><td>{l.name}</td><td className="num">{money(l.amount)}</td>
                    {editable && <td>{l.source === 'ONE_OFF' && <button className="link" onClick={() => act(() => api.del(`/api/v1/payroll/payslips/${id}/lines/${l.id}`))}>Remove</button>}</td>}</tr>
                ))}
              </tbody>
              <tfoot><tr><td>Net pay</td><td className="num"><strong>{money(s.netPay)}</strong></td>{editable && <td />}</tr></tfoot>
            </table>
          </div>
          <p className="inline-note">Employer pays on top: {s.countryCode === 'KE'
            ? `NSSF ${money(s.employerNssf)}, housing levy ${money(s.employerHousing)}, NITA ${money(s.nita)}`
            : s.statutory.filter((c) => Number(c.employer)).map((c) => `${c.label} ${money(c.employer)}`).join(', ') || 'nothing'}. Paid to {s.payTo}.</p>
          {editable && (
            <form className="grid-form" onSubmit={(e) => { e.preventDefault(); act(async () => { await api.post(`/api/v1/payroll/payslips/${id}/lines`, f); setF({ kind: 'EARNING', name: '', amount: '', taxable: true }); }); }}>
              <label>Add
                <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}><option value="EARNING">An earning</option><option value="DEDUCTION">A deduction</option></select>
              </label>
              <label className="wide">Description<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder={f.kind === 'EARNING' ? 'e.g. Overtime 6 hours' : 'e.g. Salary advance recovered'} required /></label>
              <label>Amount<AmountInput value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} required /></label>
              {f.kind === 'EARNING' && <label className="check"><input type="checkbox" checked={f.taxable} onChange={(e) => setF({ ...f, taxable: e.target.checked })} /> Taxable</label>}
              <div className="form-actions"><button type="submit">Add line</button></div>
            </form>
          )}
        </>
      )}
    </Panel>
  );
}
