import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { useTaxCodes } from '../../components/LineEditor';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { qty } from '../inventory/types';
import { FREQUENCIES, type BillingSummary, type Milestone, type Retainer } from './deliveryTypes';
import { label } from './types';

const KIND_LABEL: Record<string, string> = { MILESTONE: 'Milestone', RETAINER: 'Retainer', TIME: 'Time' };

/** Milestones, retainers and time to invoice; each invoice is made as a draft for sales to post. */
export function Billing({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const [timeTo, setTimeTo] = useState(today());
  const b = useLoad(() => api.get<BillingSummary>(`/api/v1/projects/${projectId}/billing?timeTo=${timeTo}`), [projectId, timeTo]);
  const [form, setForm] = useState<'milestone' | 'retainer' | Milestone | Retainer | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const manage = can('projects.manage');
  const bill = can('sales.manage');

  if (b.error) return <ErrorText error={b.error} />;
  if (!b.data) return <Loading />;
  const d = b.data;
  const canInvoice = bill && d.canBill;

  async function act(path: string, body?: unknown, method: 'post' | 'del' = 'post') {
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      if (method === 'del') {
        await api.del(`/api/v1/projects/${projectId}/billing/${path}`);
      } else {
        const res = await api.post<{ invoiceNumber?: string; amount?: number } | null>(`/api/v1/projects/${projectId}/billing/${path}`, body);
        if (res && !Array.isArray(res) && res.invoiceNumber) {
          setNotice(`Draft invoice ${res.invoiceNumber} for ${money(res.amount)} before VAT is ready in Sales to check and post.`);
        }
      }
      b.reload();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      <div className="stat-row">
        {d.contractValue != null && <div><span>Contract value</span><strong>{money(d.contractValue)}</strong></div>}
        <div><span>Milestones</span><strong>{money(d.milestonesTotal)}</strong></div>
        <div><span>Invoiced through billing</span><strong>{money(d.billed)}</strong></div>
        {d.contractValue != null && Number(d.milestonesTotal) > 0 && Number(d.milestonesTotal) !== Number(d.contractValue) && (
          <div><span>Milestones differ from contract by</span><strong className="negative">{money(Number(d.contractValue) - Number(d.milestonesTotal))}</strong></div>
        )}
      </div>
      {!d.canBill && <p className="inline-note">{d.cannotBillReason}.</p>}
      {notice && <p className="success">{notice}</p>}
      <ErrorText error={error} />

      <div className="page-header"><h3>Milestones</h3>{manage && !form && <button className="secondary" onClick={() => setForm('milestone')}>Add milestone</button>}</div>
      {(form === 'milestone' || (typeof form === 'object' && form !== null && 'seq' in form)) && (
        <MilestoneForm projectId={projectId} milestone={form === 'milestone' ? undefined : (form as Milestone)} onClose={() => setForm(null)} onSaved={() => { setForm(null); b.reload(); }} />
      )}
      {d.milestones.length === 0 ? <Empty>No milestones. Add them to invoice the work in stages.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead><tr><th>#</th><th>Milestone</th><th>Due</th><th className="num">Amount</th><th>Status</th><th /></tr></thead>
            <tbody>
              {d.milestones.map((m) => (
                <tr key={m.id}>
                  <td>{m.seq}</td>
                  <td>{m.name}{m.description && <div className="inline-note">{m.description}</div>}</td>
                  <td>{m.dueDate ?? ''}</td><td className="num">{money(m.amount)}</td>
                  <td>
                    {m.invoiceId ? <><StatusTag status="INVOICED" /> <a href="#/sales/invoices">{m.invoiceNumber}</a></>
                      : m.status === 'READY' ? <><StatusTag status="ACCEPTED" /> {m.acceptedOn}</> : <StatusTag status="PENDING" />}
                    {m.acceptanceNote && <div className="inline-note">{m.acceptanceNote}</div>}
                  </td>
                  <td className="nowrap">
                    {manage && !m.invoiceId && m.status === 'PENDING' && (
                      <button type="button" className="link" disabled={busy} onClick={() => {
                        const note = prompt(`Mark "${m.name}" as delivered and accepted? Note (e.g. who signed off):`);
                        if (note !== null) act(`milestones/${m.id}/accept`, { note });
                      }}>Accepted</button>
                    )}
                    {manage && !m.invoiceId && m.status === 'READY' && <button type="button" className="link" disabled={busy} onClick={() => act(`milestones/${m.id}/reopen`)}>Reopen</button>}
                    {canInvoice && !m.invoiceId && m.status === 'READY' && <button type="button" className="link" disabled={busy} onClick={() => act(`milestones/${m.id}/invoice`, {})}>Invoice</button>}
                    {manage && <button type="button" className="link" onClick={() => setForm(m)}>Edit</button>}
                    {manage && !m.invoiceId && <button type="button" className="link" onClick={() => confirm(`Remove "${m.name}"?`) && act(`milestones/${m.id}`, undefined, 'del')}>Remove</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <div className="page-header"><h3>Retainers</h3>{manage && !form && <button className="secondary" onClick={() => setForm('retainer')}>Add retainer</button>}</div>
      {(form === 'retainer' || (typeof form === 'object' && form !== null && 'frequency' in form)) && (
        <RetainerForm projectId={projectId} retainer={form === 'retainer' ? undefined : (form as Retainer)} onClose={() => setForm(null)} onSaved={() => { setForm(null); b.reload(); }} />
      )}
      {d.retainers.length === 0 ? <Empty>No retainers. Use one for support, maintenance or hosting billed every month or quarter.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead><tr><th>Retainer</th><th className="num">Fee</th><th>Runs</th><th>Next period</th><th className="num">Invoiced so far</th><th /></tr></thead>
            <tbody>
              {d.retainers.map((r) => (
                <tr key={r.id}>
                  <td>{r.description}{r.includedHours != null && <div className="inline-note">{qty(r.includedHours)} support hours included</div>}</td>
                  <td className="num">{money(r.amount)} {label(FREQUENCIES, r.frequency).toLowerCase()}</td>
                  <td>{r.startDate} to {r.endDate ?? 'ongoing'}{!r.isActive && <span className="tag tone-neutral">paused</span>}</td>
                  <td>{r.nextPeriodStart ? `${r.nextPeriodStart} to ${r.nextPeriodEnd}` : 'All invoiced'}</td>
                  <td className="num">{money(r.invoicedToDate)}</td>
                  <td className="nowrap">
                    {canInvoice && r.isActive && r.nextPeriodStart && <button type="button" className="link" disabled={busy} onClick={() => act(`retainers/${r.id}/invoice`, {})}>Invoice next period</button>}
                    {manage && <button type="button" className="link" onClick={() => setForm(r)}>Edit</button>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <div className="page-header">
        <h3>Time not yet invoiced</h3>
        <div className="actions">
          <label className="inline">Up to <input type="date" value={timeTo} onChange={(e) => setTimeTo(e.target.value)} /></label>
          {canInvoice && d.unbilledTime.length > 0 && <button className="secondary" disabled={busy} onClick={() => act('time/invoice', { timeTo })}>Invoice this time</button>}
        </div>
      </div>
      {d.unbilledTime.length === 0 ? <Empty>No approved, billable hours waiting to be invoiced.</Empty> : (
        <table>
          <thead><tr><th>Person</th><th>Dates</th><th className="num">Hours</th><th className="num">Rate</th><th className="num">Amount</th></tr></thead>
          <tbody>
            {d.unbilledTime.map((t) => (
              <tr key={`${t.staffId}-${t.chargeRate}`}>
                <td>{t.staffName}</td><td>{t.firstDate} to {t.lastDate}</td><td className="num">{qty(t.hours)}</td>
                <td className="num">{t.chargeRate == null ? <span className="negative">No charge rate</span> : money(t.chargeRate)}</td>
                <td className="num">{money(t.amount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <h3>Invoices raised</h3>
      {d.billings.length === 0 ? <Empty>Nothing invoiced from here yet.</Empty> : (
        <table>
          <thead><tr><th>Invoice</th><th>Date</th><th>Kind</th><th>For</th><th>Status</th><th className="num">Before VAT</th></tr></thead>
          <tbody>
            {d.billings.map((x) => (
              <tr key={x.id} className={x.invoiceStatus === 'CANCELLED' ? 'muted' : ''}>
                <td><a href="#/sales/invoices">{x.invoiceNumber}</a></td><td>{x.invoiceDate}</td><td>{KIND_LABEL[x.kind]}</td>
                <td>{x.label}{x.periodStart && x.kind !== 'MILESTONE' && <span className="muted"> · {x.periodStart} to {x.periodEnd}</span>}</td>
                <td><StatusTag status={x.invoiceStatus} /></td><td className="num">{money(x.amount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <p className="inline-note">Invoices are made as drafts in the company's base currency. A cancelled draft frees its milestone, period or hours to be invoiced again.</p>
    </>
  );
}

function MilestoneForm({ projectId, milestone, onClose, onSaved }: { projectId: string; milestone?: Milestone; onClose: () => void; onSaved: () => void }) {
  const taxCodes = useTaxCodes();
  const { api } = useSession();
  const [f, setF] = useState({
    name: milestone?.name ?? '', description: milestone?.description ?? '', dueDate: milestone?.dueDate ?? '',
    amount: milestone ? String(milestone.amount) : '', taxCode: milestone?.taxCode ?? 'B',
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, amount: f.amount.replace(/,/g, ''), dueDate: f.dueDate || null, description: f.description || null };
    try {
      if (milestone) await api.put(`/api/v1/projects/${projectId}/billing/milestones/${milestone.id}`, body);
      else await api.post(`/api/v1/projects/${projectId}/billing/milestones`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={milestone ? `Edit milestone ${milestone.seq}` : 'New milestone'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required placeholder="e.g. User acceptance testing passed" /></label>
        <label>Due<input type="date" value={f.dueDate} onChange={(e) => setF({ ...f, dueDate: e.target.value })} /></label>
        <label>Amount before VAT<AmountInput value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} required /></label>
        <label>VAT
          <select value={f.taxCode} onChange={(e) => setF({ ...f, taxCode: e.target.value })}>
            {taxCodes.map(([c, l]) => <option key={c} value={c}>{l}</option>)}
          </select>
        </label>
        <label className="full">What is delivered<input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save milestone</button></div>
      </form>
    </Panel>
  );
}

function RetainerForm({ projectId, retainer, onClose, onSaved }: { projectId: string; retainer?: Retainer; onClose: () => void; onSaved: () => void }) {
  const taxCodes = useTaxCodes();
  const { api } = useSession();
  const [f, setF] = useState({
    description: retainer?.description ?? '', amount: retainer ? String(retainer.amount) : '', taxCode: retainer?.taxCode ?? 'B',
    frequency: retainer?.frequency ?? 'MONTHLY', startDate: retainer?.startDate ?? today(), endDate: retainer?.endDate ?? '',
    includedHours: retainer?.includedHours == null ? '' : String(retainer.includedHours), isActive: retainer?.isActive ?? true,
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, amount: f.amount.replace(/,/g, ''), endDate: f.endDate || null, includedHours: f.includedHours || null };
    try {
      if (retainer) await api.put(`/api/v1/projects/${projectId}/billing/retainers/${retainer.id}`, body);
      else await api.post(`/api/v1/projects/${projectId}/billing/retainers`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={retainer ? 'Edit retainer' : 'New retainer'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Description<input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} required placeholder="e.g. Application support and hosting" /></label>
        <label>Fee before VAT<AmountInput value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} required /></label>
        <label>Every
          <select value={f.frequency} onChange={(e) => setF({ ...f, frequency: e.target.value })}>
            {FREQUENCIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>VAT
          <select value={f.taxCode} onChange={(e) => setF({ ...f, taxCode: e.target.value })}>
            {taxCodes.map(([c, l]) => <option key={c} value={c}>{l}</option>)}
          </select>
        </label>
        <label>Starts<input type="date" value={f.startDate} onChange={(e) => setF({ ...f, startDate: e.target.value })} required /></label>
        <label>Ends<input type="date" value={f.endDate} onChange={(e) => setF({ ...f, endDate: e.target.value })} /></label>
        <label>Support hours included<input value={f.includedHours} inputMode="decimal" onChange={(e) => setF({ ...f, includedHours: e.target.value })} /></label>
        {retainer && <label className="check"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} />Active</label>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save retainer</button></div>
      </form>
    </Panel>
  );
}
