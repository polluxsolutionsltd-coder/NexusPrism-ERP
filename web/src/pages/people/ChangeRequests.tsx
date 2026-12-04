import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, PageHeader, StatusTag } from '../../components/ui';
import { EMPLOYMENT_TYPES, type ChangeRequest } from './types';
import { label } from '../projects/types';

const shown = (field: string, v: string | null) =>
  v == null ? 'blank' : field === 'employmentType' ? label(EMPLOYMENT_TYPES, v) : field === 'gender' ? v.charAt(0) + v.slice(1).toLowerCase() : v;

/** The changes asked for, old value struck through and new value beside it. */
export function ChangeList({ request }: { request: ChangeRequest }) {
  return (
    <ul className="change-list">
      {request.changes.map((c) => (
        <li key={c.field}>
          {c.label}: <del>{shown(c.field, c.from)}</del> → <ins>{shown(c.field, c.to)}</ins>
        </li>
      ))}
    </ul>
  );
}

/**
 * Changes to employee records asked for by people outside HR. HR approves or rejects them;
 * the person who asked sees the outcome and can withdraw a request still waiting.
 */
export function ChangeRequests({ staffId, onDecided }: { staffId?: string; onDecided?: () => void }) {
  const { api, entity, can, me } = useSession();
  const hr = can('hr.manage');
  const [status, setStatus] = useState(staffId ? '' : 'PENDING');
  const list = useLoad(
    () => api.get<ChangeRequest[]>(`/api/v1/hr/change-requests?entityId=${entity!.id}${status ? `&status=${status}` : ''}${staffId ? `&staffId=${staffId}` : ''}`),
    [entity!.id, status, staffId],
  );
  const [notes, setNotes] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);

  async function act(r: ChangeRequest, action: 'approve' | 'reject' | 'cancel') {
    setError(null);
    try {
      await api.post(`/api/v1/hr/change-requests/${r.id}/${action}`, action === 'cancel' ? undefined : { note: notes[r.id] ?? '' });
      list.reload();
      onDecided?.();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const rows = list.data ?? [];
  if (staffId && rows.length === 0) return null;
  return (
    <>
      {staffId ? <h4 className="group-title">Change requests</h4> : (
        <PageHeader title={`Employee change requests · ${entity!.name}`}>
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="PENDING">Waiting for HR</option><option value="">All</option>
            <option value="APPROVED">Approved</option><option value="REJECTED">Rejected</option><option value="CANCELLED">Withdrawn</option>
          </select>
        </PageHeader>
      )}
      {!staffId && (
        <p className="muted small">
          {hr
            ? 'People outside HR cannot change employee records directly. What they ask for is listed here; nothing changes until you approve it. Only the fields they changed are written.'
            : 'Changes you have asked HR to make to employee records. Nothing changes on the record until HR approves.'}
        </p>
      )}
      <ErrorText error={list.error ?? error} />
      {!list.data ? <Loading what="change requests" /> : rows.length === 0 ? <Empty>No change requests here.</Empty> : (
        <table>
          <thead><tr><th>Employee</th><th>Change</th><th>Why</th><th>Asked by</th><th>Status</th><th /></tr></thead>
          <tbody>
            {rows.map((r) => {
              const mine = r.requestedBy === me.user.id;
              return (
                <tr key={r.id}>
                  <td><a href={`#/people/employees/${r.staffId}`}>{r.staffCode} · {r.staffName}</a></td>
                  <td><ChangeList request={r} /></td>
                  <td>{r.reason}</td>
                  <td>{r.requestedByName ?? ''}<div className="inline-note">{new Date(r.requestedAt).toLocaleString()}</div></td>
                  <td>
                    <StatusTag status={r.status === 'PENDING' ? 'PENDING' : r.status} />
                    {r.decidedByName && <div className="inline-note">by {r.decidedByName}{r.decisionNote ? `: ${r.decisionNote}` : ''}</div>}
                  </td>
                  <td>
                    {r.status === 'PENDING' && hr && !mine && (
                      <div className="stack">
                        <input placeholder="Note (needed to reject)" value={notes[r.id] ?? ''} onChange={(e) => setNotes({ ...notes, [r.id]: e.target.value })} />
                        <div className="form-actions">
                          <button type="button" className="secondary" onClick={() => act(r, 'reject')}>Reject</button>
                          <button type="button" onClick={() => act(r, 'approve')}>Approve</button>
                        </div>
                      </div>
                    )}
                    {r.status === 'PENDING' && mine && (
                      <>
                        {hr && <div className="inline-note">Another HR person must approve your own request.</div>}
                        <button type="button" className="link" onClick={() => act(r, 'cancel')}>Withdraw</button>
                      </>
                    )}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </>
  );
}
