import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { qs } from '../../api';
import { addDays, money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { qty } from '../inventory/types';
import type { BoqLine, Sprint, Staff, TimeEntry } from './deliveryTypes';
import type { Project } from './types';

/** Hours on projects: recording, and approval by a project manager. */
export function Timesheets({ projectId }: { projectId?: string }) {
  const { api, entity, can } = useSession();
  const me = useLoad(() => api.get<{ staff: Staff | null; canRecordForOthers: boolean }>(`/api/v1/projects/timesheets/me?entityId=${entity!.id}`), [entity!.id]);
  const staff = useLoad(() => (can('projects.read') ? api.get<Staff[]>(`/api/v1/projects/staff?entityId=${entity!.id}`) : undefined), [entity!.id]);
  const [status, setStatus] = useState(projectId ? '' : 'SUBMITTED');
  const [staffId, setStaffId] = useState('');
  const [from, setFrom] = useState(projectId ? '' : addDays(today(), -30));
  const list = useLoad(
    () => api.get<TimeEntry[]>(`/api/v1/projects/timesheets${qs({ entityId: entity!.id, projectId, status, staffId, from })}`),
    [entity!.id, projectId, status, staffId, from],
  );
  const [recording, setRecording] = useState(false);
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [error, setError] = useState<string | null>(null);
  const approver = can('projects.approve');
  const canRecord = (can('timesheets.record') && !!me.data?.staff) || can('projects.manage');

  async function decide(path: 'approve' | 'reject') {
    setError(null);
    const note = path === 'reject' ? prompt('Why are these hours rejected?') : null;
    if (path === 'reject' && !note) return;
    try {
      await api.post(`/api/v1/projects/timesheets/${path}`, { ids: [...picked], note });
      setPicked(new Set());
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function remove(id: string) {
    setError(null);
    try {
      await api.del(`/api/v1/projects/timesheets/${id}`);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const rows = list.data ?? [];
  const pending = rows.filter((r) => r.status === 'SUBMITTED');
  const toggle = (id: string) => {
    const next = new Set(picked);
    if (next.has(id)) next.delete(id); else next.add(id);
    setPicked(next);
  };
  const totalHours = rows.filter((r) => r.status !== 'REJECTED').reduce((s, r) => s + Number(r.hours), 0);
  const totalCost = rows.filter((r) => r.status !== 'REJECTED').reduce((s, r) => s + Number(r.cost), 0);

  const controls = (
    <>
      <select value={status} onChange={(e) => { setStatus(e.target.value); setPicked(new Set()); }} aria-label="Status">
        <option value="">All hours</option>
        <option value="SUBMITTED">Awaiting approval</option>
        <option value="APPROVED">Approved</option>
        <option value="REJECTED">Rejected</option>
      </select>
      {staff.data && (
        <select value={staffId} onChange={(e) => setStaffId(e.target.value)} aria-label="Person">
          <option value="">Everyone</option>
          {staff.data.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </select>
      )}
      <label className="inline">From <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
      {canRecord && !recording && <button onClick={() => setRecording(true)}>Record hours</button>}
    </>
  );

  return (
    <>
      {projectId ? <div className="doc-toolbar"><div className="actions">{controls}</div></div> : <PageHeader title={`Timesheets · ${entity!.name}`}>{controls}</PageHeader>}
      {me.data && !me.data.staff && can('timesheets.record') && !can('projects.manage') && (
        <p className="inline-note">Your sign-in is not on the staff list for {entity!.name}, so you cannot record hours here yet.</p>
      )}
      {recording && (
        <RecordForm projectId={projectId} me={me.data?.staff ?? null} staff={me.data?.canRecordForOthers ? (staff.data ?? []).filter((s) => s.isActive) : []}
          onClose={() => setRecording(false)} onSaved={() => { setRecording(false); list.reload(); }} />
      )}
      <ErrorText error={error ?? list.error} />
      {!list.data ? <Loading /> : rows.length === 0 ? <Empty>No hours here.</Empty> : (
        <>
          <div className="scroll-x">
            <table>
              <thead>
                <tr>
                  {approver && <th><input type="checkbox" aria-label="Select all" checked={pending.length > 0 && pending.every((r) => picked.has(r.id))}
                    onChange={(e) => setPicked(new Set(e.target.checked ? pending.map((r) => r.id) : []))} /></th>}
                  <th>Date</th><th>Person</th>{!projectId && <th>Project</th>}<th>Work</th><th className="num">Hours</th><th className="num">Cost</th><th>Status</th><th />
                </tr>
              </thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.id}>
                    {approver && <td>{r.status === 'SUBMITTED' && <input type="checkbox" checked={picked.has(r.id)} onChange={() => toggle(r.id)} aria-label="Select" />}</td>}
                    <td>{r.workDate}</td><td>{r.staffName}</td>
                    {!projectId && <td><a href={`#/projects/projects/${r.projectId}/timesheets`}>{r.projectNumber}</a> · {r.projectName}</td>}
                    <td>{r.sprintName && <span className="tag tone-info">{r.sprintName}</span>}{r.boqDescription && <span className="muted">{r.boqDescription}: </span>}{r.description ?? ''}{!r.billable && <span className="tag tone-neutral">not billable</span>}
                      {r.status === 'REJECTED' && r.decisionNote && <div className="inline-note">{r.decisionNote}</div>}</td>
                    <td className="num">{qty(r.hours)}</td><td className="num">{money(r.cost)}</td>
                    <td><StatusTag status={r.status} />{r.invoiced && <span className="tag tone-good">invoiced</span>}</td>
                    <td>{r.status !== 'APPROVED' && (can('projects.manage') || r.staffId === me.data?.staff?.id) && (
                      <button type="button" className="link" onClick={() => confirm('Remove these hours?') && remove(r.id)}>Remove</button>
                    )}</td>
                  </tr>
                ))}
              </tbody>
              <tfoot><tr>{approver && <th />}<th colSpan={projectId ? 3 : 4}>Total (not counting rejected)</th><th className="num">{qty(totalHours)}</th><th className="num">{money(totalCost)}</th><th colSpan={2} /></tr></tfoot>
            </table>
          </div>
          {approver && pending.length > 0 && (
            <div className="form-actions">
              <button className="secondary" disabled={!picked.size} onClick={() => decide('reject')}>Reject selected</button>
              <button disabled={!picked.size} onClick={() => decide('approve')}>Approve {picked.size || ''} selected</button>
            </div>
          )}
        </>
      )}
    </>
  );
}

interface Row { key: number; workDate: string; projectId: string; boqLineId: string; sprintId: string; hours: string; description: string; billable: boolean }

function RecordForm({ projectId, me, staff, onClose, onSaved }: {
  projectId?: string; me: Staff | null; staff: Staff[]; onClose: () => void; onSaved: () => void;
}) {
  const { api, entity } = useSession();
  const [staffId, setStaffId] = useState(me?.id ?? '');
  const blank = (d = today()): Row => ({ key: Math.random(), workDate: d, projectId: projectId ?? '', boqLineId: '', sprintId: '', hours: '', description: '', billable: true });
  const [rows, setRows] = useState<Row[]>([blank()]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const projects = useLoad(() => api.get<Project[]>(`/api/v1/projects${qs({ entityId: entity!.id, status: 'ACTIVE' })}`), [entity!.id]);
  const boq = useLoad(() => (projectId ? api.get<BoqLine[]>(`/api/v1/projects/${projectId}/boq`) : undefined), [projectId]);
  const labourLines = (boq.data ?? []).filter((b) => b.kind === 'LABOUR');
  const sprints = useLoad(() => (projectId ? api.get<Sprint[]>(`/api/v1/projects/${projectId}/sprints`) : undefined), [projectId]);
  const openSprints = (sprints.data ?? []).filter((s) => s.status !== 'COMPLETED');
  const set = (key: number, patch: Partial<Row>) => setRows(rows.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const forOthers = staff.length > 0;

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await api.post('/api/v1/projects/timesheets', {
        entityId: entity!.id, staffId: staffId || null,
        entries: rows.filter((r) => r.hours).map((r) => ({
          projectId: r.projectId, boqLineId: r.boqLineId ? Number(r.boqLineId) : null, sprintId: r.sprintId || null, workDate: r.workDate,
          hours: r.hours, description: r.description || null, billable: r.billable,
        })),
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title="Record hours" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        {forOthers ? (
          <label className="wide">Person
            <select value={staffId} onChange={(e) => setStaffId(e.target.value)} required>
              <option value="">Choose…</option>
              {staff.map((s) => <option key={s.id} value={s.id}>{s.name}{s.jobTitle ? ` · ${s.jobTitle}` : ''}</option>)}
            </select>
          </label>
        ) : <p className="inline-note full">Recording as {me?.name}.</p>}
        <div className="full">
          <table className="lines">
            <thead><tr><th>Date</th>{!projectId && <th>Project</th>}{labourLines.length > 0 && <th>BOQ line</th>}{openSprints.length > 0 && <th>Sprint</th>}<th>What was done</th><th className="num">Hours</th><th>Billable</th><th /></tr></thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.key}>
                  <td style={{ width: '10rem' }}><input type="date" value={r.workDate} onChange={(e) => set(r.key, { workDate: e.target.value })} required /></td>
                  {!projectId && (
                    <td>
                      <select value={r.projectId} onChange={(e) => set(r.key, { projectId: e.target.value })} required>
                        <option value="">Choose project…</option>
                        {(projects.data ?? []).map((p) => <option key={p.id} value={p.id}>{p.number} · {p.name}</option>)}
                      </select>
                    </td>
                  )}
                  {labourLines.length > 0 && (
                    <td>
                      <select value={r.boqLineId} onChange={(e) => set(r.key, { boqLineId: e.target.value })}>
                        <option value="">None</option>
                        {labourLines.map((b) => <option key={b.id} value={b.id}>{b.lineNo}. {b.description}</option>)}
                      </select>
                    </td>
                  )}
                  {openSprints.length > 0 && (
                    <td>
                      <select value={r.sprintId} onChange={(e) => set(r.key, { sprintId: e.target.value })}>
                        <option value="">None</option>
                        {openSprints.map((sp) => <option key={sp.id} value={sp.id}>{sp.name}</option>)}
                      </select>
                    </td>
                  )}
                  <td><input value={r.description} onChange={(e) => set(r.key, { description: e.target.value })} placeholder="e.g. Terminated 48 points, floor 2" /></td>
                  <td className="num" style={{ width: '6rem' }}><input value={r.hours} inputMode="decimal" onChange={(e) => set(r.key, { hours: e.target.value })} required /></td>
                  <td><input type="checkbox" checked={r.billable} onChange={(e) => set(r.key, { billable: e.target.checked })} aria-label="Billable" /></td>
                  <td><button type="button" className="link" onClick={() => setRows(rows.filter((x) => x.key !== r.key))}>Remove</button></td>
                </tr>
              ))}
            </tbody>
          </table>
          <button type="button" className="secondary" onClick={() => {
            const last = rows[rows.length - 1];
            setRows([...rows, { ...blank(last ? addDays(last.workDate, 1) : today()), projectId: last?.projectId ?? projectId ?? '', sprintId: last?.sprintId ?? '' }]);
          }}>Add a day</button>
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : 'Submit hours'}</button></div>
      </form>
    </Panel>
  );
}
