import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, PageHeader, StatusTag } from '../../components/ui';
import { days, type LeaveRequest } from './types';

const monthStart = (d = new Date()) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`;
const monthEnd = (start: string) => {
  const [y, m] = start.split('-').map(Number);
  return new Date(Date.UTC(y, m, 0)).toISOString().slice(0, 10);
};

/** Requests waiting for a decision, all requests, and who is away in a month. */
export function LeaveRequests() {
  const { api, entity } = useSession();
  const [view, setView] = useState<'SUBMITTED' | 'all' | 'away'>('SUBMITTED');
  const [month, setMonth] = useState(monthStart());
  const path = view === 'away'
    ? `/api/v1/hr/leave?entityId=${entity!.id}&status=APPROVED&from=${month}&to=${monthEnd(month)}`
    : `/api/v1/hr/leave?entityId=${entity!.id}${view === 'SUBMITTED' ? '&status=SUBMITTED' : ''}`;
  const list = useLoad(() => api.get<LeaveRequest[]>(path), [path]);
  const [error, setError] = useState<string | null>(null);
  async function decide(r: LeaveRequest, action: 'approve' | 'reject') {
    let note: string | null = null;
    if (action === 'reject') {
      note = prompt(`Why is ${r.staffName}'s leave turned down?`);
      if (!note) return;
    }
    setError(null);
    try {
      await api.post(`/api/v1/hr/leave/${r.id}/${action}`, { note });
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <PageHeader title={`Leave requests · ${entity!.name}`}>
        <select value={view} onChange={(e) => setView(e.target.value as typeof view)}>
          <option value="SUBMITTED">Waiting for a decision</option><option value="all">All requests</option><option value="away">Who is away</option>
        </select>
        {view === 'away' && <input type="month" value={month.slice(0, 7)} onChange={(e) => e.target.value && setMonth(`${e.target.value}-01`)} />}
      </PageHeader>
      <ErrorText error={error ?? list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>{view === 'SUBMITTED' ? 'No leave is waiting for a decision.' : view === 'away' ? 'Nobody is on approved leave this month.' : 'No leave requests yet.'}</Empty> : (
        <div className="scroll-x">
          <table>
            <thead><tr><th>Employee</th><th>Leave</th><th>Dates</th><th className="num">Days</th><th>Reason</th><th>Cover</th><th>Status</th><th /></tr></thead>
            <tbody>
              {list.data.map((r) => (
                <tr key={r.id}>
                  <td><a href={`#/people/employees/${r.staffId}`}>{r.staffName}</a></td><td>{r.typeName}</td><td>{r.startDate} to {r.endDate}</td>
                  <td className="num">{days(r.days)}</td><td>{r.reason ?? ''}</td><td>{r.cover ?? ''}</td>
                  <td><StatusTag status={r.status} />{r.decisionNote && <div className="inline-note">{r.decisionNote}</div>}</td>
                  <td className="nowrap">
                    {r.status === 'SUBMITTED' && (
                      <><button className="link" onClick={() => decide(r, 'approve')}>Approve</button><button className="link" onClick={() => decide(r, 'reject')}>Turn down</button></>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}
