import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import { label } from '../projects/types';
import { EMPLOYMENT_TYPES } from './types';
import type { PayDetail, PayItem, PayRow } from './payTypes';

const METHOD: Record<string, string> = { BANK: 'Bank', MPESA: 'M-PESA', CASH: 'Cash' };

/** Everyone's pay terms. Only payroll access sees this. */
export function PayTerms() {
  const { api, entity } = useSession();
  const list = useLoad(() => api.get<PayRow[]>(`/api/v1/payroll/employees?entityId=${entity!.id}`), [entity!.id]);
  const [open, setOpen] = useState<string | null>(null);
  return (
    <>
      <PageHeader title={`Pay · ${entity!.name}`} />
      {open && <PayEditor key={open} staffId={open} onClose={() => setOpen(null)} onSaved={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No employees yet. Add them under Employees first.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Employee</th><th>Type</th><th>Paid</th><th className="num">Salary or rate</th><th className="num">Recurring allowances</th><th className="num">Recurring deductions</th><th>Paid by</th><th /></tr></thead>
            <tbody>
              {list.data.map((r) => (
                <tr key={r.staffId} onClick={() => setOpen(r.staffId)} className={r.isActive ? (r.staffId === open ? 'selected' : '') : 'inactive'}>
                  <td>{r.name}<div className="inline-note">{r.code}{r.department && ` · ${r.department}`}</div></td>
                  <td>{label(EMPLOYMENT_TYPES, r.employmentType)}</td>
                  <td>{!r.configured ? (r.employmentType === 'CONSULTANT' ? 'Invoices' : <span className="tag tone-warn">Not set</span>) : r.payBasis === 'MONTHLY' ? 'Monthly' : 'Hourly'}</td>
                  <td className="num">{r.payBasis === 'MONTHLY' ? money(r.basicSalary) : r.payBasis === 'HOURLY' ? `${money(r.hourlyRate)} / h` : ''}</td>
                  <td className="num">{Number(r.recurringEarnings) ? money(r.recurringEarnings) : ''}</td>
                  <td className="num">{Number(r.recurringDeductions) ? money(r.recurringDeductions) : ''}</td>
                  <td>{r.paymentMethod ? METHOD[r.paymentMethod] : ''}</td>
                  <td>{r.configured && r.onPayroll === false && <span className="tag tone-neutral">Off payroll</span>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function PayEditor({ staffId, onClose, onSaved }: { staffId: string; onClose: () => void; onSaved: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<PayDetail>(`/api/v1/payroll/employees/${staffId}`), [staffId]);
  const manage = can('payroll.manage');
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  return (
    <Panel title={`Pay · ${d.data.name}`} onClose={onClose}>
      {d.data.employmentType === 'CONSULTANT'
        ? <p className="inline-note">Consultants invoice for their work and are paid as suppliers, not through payroll.</p>
        : <PayForm detail={d.data} manage={manage} onSaved={() => { d.reload(); onSaved(); }} />}
      {d.data.pay && <Items detail={d.data} manage={manage} onChanged={() => { d.reload(); onSaved(); }} />}
    </Panel>
  );
}

function PayForm({ detail, manage, onSaved }: { detail: PayDetail; manage: boolean; onSaved: () => void }) {
  const { api } = useSession();
  const p = detail.pay;
  const [f, setF] = useState({
    payBasis: p?.payBasis ?? 'MONTHLY', basicSalary: p?.basicSalary == null ? '' : String(p.basicSalary), hourlyRate: p?.hourlyRate == null ? '' : String(p.hourlyRate),
    paymentMethod: p?.paymentMethod ?? 'BANK', bankName: p?.bankName ?? '', bankBranch: p?.bankBranch ?? '', bankAccount: p?.bankAccount ?? '',
    mpesaPhone: p?.mpesaPhone ?? '', onPayroll: p?.onPayroll ?? true,
  });
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => { setSaved(false); setF({ ...f, [k]: e.target.value }); };
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put(`/api/v1/payroll/employees/${detail.staffId}`, { ...f, basicSalary: f.basicSalary || null, hourlyRate: f.hourlyRate || null });
      setSaved(true);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <form onSubmit={submit} className="grid-form">
      <fieldset disabled={!manage} className="contents">
        <label>Paid
          <select value={f.payBasis} onChange={set('payBasis')}><option value="MONTHLY">A monthly salary</option><option value="HOURLY">By approved timesheet hours</option></select>
        </label>
        {f.payBasis === 'MONTHLY'
          ? <label>Basic salary a month<AmountInput value={f.basicSalary} onChange={set('basicSalary')} required /></label>
          : <label>Rate an hour<AmountInput value={f.hourlyRate} onChange={set('hourlyRate')} required /></label>}
        <label>Pay by
          <select value={f.paymentMethod} onChange={set('paymentMethod')}><option value="BANK">Bank transfer</option><option value="MPESA">M-PESA</option><option value="CASH">Cash</option></select>
        </label>
        {f.paymentMethod === 'BANK' && (
          <>
            <label>Bank<input value={f.bankName} onChange={set('bankName')} placeholder="e.g. KCB" required /></label>
            <label>Branch<input value={f.bankBranch} onChange={set('bankBranch')} /></label>
            <label>Account number<input value={f.bankAccount} onChange={set('bankAccount')} required /></label>
          </>
        )}
        {f.paymentMethod === 'MPESA' && <label>M-PESA number<input value={f.mpesaPhone} onChange={set('mpesaPhone')} placeholder="0712 345 678" required /></label>}
        <label className="check"><input type="checkbox" checked={f.onPayroll} onChange={(e) => { setSaved(false); setF({ ...f, onPayroll: e.target.checked }); }} /> On payroll</label>
      </fieldset>
      <ErrorText error={error} />
      {manage && <div className="form-actions">{saved && <span className="inline-note">Saved.</span>}<button type="submit">Save pay</button></div>}
    </form>
  );
}

function Items({ detail, manage, onChanged }: { detail: PayDetail; manage: boolean; onChanged: () => void }) {
  const { api } = useSession();
  const thisMonth = new Date().toISOString().slice(0, 7);
  const blank = { kind: 'EARNING', name: '', amount: '', taxable: true, fromMonth: thisMonth, toMonth: '' };
  const [form, setForm] = useState<PayItem | 'new' | null>(null);
  const [f, setF] = useState(blank);
  const [error, setError] = useState<string | null>(null);
  const base = `/api/v1/payroll/employees/${detail.staffId}/items`;
  function open(i: PayItem | 'new') {
    setForm(i);
    setError(null);
    setF(i === 'new' ? blank : { kind: i.kind, name: i.name, amount: String(i.amount), taxable: i.taxable, fromMonth: i.fromMonth.slice(0, 7), toMonth: i.toMonth?.slice(0, 7) ?? '' });
  }
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      setForm(null);
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const body = () => ({ ...f, fromMonth: `${f.fromMonth}-01`, toMonth: f.toMonth ? `${f.toMonth}-01` : null });
  return (
    <>
      <h4 className="group-title">Recurring allowances and deductions {manage && !form && <button className="link" onClick={() => open('new')}>Add</button>}</h4>
      {form && (
        <form className="grid-form panel" onSubmit={(e) => { e.preventDefault(); act(() => (form === 'new' ? api.post(base, body()) : api.put(`${base}/${form.id}`, body()))); }}>
          <label>Kind<select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}><option value="EARNING">Allowance</option><option value="DEDUCTION">Deduction</option></select></label>
          <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder={f.kind === 'EARNING' ? 'e.g. House allowance' : 'e.g. SACCO, loan repayment'} required /></label>
          <label>Amount a month<AmountInput value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} required /></label>
          <label>From<input type="month" value={f.fromMonth} onChange={(e) => setF({ ...f, fromMonth: e.target.value })} required /></label>
          <label>Until<input type="month" value={f.toMonth} onChange={(e) => setF({ ...f, toMonth: e.target.value })} /></label>
          {f.kind === 'EARNING' && <label className="check"><input type="checkbox" checked={f.taxable} onChange={(e) => setF({ ...f, taxable: e.target.checked })} /> Taxable</label>}
          <ErrorText error={error} />
          <div className="form-actions">
            {form !== 'new' && <button type="button" className="secondary" onClick={() => act(() => api.del(`${base}/${form.id}`))}>Remove</button>}
            <button type="button" className="secondary" onClick={() => setForm(null)}>Cancel</button><button type="submit">Save</button>
          </div>
        </form>
      )}
      {detail.items.length === 0 ? <p className="inline-note">None.</p> : (
        <table className={manage ? 'clickable' : ''}>
          <thead><tr><th>Item</th><th>Kind</th><th className="num">A month</th><th>From</th><th>Until</th></tr></thead>
          <tbody>
            {detail.items.map((i) => (
              <tr key={i.id} onClick={() => manage && open(i)}>
                <td>{i.name}{i.kind === 'EARNING' && !i.taxable && <span className="inline-note"> · not taxable</span>}</td><td>{i.kind === 'EARNING' ? 'Allowance' : 'Deduction'}</td>
                <td className="num">{money(i.amount)}</td><td>{i.fromMonth.slice(0, 7)}</td><td>{i.toMonth?.slice(0, 7) ?? 'Ongoing'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
