import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { Empty, ErrorText, Loading, PageHeader, Panel, Tabs } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import { CustomerSelect, useCustomers } from '../projects/shared';
import {
  PRIORITIES, TICKET_CHANNELS, TICKET_KINDS, TICKET_MOVES, TICKET_STATUSES, label,
  type Asset, type Assignee, type Ticket, type TicketDetail, type TicketSummary,
} from './types';

const VIEWS: [string, string][] = [
  ['OPEN', 'Open'],
  ['MINE', 'Assigned to me'],
  ['BREACHED', 'Late'],
  ['ALL', 'All'],
];

const STATUS_TONE: Record<string, string> = { NEW: 'info', IN_PROGRESS: 'info', WAITING: 'neutral', RESOLVED: 'good', CLOSED: 'neutral', CANCELLED: 'bad' };

function TicketStatus({ status }: { status: string }) {
  return <span className={`tag tone-${STATUS_TONE[status] ?? 'neutral'}`}>{label(TICKET_STATUSES, status)}</span>;
}
const PRIORITY_TONE: Record<string, string> = { CRITICAL: 'bad', HIGH: 'bad', NORMAL: 'info', LOW: 'neutral' };

function when(iso: string | null) {
  return iso ? new Date(iso).toLocaleString('en-KE', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Africa/Nairobi' }) : '';
}

/** "in 2 h 10 min" or "1 d 3 h late". */
function relative(iso: string) {
  const mins = Math.round((new Date(iso).getTime() - Date.now()) / 60000);
  const a = Math.abs(mins);
  const text = a >= 1440 ? `${Math.floor(a / 1440)} d ${Math.floor((a % 1440) / 60)} h` : a >= 60 ? `${Math.floor(a / 60)} h ${a % 60} min` : `${a} min`;
  return mins >= 0 ? `in ${text}` : `${text} late`;
}

/** The deadline a ticket is working to now, and whether it is missed. */
function Due({ t }: { t: Ticket }) {
  if (['RESOLVED', 'CLOSED', 'CANCELLED'].includes(t.status)) {
    return t.status === 'CANCELLED' ? null : t.resolveBreached ? <span className="tag tone-bad">resolved late</span> : <span className="tag tone-good">on time</span>;
  }
  if (t.status === 'WAITING') return <span className="muted">Clock paused</span>;
  if (!t.firstResponseAt) {
    return <span className={t.responseBreached ? 'negative' : ''}>Respond {relative(t.responseDueAt)}</span>;
  }
  return <span className={t.resolveBreached ? 'negative' : ''}>Resolve {relative(t.resolveDueAt)}</span>;
}

/** Customer faults and requests, timed against their contract's response and resolution targets. */
export function Tickets() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openId = route[2];
  const customers = useCustomers();
  const [view, setView] = useState('OPEN');
  const [customerId, setCustomerId] = useState('');
  const [priority, setPriority] = useState('');
  const [q, setQ] = useState('');
  const [adding, setAdding] = useState(false);
  const list = useLoad(
    () => api.get<Ticket[]>(`/api/v1/service/tickets${qs({ entityId: entity!.id, view, customerId, priority, q })}`),
    [entity!.id, view, customerId, priority, q],
  );
  const summary = useLoad(() => api.get<TicketSummary>(`/api/v1/service/tickets/summary?entityId=${entity!.id}`), [entity!.id, list.data]);
  const reload = () => list.reload();

  return (
    <>
      <PageHeader title={`Helpdesk · ${entity!.name}`}>
        <CustomerSelect customers={customers.data ?? []} value={customerId} onChange={setCustomerId} emptyLabel="All customers" />
        <select value={priority} onChange={(e) => setPriority(e.target.value)} aria-label="Priority">
          <option value="">All priorities</option>
          {PRIORITIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <input type="search" placeholder="Search number, subject, asset…" value={q} onChange={(e) => setQ(e.target.value)} />
        {can('service.manage') && !adding && <button onClick={() => setAdding(true)}>Log a ticket</button>}
      </PageHeader>
      {summary.data && (
        <div className="stat-row">
          <div><span>Open</span><strong>{summary.data.open}</strong></div>
          <div><span>Critical and high</span><strong>{summary.data.openByPriority.filter((p) => p.key === 'CRITICAL' || p.key === 'HIGH').reduce((s, p) => s + p.count, 0)}</strong></div>
          <div><span>Not assigned</span><strong>{summary.data.unassigned}</strong></div>
          <div><span>Late (response or resolution)</span><strong className={summary.data.late ? 'negative' : ''}>{summary.data.late}</strong></div>
          <div><span>Resolved on time, last 30 days</span><strong>{summary.data.resolvedOnTimePercent == null ? '–' : `${summary.data.resolvedOnTimePercent}% of ${summary.data.resolvedLast30Days}`}</strong></div>
        </div>
      )}
      <Tabs tabs={VIEWS} active={view} onSelect={setView} />
      {adding && <TicketForm onClose={() => setAdding(false)} onSaved={(d) => { setAdding(false); reload(); window.location.hash = `#/service/tickets/${d.ticket.id}`; }} />}
      {openId && <TicketView id={openId} onChanged={reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No tickets here.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Priority</th><th>Subject</th><th>Customer and asset</th><th>Logged</th><th>Assigned to</th><th>Target</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((t) => (
                <tr key={t.id} onClick={() => (window.location.hash = `#/service/tickets/${t.id}`)} className={t.id === openId ? 'selected' : ''}>
                  <td className="nowrap">{t.number}</td>
                  <td><span className={`tag tone-${PRIORITY_TONE[t.priority]}`}>{label(PRIORITIES, t.priority)}</span></td>
                  <td>{t.subject}<div className="inline-note">{label(TICKET_KINDS, t.kind)}{t.contractNumber ? ` · ${t.contractNumber}` : t.chargeable ? ' · chargeable' : ''}</div></td>
                  <td>{t.customerName}{t.assetName && <div className="inline-note">{t.assetNumber} · {t.assetName}</div>}</td>
                  <td className="nowrap">{when(t.openedAt)}</td>
                  <td>{t.assignedToName ?? <span className="muted">Nobody</span>}</td>
                  <td><Due t={t} /></td>
                  <td><TicketStatus status={t.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function useAssignees() {
  const { api, entity } = useSession();
  return useLoad(() => api.get<Assignee[]>(`/api/v1/service/tickets/assignees?entityId=${entity!.id}`), [entity!.id]);
}

function TicketView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<TicketDetail>(`/api/v1/service/tickets/${id}`), [id]);
  const assignees = useAssignees();
  const [editing, setEditing] = useState(false);
  const [f, setF] = useState({ note: '', hours: '', status: '', assignedTo: '' });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const close = () => (window.location.hash = '#/service/tickets');
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const t = d.data.ticket;
  const manage = can('service.manage');
  if (editing) {
    return <TicketForm ticket={t} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />;
  }
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await api.post(`/api/v1/service/tickets/${id}/updates`, {
        note: f.note || null, hours: f.hours || null, status: f.status || null, assignedTo: f.assignedTo || null,
      });
      setF({ note: '', hours: '', status: '', assignedTo: '' });
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const moves = TICKET_MOVES[t.status] ?? [];
  return (
    <Panel title={`${t.number} · ${t.subject}`} onClose={close}>
      <div className="detail-grid">
        <div><span>Status</span><TicketStatus status={t.status} /></div>
        <div><span>Priority</span><span className={`tag tone-${PRIORITY_TONE[t.priority]}`}>{label(PRIORITIES, t.priority)}</span></div>
        <div><span>Customer</span>{t.customerName}</div>
        {t.assetId && <div><span>Asset</span><a href={`#/service/assets/${t.assetId}`}>{t.assetNumber}</a> · {t.assetName}{t.assetSite ? `, ${t.assetSite}` : ''}</div>}
        <div><span>Contract</span>{t.contractId ? <a href={`#/service/contracts/${t.contractId}`}>{t.contractNumber}</a> : t.chargeable ? 'None (chargeable)' : 'None (under warranty)'}</div>
        <div><span>Type and channel</span>{label(TICKET_KINDS, t.kind)} by {label(TICKET_CHANNELS, t.channel).toLowerCase()}</div>
        {t.reportedBy && <div><span>Reported by</span>{t.reportedBy}{t.reporterContact ? `, ${t.reporterContact}` : ''}</div>}
        <div><span>Assigned to</span>{t.assignedToName ?? 'Nobody yet'}</div>
        <div><span>Logged</span>{when(t.openedAt)}</div>
        <div><span>Respond by ({t.responseHours} h, {t.coverage === 'ALWAYS' ? '24/7' : 'business hours'})</span>
          <span className={t.responseBreached ? 'negative' : ''}>{when(t.responseDueAt)}</span>
          {t.firstResponseAt && <div className="inline-note">Responded {when(t.firstResponseAt)}</div>}
        </div>
        <div><span>Resolve by ({t.resolveHours} h)</span>
          <span className={t.resolveBreached ? 'negative' : ''}>{when(t.resolveDueAt)}</span>
          {t.resolvedAt && <div className="inline-note">Resolved {when(t.resolvedAt)}</div>}
          {t.waitingSince && <div className="inline-note">Paused since {when(t.waitingSince)}</div>}
        </div>
        <div><span>Time spent</span>{Number(t.hoursSpent)} h</div>
      </div>
      {t.description && <p className="pre">{t.description}</p>}
      {t.resolution && <><h4 className="group-title">Resolution</h4><p className="pre">{t.resolution}</p></>}

      <h4 className="group-title">History</h4>
      {d.data.updates.length === 0 ? <p className="inline-note">No updates yet.</p> : (
        <ul className="history">
          {d.data.updates.map((u) => (
            <li key={u.id}>
              <div>
                <strong>{u.toStatus ? `${label(TICKET_STATUSES, u.fromStatus)} → ${label(TICKET_STATUSES, u.toStatus)}` : u.assignedToName ? 'Assigned' : 'Note'}</strong>
                {u.assignedToName && <> to {u.assignedToName}</>}
                {u.hours != null && <> · {Number(u.hours)} h worked</>}{' '}
                <span className="muted">{when(u.createdAt)}{u.createdByName ? ` · ${u.createdByName}` : ''}{u.fromField ? ' · from the field app' : ''}</span>
              </div>
              {u.note && <div className="history-note">{u.note}</div>}
            </li>
          ))}
        </ul>
      )}

      {manage && t.status !== 'CANCELLED' && (
        <form onSubmit={submit} className="grid-form">
          <label className="full">{f.status === 'RESOLVED' ? 'How it was resolved' : 'Note'}
            <textarea value={f.note} onChange={(e) => setF({ ...f, note: e.target.value })} rows={2} required={f.status === 'RESOLVED'} />
          </label>
          <label>Hours worked<input inputMode="decimal" value={f.hours} onChange={(e) => setF({ ...f, hours: e.target.value })} placeholder="e.g. 1.5" /></label>
          <label>Move to
            <select value={f.status} onChange={(e) => setF({ ...f, status: e.target.value })}>
              <option value="">Keep as {label(TICKET_STATUSES, t.status).toLowerCase()}</option>
              {moves.map((m) => <option key={m} value={m}>{m === 'IN_PROGRESS' && ['RESOLVED', 'CLOSED'].includes(t.status) ? 'Reopen' : label(TICKET_STATUSES, m)}</option>)}
            </select>
          </label>
          <label>Assign to
            <select value={f.assignedTo} onChange={(e) => setF({ ...f, assignedTo: e.target.value })}>
              <option value="">{t.assignedToName ? `Keep ${t.assignedToName}` : 'Nobody yet'}</option>
              {(assignees.data ?? []).filter((a) => a.id !== t.assignedTo).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
          <ErrorText error={error} />
          <div className="form-actions">
            <button type="button" className="secondary" onClick={() => setEditing(true)}>Edit ticket</button>
            <button type="submit" disabled={busy}>Save update</button>
          </div>
        </form>
      )}
      <Attachments recordType="TICKET" recordId={t.id} manage={manage} intro="Photos of the fault, screenshots, logs and job cards." />
    </Panel>
  );
}

function TicketForm({ ticket, onClose, onSaved }: { ticket?: Ticket; onClose: () => void; onSaved: (d: TicketDetail) => void }) {
  const { api, entity } = useSession();
  const customers = useCustomers();
  const assignees = useAssignees();
  const [f, setF] = useState({
    customerId: ticket?.customerId ?? '', assetId: ticket?.assetId ?? '', subject: ticket?.subject ?? '', description: ticket?.description ?? '',
    kind: ticket?.kind ?? 'FAULT', priority: ticket?.priority ?? 'NORMAL', channel: ticket?.channel ?? 'PHONE',
    reportedBy: ticket?.reportedBy ?? '', reporterContact: ticket?.reporterContact ?? '', assignedTo: ticket?.assignedTo ?? '',
  });
  const assets = useLoad(
    () => (f.customerId ? api.get<Asset[]>(`/api/v1/service/assets${qs({ entityId: entity!.id, customerId: f.customerId })}`) : undefined),
    [f.customerId],
  );
  const [error, setError] = useState<string | null>(null);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  const chosen = (assets.data ?? []).find((a) => a.id === f.assetId);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      ...f, entityId: ticket?.legalEntityId ?? entity!.id, assetId: f.assetId || null, assignedTo: f.assignedTo || null,
      contractId: null, openedAt: ticket?.openedAt ?? null,
    };
    try {
      const res = ticket ? await api.put<TicketDetail>(`/api/v1/service/tickets/${ticket.id}`, body) : await api.post<TicketDetail>('/api/v1/service/tickets', body);
      onSaved(res);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={ticket ? `Edit ${ticket.number}` : 'Log a ticket'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Customer
          <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id, assetId: '' })} emptyLabel="Choose customer…" required />
        </label>
        <label className="wide">Asset
          <select value={f.assetId} onChange={(e) => set({ assetId: e.target.value })} disabled={!f.customerId}>
            <option value="">No particular asset</option>
            {(assets.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name}{a.site ? ` (${a.site})` : ''}</option>)}
          </select>
        </label>
        {chosen && <p className="inline-note full">{chosen.contractNumbers ? `Covered by ${chosen.contractNumbers}: its response times apply.` : chosen.underWarranty ? 'Under warranty, no contract: default response times apply.' : 'No contract or warranty: default response times apply and the work is chargeable.'}</p>}
        <label className="full">Subject<input value={f.subject} onChange={(e) => set({ subject: e.target.value })} required placeholder="e.g. Weighbridge showing zero on lane 2" /></label>
        <label>Priority
          <select value={f.priority} onChange={(e) => set({ priority: e.target.value })}>
            {PRIORITIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Type
          <select value={f.kind} onChange={(e) => set({ kind: e.target.value })}>
            {TICKET_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Reported by
          <select value={f.channel} onChange={(e) => set({ channel: e.target.value })}>
            {TICKET_CHANNELS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Contact person<input value={f.reportedBy} onChange={(e) => set({ reportedBy: e.target.value })} /></label>
        <label>Phone or email<input value={f.reporterContact} onChange={(e) => set({ reporterContact: e.target.value })} /></label>
        {!ticket && (
          <label>Assign to
            <select value={f.assignedTo} onChange={(e) => set({ assignedTo: e.target.value })}>
              <option value="">Nobody yet</option>
              {(assignees.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
        )}
        <label className="full">What the customer reported<textarea value={f.description} onChange={(e) => set({ description: e.target.value })} rows={3} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">{ticket ? 'Save ticket' : 'Log ticket'}</button></div>
      </form>
    </Panel>
  );
}
