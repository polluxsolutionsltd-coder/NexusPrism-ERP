import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { qs } from '../../api';
import { today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, Tabs } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import {
  MAINTENANCE_KINDS, VISIT_RESULTS, label,
  type Asset, type Assignee, type MaintenancePlan, type MaintenanceSummary, type Visit,
} from './types';

const VIEWS: [string, string][] = [
  ['visits', 'Booked visits'],
  ['due', 'Due in 30 days'],
  ['plans', 'All plans'],
  ['done', 'Done'],
];

const RESULT_TONE: Record<string, string> = { PASS: 'good', ADJUSTED: 'info', FAIL: 'bad' };

/** Preventive maintenance, calibration and Weights and Measures verification. */
export function Maintenance() {
  const { api, entity, can } = useSession();
  const [view, setView] = useState('visits');
  const [kind, setKind] = useState('');
  const [adding, setAdding] = useState<'plan' | 'visit' | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [version, setVersion] = useState(0);
  const summary = useLoad(() => api.get<MaintenanceSummary>(`/api/v1/service/maintenance/summary?entityId=${entity!.id}`), [entity!.id, version]);
  const plans = useLoad(
    () => (view === 'due' || view === 'plans'
      ? api.get<MaintenancePlan[]>(`/api/v1/service/maintenance/plans${qs({ entityId: entity!.id, kind, withinDays: view === 'due' ? 30 : null, includeInactive: view === 'plans' ? 'true' : null })}`)
      : undefined),
    [entity!.id, view, kind, version],
  );
  const visits = useLoad(
    () => (view === 'visits' || view === 'done'
      ? api.get<Visit[]>(`/api/v1/service/maintenance/visits${qs({ entityId: entity!.id, status: view === 'visits' ? 'SCHEDULED' : 'DONE' })}`)
      : undefined),
    [entity!.id, view, version],
  );
  const reload = () => setVersion((v) => v + 1);
  const manage = can('service.manage');
  const s = summary.data;

  async function bookDue() {
    setError(null);
    setNotice(null);
    try {
      const booked = await api.post<Visit[]>('/api/v1/service/maintenance/schedule-due', { entityId: entity!.id, withinDays: 30 });
      setNotice(booked.length === 0 ? 'Every plan due in the next 30 days already has a visit booked.' : `${booked.length} visits booked: ${booked.map((v) => v.number).join(', ')}.`);
      reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const shownVisits = (visits.data ?? []).filter((v) => !kind || v.kind === kind);
  return (
    <>
      <PageHeader title={`Maintenance and calibration · ${entity!.name}`}>
        <select value={kind} onChange={(e) => setKind(e.target.value)} aria-label="Kind">
          <option value="">All kinds</option>
          {MAINTENANCE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        {manage && <button className="secondary" onClick={bookDue}>Book visits for plans due</button>}
        {manage && <button className="secondary" onClick={() => setAdding('visit')}>One-off visit</button>}
        {manage && <button onClick={() => setAdding('plan')}>New plan</button>}
      </PageHeader>
      {s && (
        <div className="stat-row">
          {s.overdueByKind.map((c) => (
            <div key={c.key}><span>Overdue {label(MAINTENANCE_KINDS, c.key).toLowerCase()}</span><strong className={c.count ? 'negative' : ''}>{c.count}</strong></div>
          ))}
          <div><span>Due in the next 30 days</span><strong>{s.dueNext30Days}</strong></div>
          <div><span>Visits booked (late)</span><strong>{s.visitsScheduled} {s.visitsOverdue > 0 && <span className="negative">({s.visitsOverdue})</span>}</strong></div>
          <div><span>Failed in the last 90 days</span><strong className={s.failedLast90Days ? 'negative' : ''}>{s.failedLast90Days}</strong></div>
        </div>
      )}
      {notice && <p className="success">{notice}</p>}
      <ErrorText error={error} />
      {adding === 'plan' && <PlanForm onClose={() => setAdding(null)} onSaved={() => { setAdding(null); reload(); }} />}
      {adding === 'visit' && <VisitForm onClose={() => setAdding(null)} onSaved={() => { setAdding(null); setView('visits'); reload(); }} />}
      <Tabs tabs={VIEWS} active={view} onSelect={(v) => { setView(v); setOpen(null); }} />

      {(view === 'due' || view === 'plans') && (
        <>
          <ErrorText error={plans.error} />
          {!plans.data ? <Loading /> : plans.data.length === 0 ? <Empty>{view === 'due' ? 'Nothing due in the next 30 days.' : 'No plans yet. Add one, or open a service contract and choose "Plan maintenance visits".'}</Empty> : (
            <div className="scroll-x">
              <table>
                <thead><tr><th>Asset</th><th>Customer and site</th><th>What</th><th>Every</th><th>Last done</th><th>Next due</th><th>Booked</th><th /></tr></thead>
                <tbody>
                  {plans.data.map((p) => (
                    <tr key={p.id} className={p.isActive ? '' : 'muted'}>
                      <td><a href={`#/service/assets/${p.assetId}`}>{p.assetNumber}</a> · {p.assetName}</td>
                      <td>{p.customerName}{p.site && <div className="inline-note">{p.site}</div>}</td>
                      <td>{p.title}<div className="inline-note">{label(MAINTENANCE_KINDS, p.kind)}{p.contractNumber ? ` · ${p.contractNumber}` : ''}</div></td>
                      <td className="nowrap">{p.intervalMonths} months</td>
                      <td className="nowrap">{p.lastDone ?? ''}</td>
                      <td className="nowrap">{p.nextDue} {p.overdue && <span className="tag tone-bad">overdue</span>}{!p.isActive && <span className="tag tone-neutral">off</span>}</td>
                      <td className="nowrap">{p.openVisitNumber ? `${p.openVisitNumber}, ${p.openVisitDate}` : ''}</td>
                      <td className="nowrap">
                        {manage && p.isActive && !p.openVisitId && (
                          <button className="link" onClick={async () => {
                            setError(null);
                            try { await api.post(`/api/v1/service/maintenance/plans/${p.id}/schedule`, {}); reload(); } catch (err) { setError((err as Error).message); }
                          }}>Book visit</button>
                        )}
                        {manage && <button className="link" onClick={() => setOpen(open === p.id ? null : p.id)}>Edit</button>}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {open && plans.data?.find((p) => p.id === open) && (
            <PlanForm plan={plans.data.find((p) => p.id === open)} onClose={() => setOpen(null)} onSaved={() => { setOpen(null); reload(); }} />
          )}
        </>
      )}

      {(view === 'visits' || view === 'done') && (
        <>
          <ErrorText error={visits.error} />
          {open && <VisitView id={open} onClose={() => setOpen(null)} onChanged={reload} />}
          {!visits.data ? <Loading /> : shownVisits.length === 0 ? <Empty>{view === 'visits' ? 'No visits booked.' : 'No visits done yet.'}</Empty> : (
            <div className="scroll-x">
              <table className="clickable">
                <thead><tr><th>Visit</th><th>{view === 'visits' ? 'Booked for' : 'Done'}</th><th>Asset</th><th>Customer and site</th><th>What</th><th>Engineer</th>{view === 'done' && <th>Result</th>}</tr></thead>
                <tbody>
                  {shownVisits.map((v) => (
                    <tr key={v.id} onClick={() => setOpen(v.id)} className={v.id === open ? 'selected' : ''}>
                      <td className="nowrap">{v.number}</td>
                      <td className="nowrap">{v.doneOn ?? v.scheduledFor} {v.overdue && <span className="tag tone-bad">late</span>}</td>
                      <td>{v.assetNumber} · {v.assetName}</td>
                      <td>{v.customerName}{v.site && <div className="inline-note">{v.site}{v.location ? ` · ${v.location}` : ''}</div>}</td>
                      <td>{v.title}<div className="inline-note">{label(MAINTENANCE_KINDS, v.kind)}</div></td>
                      <td>{v.assignedToName ?? <span className="muted">Nobody</span>}</td>
                      {view === 'done' && <td><span className={`tag tone-${RESULT_TONE[v.result ?? ''] ?? 'neutral'}`}>{label(VISIT_RESULTS, v.result)}</span>{v.certificateRef && <div className="inline-note">{v.certificateRef}</div>}</td>}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </>
  );
}

function useAssignees() {
  const { api, entity } = useSession();
  return useLoad(() => api.get<Assignee[]>(`/api/v1/service/tickets/assignees?entityId=${entity!.id}`), [entity!.id]);
}

function useAssets() {
  const { api, entity } = useSession();
  return useLoad(() => api.get<Asset[]>(`/api/v1/service/assets?entityId=${entity!.id}&status=ACTIVE`), [entity!.id]);
}

function VisitView({ id, onClose, onChanged }: { id: string; onClose: () => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const v = useLoad(() => api.get<Visit>(`/api/v1/service/maintenance/visits/${id}`), [id]);
  const assignees = useAssignees();
  const [f, setF] = useState({ doneOn: today(), result: 'PASS', findings: '', certificateRef: '', hours: '', checklist: '' });
  const [edit, setEdit] = useState<{ scheduledFor: string; assignedTo: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  if (v.error) return <ErrorText error={v.error} />;
  if (!v.data) return <Loading />;
  const d = v.data;
  const manage = can('service.manage') && d.status === 'SCHEDULED';
  async function run(fn: () => Promise<unknown>) {
    setError(null);
    try { await fn(); v.reload(); onChanged(); } catch (err) { setError((err as Error).message); }
  }
  return (
    <Panel title={`${d.number} · ${d.title}`} onClose={onClose}>
      <div className="detail-grid">
        <div><span>Asset</span><a href={`#/service/assets/${d.assetId}`}>{d.assetNumber}</a> · {d.assetName}</div>
        <div><span>Customer</span>{d.customerName}</div>
        {d.site && <div><span>Site</span>{d.site}{d.location ? ` · ${d.location}` : ''}</div>}
        <div><span>Kind</span>{label(MAINTENANCE_KINDS, d.kind)}</div>
        {d.contractNumber && <div><span>Contract</span><a href={`#/service/contracts/${d.contractId}`}>{d.contractNumber}</a></div>}
        <div><span>Booked for</span>{d.scheduledFor}</div>
        <div><span>Engineer</span>{d.assignedToName ?? 'Nobody yet'}</div>
        {d.doneOn && <div><span>Done</span>{d.doneOn}{d.completedByName ? ` · recorded by ${d.completedByName}` : ''}</div>}
        {d.result && <div><span>Result</span><span className={`tag tone-${RESULT_TONE[d.result]}`}>{label(VISIT_RESULTS, d.result)}</span></div>}
        {d.certificateRef && <div><span>Certificate or sticker</span>{d.certificateRef}</div>}
        {d.hours != null && <div><span>Hours</span>{Number(d.hours)}</div>}
      </div>
      {d.checklist && !manage && <><h4 className="group-title">Checklist</h4><p className="pre">{d.checklist}</p></>}
      {d.findings && <><h4 className="group-title">Findings</h4><p className="pre">{d.findings}</p></>}
      {d.result === 'FAIL' && <p className="inline-note">Follow up by logging a ticket on the Helpdesk tab, or a return if a unit has to go back.</p>}
      <ErrorText error={error} />
      {manage && edit && (
        <form className="grid-form" onSubmit={(e) => { e.preventDefault(); run(async () => { await api.put(`/api/v1/service/maintenance/visits/${id}`, { entityId: d.legalEntityId, assetId: d.assetId, kind: d.kind, title: d.title, checklist: d.checklist, scheduledFor: edit.scheduledFor, assignedTo: edit.assignedTo || null }); setEdit(null); }); }}>
          <label>Booked for<input type="date" value={edit.scheduledFor} onChange={(e) => setEdit({ ...edit, scheduledFor: e.target.value })} required /></label>
          <label>Engineer
            <select value={edit.assignedTo} onChange={(e) => setEdit({ ...edit, assignedTo: e.target.value })}>
              <option value="">Nobody yet</option>
              {(assignees.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
          <div className="form-actions"><button type="button" className="secondary" onClick={() => setEdit(null)}>Back</button><button type="submit">Save</button></div>
        </form>
      )}
      {manage && !edit && (
        <form className="grid-form" onSubmit={(e: FormEvent) => { e.preventDefault(); run(() => api.post(`/api/v1/service/maintenance/visits/${id}/complete`, { ...f, hours: f.hours || null, checklist: f.checklist || null })); }}>
          <h4 className="group-title full">Record the work</h4>
          {d.checklist && <label className="full">Checklist (note results against each item)<textarea rows={4} value={f.checklist || d.checklist} onChange={(e) => setF({ ...f, checklist: e.target.value })} /></label>}
          <label>Done on<input type="date" value={f.doneOn} onChange={(e) => setF({ ...f, doneOn: e.target.value })} required /></label>
          <label>Result
            <select value={f.result} onChange={(e) => setF({ ...f, result: e.target.value })}>
              {VISIT_RESULTS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
          {d.kind !== 'PREVENTIVE' && <label>Certificate or sticker number<input value={f.certificateRef} onChange={(e) => setF({ ...f, certificateRef: e.target.value })} required={f.result !== 'FAIL'} /></label>}
          <label>Hours<input inputMode="decimal" value={f.hours} onChange={(e) => setF({ ...f, hours: e.target.value })} /></label>
          <label className="full">Findings<textarea rows={2} value={f.findings} onChange={(e) => setF({ ...f, findings: e.target.value })} /></label>
          <div className="form-actions">
            <button type="button" className="secondary" onClick={() => confirm(`Cancel ${d.number}?`) && run(() => api.post(`/api/v1/service/maintenance/visits/${id}/cancel`, {}))}>Cancel visit</button>
            <button type="button" className="secondary" onClick={() => setEdit({ scheduledFor: d.scheduledFor, assignedTo: d.assignedTo ?? '' })}>Rebook or assign</button>
            <button type="submit">Mark done</button>
          </div>
        </form>
      )}
      <Attachments recordType="MAINTENANCE_VISIT" recordId={d.id} manage={can('service.manage')} intro="Signed job card, calibration certificate, photos." />
    </Panel>
  );
}

function PlanForm({ plan, onClose, onSaved }: { plan?: MaintenancePlan; onClose: () => void; onSaved: () => void }) {
  const { api, entity } = useSession();
  const assets = useAssets();
  const [f, setF] = useState({
    assetId: plan?.assetId ?? '', kind: plan?.kind ?? 'PREVENTIVE', title: plan?.title ?? '', intervalMonths: String(plan?.intervalMonths ?? 12),
    nextDue: plan?.nextDue ?? today(), checklist: plan?.checklist ?? '', isActive: plan?.isActive ?? true,
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, entityId: plan?.legalEntityId ?? entity!.id, contractId: plan?.contractId ?? null, intervalMonths: Number(f.intervalMonths) };
    try {
      if (plan) await api.put(`/api/v1/service/maintenance/plans/${plan.id}`, body);
      else await api.post('/api/v1/service/maintenance/plans', body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={plan ? `Edit plan for ${plan.assetNumber}` : 'New maintenance plan'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Asset
          <select value={f.assetId} onChange={(e) => setF({ ...f, assetId: e.target.value })} required disabled={!!plan}>
            <option value="">Choose asset…</option>
            {plan && <option value={plan.assetId}>{plan.assetNumber} · {plan.assetName}</option>}
            {(assets.data ?? []).filter((a) => a.id !== plan?.assetId).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name} ({a.customerName})</option>)}
          </select>
        </label>
        <label>Kind
          <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
            {MAINTENANCE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label className="wide">Title<input value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} required placeholder="e.g. Annual W&M verification" /></label>
        <label>Every (months)<input inputMode="numeric" value={f.intervalMonths} onChange={(e) => setF({ ...f, intervalMonths: e.target.value.replace(/\D/g, '') })} required /></label>
        <label>Next due<input type="date" value={f.nextDue} onChange={(e) => setF({ ...f, nextDue: e.target.value })} required /></label>
        {plan && <label className="check"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} />Active</label>}
        <label className="full">Checklist, one item per line<textarea rows={3} value={f.checklist} onChange={(e) => setF({ ...f, checklist: e.target.value })} placeholder={'Clean and inspect\nCheck battery voltage\nTest transfer to bypass'} /></label>
        <ErrorText error={error} />
        <div className="form-actions">
          {plan && <button type="button" className="secondary" onClick={async () => { if (!confirm('Delete this plan?')) return; try { await api.del(`/api/v1/service/maintenance/plans/${plan.id}`); onSaved(); } catch (err) { setError((err as Error).message); } }}>Delete</button>}
          <button type="submit">Save plan</button>
        </div>
      </form>
    </Panel>
  );
}

function VisitForm({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }) {
  const { api, entity } = useSession();
  const assets = useAssets();
  const assignees = useAssignees();
  const [f, setF] = useState({ assetId: '', kind: 'PREVENTIVE', title: '', scheduledFor: today(), assignedTo: '', checklist: '' });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/service/maintenance/visits', { ...f, entityId: entity!.id, assignedTo: f.assignedTo || null });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title="One-off visit" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Asset
          <select value={f.assetId} onChange={(e) => setF({ ...f, assetId: e.target.value })} required>
            <option value="">Choose asset…</option>
            {(assets.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name} ({a.customerName})</option>)}
          </select>
        </label>
        <label>Kind
          <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
            {MAINTENANCE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label className="wide">Title<input value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} required /></label>
        <label>Booked for<input type="date" value={f.scheduledFor} onChange={(e) => setF({ ...f, scheduledFor: e.target.value })} required /></label>
        <label>Engineer
          <select value={f.assignedTo} onChange={(e) => setF({ ...f, assignedTo: e.target.value })}>
            <option value="">Nobody yet</option>
            {(assignees.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
          </select>
        </label>
        <label className="full">Checklist<textarea rows={2} value={f.checklist} onChange={(e) => setF({ ...f, checklist: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Book visit</button></div>
      </form>
    </Panel>
  );
}
