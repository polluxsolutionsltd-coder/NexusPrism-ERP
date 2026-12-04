import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, Tabs } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import { CustomerSelect, useCustomers } from '../projects/shared';
import { RETURN_MOVES, RETURN_STATUSES, label, type Asset, type ReturnDetail, type ServiceReturn, type Ticket } from './types';

const TONE: Record<string, string> = { RECEIVED: 'info', AT_SUPPLIER: 'info', REPAIRED: 'good', REPLACED: 'good', REJECTED: 'bad', RETURNED: 'good', CLOSED: 'neutral' };
const SHORT: Record<string, string> = { RECEIVED: 'Received', AT_SUPPLIER: 'At supplier', REPAIRED: 'Repaired', REPLACED: 'Replaced', REJECTED: 'Rejected', RETURNED: 'Given back', CLOSED: 'Closed' };

function Status({ status }: { status: string }) {
  return <span className={`tag tone-${TONE[status] ?? 'neutral'}`}>{SHORT[status] ?? status}</span>;
}

function useSuppliers() {
  const { api, can } = useSession();
  return useLoad(
    () => (can('purchasing.read')
      ? api.get<Record<string, unknown>[]>('/api/v1/purchasing/suppliers').then((rows) => rows.map((r) => (r.supplier ?? r) as { id: string; name: string; code: string }))
      : undefined),
    [],
  );
}

/** Faulty units taken back from customers, through the supplier and back. */
export function Returns() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openId = route[2];
  const [view, setView] = useState('OPEN');
  const [adding, setAdding] = useState(false);
  const list = useLoad(() => api.get<ServiceReturn[]>(`/api/v1/service/returns${qs({ entityId: entity!.id, view })}`), [entity!.id, view]);
  return (
    <>
      <PageHeader title={`Returns (RMA) · ${entity!.name}`}>
        {can('service.manage') && !adding && <button onClick={() => setAdding(true)}>Book in a return</button>}
      </PageHeader>
      <Tabs tabs={[['OPEN', 'Not yet given back'], ['ALL', 'All']]} active={view} onSelect={setView} />
      {adding && <ReturnForm onClose={() => setAdding(false)} onSaved={(d) => { setAdding(false); list.reload(); window.location.hash = `#/service/returns/${d.ret.id}`; }} />}
      {openId && <ReturnView id={openId} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No returns here.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Received</th><th>Unit</th><th>Customer</th><th>Fault</th><th>Supplier</th><th className="num">Days</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((r) => (
                <tr key={r.id} onClick={() => (window.location.hash = `#/service/returns/${r.id}`)} className={r.id === openId ? 'selected' : ''}>
                  <td className="nowrap">{r.number}</td><td className="nowrap">{r.receivedOn}</td>
                  <td>{r.item}{r.serial && <div className="inline-note">S/N {r.serial}</div>}</td>
                  <td>{r.customerName}</td>
                  <td>{r.fault}{r.underWarranty && <div><span className="tag tone-good">warranty</span></div>}</td>
                  <td>{r.supplierName ?? ''}{r.supplierRef && <div className="inline-note">{r.supplierRef}</div>}</td>
                  <td className="num">{r.daysOpen}</td>
                  <td><Status status={r.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function ReturnView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<ReturnDetail>(`/api/v1/service/returns/${id}`), [id]);
  const suppliers = useSuppliers();
  const [move, setMove] = useState<string | null>(null);
  const [f, setF] = useState({ date: today(), note: '', supplierId: '', supplierRef: '', waybill: '', replacementSerial: '' });
  const [error, setError] = useState<string | null>(null);
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const r = d.data.ret;
  const manage = can('service.manage');
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post(`/api/v1/service/returns/${id}/status`, {
        status: move, date: f.date, note: f.note || null, supplierId: f.supplierId || null, supplierRef: f.supplierRef || null,
        waybill: f.waybill || null, replacementSerial: f.replacementSerial || null,
      });
      setMove(null);
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={`${r.number} · ${r.item}`} onClose={() => (window.location.hash = '#/service/returns')}>
      <div className="detail-grid">
        <div><span>Status</span><Status status={r.status} /></div>
        <div><span>Customer</span>{r.customerName}</div>
        {r.assetId && <div><span>Asset</span><a href={`#/service/assets/${r.assetId}`}>{r.assetNumber}</a> · {r.assetName}</div>}
        {r.ticketId && <div><span>Ticket</span><a href={`#/service/tickets/${r.ticketId}`}>{r.ticketNumber}</a></div>}
        {r.serial && <div><span>Serial</span>{r.serial}</div>}
        <div><span>Warranty</span>{r.underWarranty ? 'Under warranty' : 'Not under warranty'}</div>
        <div><span>Received</span>{r.receivedOn}</div>
        {r.supplierName && <div><span>Supplier</span>{r.supplierName}{r.supplierRef ? ` · ${r.supplierRef}` : ''}</div>}
        {r.sentOn && <div><span>Sent</span>{r.sentOn}{r.waybill ? ` · ${r.waybill}` : ''}</div>}
        {r.outcomeOn && <div><span>Outcome</span>{r.outcomeOn}</div>}
        {r.replacementSerial && <div><span>Replacement serial</span>{r.replacementSerial}</div>}
        {r.returnedOn && <div><span>Given back</span>{r.returnedOn}</div>}
      </div>
      <h4 className="group-title">Fault</h4>
      <p className="pre">{r.fault}</p>
      {r.notes && <p className="pre">{r.notes}</p>}
      <h4 className="group-title">History</h4>
      <ul className="history">
        {d.data.events.map((e) => (
          <li key={e.id}>
            <div><strong>{e.fromStatus ? `${SHORT[e.fromStatus]} → ${SHORT[e.toStatus ?? '']}` : SHORT[e.toStatus ?? '']}</strong> <span className="muted">{new Date(e.createdAt).toLocaleString('en-KE', { timeZone: 'Africa/Nairobi' })}{e.createdByName ? ` · ${e.createdByName}` : ''}</span></div>
            {e.note && <div className="history-note">{e.note}</div>}
          </li>
        ))}
      </ul>
      <ErrorText error={error} />
      {manage && !move && (RETURN_MOVES[r.status] ?? []).length > 0 && (
        <div className="form-actions">
          {(RETURN_MOVES[r.status] ?? []).map((m) => (
            <button key={m} className={m === 'RETURNED' ? '' : 'secondary'} onClick={() => { setMove(m); setF({ ...f, supplierId: r.supplierId ?? '' }); }}>
              {m === 'AT_SUPPLIER' ? 'Send to supplier' : m === 'RETURNED' ? 'Give back to customer' : `Mark ${SHORT[m].toLowerCase()}`}
            </button>
          ))}
        </div>
      )}
      {move && (
        <form onSubmit={submit} className="grid-form">
          <h4 className="group-title full">{label(RETURN_STATUSES, move)}</h4>
          <label>Date<input type="date" value={f.date} onChange={(e) => setF({ ...f, date: e.target.value })} required /></label>
          {move === 'AT_SUPPLIER' && (
            <>
              <label className="wide">Supplier
                <select value={f.supplierId} onChange={(e) => setF({ ...f, supplierId: e.target.value })} required>
                  <option value="">Choose supplier…</option>
                  {(suppliers.data ?? []).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
                </select>
              </label>
              <label>Supplier's RMA number<input value={f.supplierRef} onChange={(e) => setF({ ...f, supplierRef: e.target.value })} /></label>
              <label>Courier waybill<input value={f.waybill} onChange={(e) => setF({ ...f, waybill: e.target.value })} /></label>
            </>
          )}
          {move === 'REPLACED' && <label>Replacement serial<input value={f.replacementSerial} onChange={(e) => setF({ ...f, replacementSerial: e.target.value })} required /></label>}
          <label className="full">Note<input value={f.note} onChange={(e) => setF({ ...f, note: e.target.value })} /></label>
          {move === 'RETURNED' && r.assetId && <p className="inline-note full">The asset goes back in service{r.status === 'REPLACED' ? ' with the replacement serial number' : ''}.</p>}
          <div className="form-actions"><button type="button" className="secondary" onClick={() => setMove(null)}>Back</button><button type="submit">Save</button></div>
        </form>
      )}
      <Attachments recordType="SERVICE_RETURN" recordId={r.id} manage={manage} intro="Photos of the unit, the supplier's report and courier documents." />
    </Panel>
  );
}

function ReturnForm({ onClose, onSaved }: { onClose: () => void; onSaved: (d: ReturnDetail) => void }) {
  const { api, entity } = useSession();
  const customers = useCustomers();
  const [f, setF] = useState({ customerId: '', assetId: '', ticketId: '', item: '', serial: '', fault: '', receivedOn: today(), notes: '' });
  const assets = useLoad(() => (f.customerId ? api.get<Asset[]>(`/api/v1/service/assets${qs({ entityId: entity!.id, customerId: f.customerId })}`) : undefined), [f.customerId]);
  const tickets = useLoad(() => (f.customerId ? api.get<Ticket[]>(`/api/v1/service/tickets${qs({ entityId: entity!.id, customerId: f.customerId, view: 'ALL' })}`) : undefined), [f.customerId]);
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      onSaved(await api.post<ReturnDetail>('/api/v1/service/returns', { ...f, entityId: entity!.id, assetId: f.assetId || null, ticketId: f.ticketId || null, item: f.item || null, serial: f.serial || null }));
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title="Book in a return" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Customer
          <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => setF({ ...f, customerId: id, assetId: '', ticketId: '' })} emptyLabel="Choose customer…" required />
        </label>
        <label className="wide">Asset
          <select value={f.assetId} onChange={(e) => setF({ ...f, assetId: e.target.value })} disabled={!f.customerId}>
            <option value="">Not in the installed base</option>
            {(assets.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name}{a.serial ? ` (S/N ${a.serial})` : ''}</option>)}
          </select>
        </label>
        <label>Ticket
          <select value={f.ticketId} onChange={(e) => setF({ ...f, ticketId: e.target.value })} disabled={!f.customerId}>
            <option value="">None</option>
            {(tickets.data ?? []).map((t) => <option key={t.id} value={t.id}>{t.number} · {t.subject}</option>)}
          </select>
        </label>
        <label className="wide">Unit{f.assetId ? ' (blank: the asset\'s name)' : ''}<input value={f.item} onChange={(e) => setF({ ...f, item: e.target.value })} required={!f.assetId} placeholder="e.g. Load cell, 30 t" /></label>
        <label>Serial{f.assetId ? ' (blank: the asset\'s)' : ''}<input value={f.serial} onChange={(e) => setF({ ...f, serial: e.target.value })} /></label>
        <label>Received<input type="date" value={f.receivedOn} onChange={(e) => setF({ ...f, receivedOn: e.target.value })} required /></label>
        <label className="full">Fault<textarea rows={2} value={f.fault} onChange={(e) => setF({ ...f, fault: e.target.value })} required /></label>
        <label className="full">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Book in</button></div>
      </form>
    </Panel>
  );
}
