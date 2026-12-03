import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { addDays, money, today } from '../../format';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { qty } from '../inventory/types';
import type { Sprint } from './deliveryTypes';

const STATUSES: [string, string][] = [['PLANNED', 'Planned'], ['ACTIVE', 'Active'], ['COMPLETED', 'Completed']];

/** Sprints on a software project, with the hours booked to each. */
export function Sprints({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const list = useLoad(() => api.get<Sprint[]>(`/api/v1/projects/${projectId}/sprints`), [projectId]);
  const [editing, setEditing] = useState<Sprint | 'new' | null>(null);
  const manage = can('projects.manage');
  if (list.error) return <ErrorText error={list.error} />;
  if (!list.data) return <Loading />;
  const sprints = list.data;
  const last = sprints[sprints.length - 1];
  const done = sprints.filter((s) => s.status === 'COMPLETED' && s.completedPoints != null);
  const velocity = done.length ? Math.round(done.reduce((s, x) => s + Number(x.completedPoints), 0) / done.length) : null;

  return (
    <>
      <div className="doc-toolbar">{manage && !editing && <button onClick={() => setEditing('new')}>New sprint</button>}</div>
      {editing && (
        <SprintForm projectId={projectId} sprint={editing === 'new' ? undefined : editing} after={last}
          onClose={() => setEditing(null)} onSaved={() => { setEditing(null); list.reload(); }} />
      )}
      {sprints.length > 0 && (
        <div className="stat-row">
          <div><span>Sprints</span><strong>{sprints.length}</strong></div>
          {velocity != null && <div><span>Average velocity</span><strong>{velocity} points</strong></div>}
          <div><span>Hours booked</span><strong>{qty(sprints.reduce((s, x) => s + Number(x.hours), 0))}</strong></div>
          <div><span>Approved labour cost</span><strong>{money(sprints.reduce((s, x) => s + Number(x.cost), 0))}</strong></div>
        </div>
      )}
      {sprints.length === 0 ? <Empty>No sprints yet. Software projects can run in sprints and book hours to each.</Empty> : (
        <div className="scroll-x">
          <table className={manage ? 'clickable' : ''}>
            <thead><tr><th>#</th><th>Sprint</th><th>Dates</th><th>Status</th><th className="num">Points</th><th className="num">Hours</th><th className="num">Billable</th><th className="num">Cost</th></tr></thead>
            <tbody>
              {sprints.map((s) => (
                <tr key={s.id} onClick={() => manage && setEditing(s)}>
                  <td>{s.number}</td>
                  <td>{s.name}{s.goal && <div className="inline-note">{s.goal}</div>}{s.reviewNotes && <div className="inline-note">Review: {s.reviewNotes}</div>}</td>
                  <td>{s.startDate} to {s.endDate}</td><td><StatusTag status={s.status} /></td>
                  <td className="num">{s.completedPoints ?? '–'} / {s.plannedPoints ?? '–'}</td>
                  <td className="num">{qty(s.hours)}</td><td className="num">{qty(s.billableHours)}</td><td className="num">{money(s.cost)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function SprintForm({ projectId, sprint, after, onClose, onSaved }: { projectId: string; sprint?: Sprint; after?: Sprint; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const start = sprint?.startDate ?? (after ? addDays(after.endDate, 1) : today());
  const [f, setF] = useState({
    name: sprint?.name ?? `Sprint ${(after?.number ?? 0) + 1}`, goal: sprint?.goal ?? '', startDate: start,
    endDate: sprint?.endDate ?? addDays(start, 13), status: sprint?.status ?? 'PLANNED',
    plannedPoints: sprint?.plannedPoints == null ? '' : String(sprint.plannedPoints),
    completedPoints: sprint?.completedPoints == null ? '' : String(sprint.completedPoints), reviewNotes: sprint?.reviewNotes ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      ...f, plannedPoints: f.plannedPoints === '' ? null : Number(f.plannedPoints),
      completedPoints: f.completedPoints === '' ? null : Number(f.completedPoints),
    };
    try {
      if (sprint) await api.put(`/api/v1/projects/${projectId}/sprints/${sprint.id}`, body);
      else await api.post(`/api/v1/projects/${projectId}/sprints`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={sprint ? `Sprint ${sprint.number}` : 'New sprint'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></label>
        <label className="wide">Goal<input value={f.goal} onChange={(e) => setF({ ...f, goal: e.target.value })} placeholder="e.g. Customers can pay by M-PESA" /></label>
        <label>Starts<input type="date" value={f.startDate} onChange={(e) => setF({ ...f, startDate: e.target.value })} required /></label>
        <label>Ends<input type="date" value={f.endDate} onChange={(e) => setF({ ...f, endDate: e.target.value })} required /></label>
        <label>Status
          <select value={f.status} onChange={(e) => setF({ ...f, status: e.target.value })}>
            {STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Points planned<input type="number" min={0} value={f.plannedPoints} onChange={(e) => setF({ ...f, plannedPoints: e.target.value })} /></label>
        <label>Points completed<input type="number" min={0} value={f.completedPoints} onChange={(e) => setF({ ...f, completedPoints: e.target.value })} /></label>
        <label className="full">Review notes<input value={f.reviewNotes} onChange={(e) => setF({ ...f, reviewNotes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save sprint</button></div>
      </form>
    </Panel>
  );
}
