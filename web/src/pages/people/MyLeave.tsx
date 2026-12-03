import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { CERT_STATE, days, type Balance, type EmployeeDetail, type LeaveType } from './types';
import { money } from '../../format';
import { DocumentActions } from '../../components/DocumentActions';
import { monthName, type MySlip } from './payTypes';

type Me = { detail: EmployeeDetail | null; canApprove: boolean; canManage: boolean };

export function BalancesTable({ balances }: { balances: Balance[] }) {
  if (balances.length === 0) return <p className="inline-note">No leave types apply.</p>;
  return (
    <div className="scroll-x">
      <table>
        <thead><tr><th>Leave</th><th className="num">Entitled</th><th className="num">Carried over</th><th className="num">Adjusted</th><th className="num">Taken</th><th className="num">Waiting approval</th><th className="num">Left</th></tr></thead>
        <tbody>
          {balances.map((b) => (
            <tr key={b.leaveTypeId}>
              <td>{b.name}</td><td className="num">{days(b.entitlement)}</td><td className="num">{Number(b.carriedForward) ? days(b.carriedForward) : ''}</td>
              <td className="num">{Number(b.adjustments) ? days(b.adjustments) : ''}</td><td className="num">{days(b.taken)}</td>
              <td className="num">{Number(b.pending) ? days(b.pending) : ''}</td><td className="num"><strong>{b.available == null ? '' : days(b.available)}</strong></td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Self-service: your balances, asking for leave and following your requests. */
export function MyLeave() {
  const { api, entity } = useSession();
  const [year, setYear] = useState(new Date().getFullYear());
  const me = useLoad(() => api.get<Me>(`/api/v1/hr/me?entityId=${entity!.id}&year=${year}`), [entity!.id, year]);
  const [asking, setAsking] = useState(false);
  const slips = useLoad(() => api.get<MySlip[]>(`/api/v1/payroll/me/payslips?entityId=${entity!.id}`), [entity!.id]);
  const [error, setError] = useState<string | null>(null);
  if (me.error) return <ErrorText error={me.error} />;
  if (!me.data) return <Loading />;
  const d = me.data.detail;
  if (!d) return <Empty>Your sign-in is not linked to an employee record in {entity!.name}. Ask HR to link it, then you can ask for leave here.</Empty>;

  async function cancel(id: string) {
    if (!confirm('Cancel this leave request?')) return;
    setError(null);
    try {
      await api.post(`/api/v1/hr/leave/${id}/cancel`, {});
      me.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const todayIso = new Date().toISOString().slice(0, 10);
  return (
    <>
      <div className="doc-toolbar">
        <select value={year} onChange={(e) => setYear(Number(e.target.value))}>
          {[year - 1, year, year + 1].map((y) => <option key={y} value={y}>{y}</option>)}
        </select>
        {!asking && <button onClick={() => setAsking(true)}>Ask for leave</button>}
      </div>
      {asking && <LeaveForm balances={d.balances} onClose={() => setAsking(false)} onSaved={() => { setAsking(false); me.reload(); }} />}
      <h4 className="group-title">{d.employee.name} · {year}</h4>
      <BalancesTable balances={d.balances} />
      <ErrorText error={error} />
      <h4 className="group-title">Your requests</h4>
      {d.leave.length === 0 ? <p className="inline-note">No leave in {year} yet.</p> : (
        <table>
          <thead><tr><th>Leave</th><th>Dates</th><th className="num">Days</th><th>Status</th><th>Decided by</th><th>Note</th><th /></tr></thead>
          <tbody>
            {d.leave.map((l) => (
              <tr key={l.id}>
                <td>{l.typeName}</td><td>{l.startDate} to {l.endDate}</td><td className="num">{days(l.days)}</td><td><StatusTag status={l.status} /></td>
                <td>{l.decidedByName ?? ''}</td><td>{l.decisionNote ?? ''}</td>
                <td>{(l.status === 'SUBMITTED' || (l.status === 'APPROVED' && l.startDate > todayIso)) && <button className="link" onClick={() => cancel(l.id)}>Cancel</button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {slips.data && slips.data.length > 0 && (
        <>
          <h4 className="group-title">Your payslips</h4>
          <table>
            <thead><tr><th>Month</th><th>Paid on</th><th className="num">Gross pay</th><th className="num">Net pay</th><th /></tr></thead>
            <tbody>
              {slips.data.map((s) => (
                <tr key={s.id}><td>{monthName(s.period)}</td><td>{s.payDate}</td><td className="num">{money(s.grossPay)}</td><td className="num">{money(s.netPay)}</td>
                  <td><DocumentActions path={`/api/v1/documents/payslips/${s.id}.pdf`} number={`${s.runNumber}-payslip`} compact /></td></tr>
              ))}
            </tbody>
          </table>
        </>
      )}
      {d.certifications.length > 0 && (
        <>
          <h4 className="group-title">Your certifications</h4>
          <table>
            <thead><tr><th>Certification</th><th>Expires</th><th>State</th></tr></thead>
            <tbody>{d.certifications.map((c) => <tr key={c.id}><td>{c.name}</td><td>{c.expiresOn ?? ''}</td><td><span className={`tag tone-${CERT_STATE[c.state][1]}`}>{CERT_STATE[c.state][0]}</span></td></tr>)}</tbody>
          </table>
        </>
      )}
    </>
  );
}

/** Asks for leave, for yourself or (for HR) on someone's behalf. */
export function LeaveForm({ balances, staffId, staffName, onClose, onSaved }: {
  balances?: { leaveTypeId: string; available: number | null }[]; staffId?: string; staffName?: string; onClose: () => void; onSaved: () => void;
}) {
  const { api, entity } = useSession();
  const types = useLoad(() => api.get<LeaveType[]>('/api/v1/hr/leave-types'), []);
  const [f, setF] = useState({ leaveTypeId: '', startDate: '', endDate: '', reason: '', cover: '' });
  const [count, setCount] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const offered = (types.data ?? []).filter((t) => t.isActive && (!balances || balances.some((b) => b.leaveTypeId === t.id)));
  const typeId = f.leaveTypeId || offered[0]?.id || '';
  useEffect(() => {
    setCount(null);
    if (!typeId || !f.startDate || !f.endDate || f.endDate < f.startDate) return;
    api.get<{ days: number }>(`/api/v1/hr/leave/days?leaveTypeId=${typeId}&startDate=${f.startDate}&endDate=${f.endDate}`).then((r) => setCount(r.days), () => setCount(null));
  }, [api, typeId, f.startDate, f.endDate]);
  const left = balances?.find((b) => b.leaveTypeId === typeId)?.available;
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/hr/leave', { entityId: entity!.id, staffId: staffId ?? null, leaveTypeId: typeId, startDate: f.startDate, endDate: f.endDate, reason: f.reason || null, cover: f.cover || null });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={staffName ? `Leave for ${staffName}` : 'Ask for leave'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Leave
          <select value={typeId} onChange={(e) => setF({ ...f, leaveTypeId: e.target.value })}>{offered.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select>
        </label>
        <label>From<input type="date" value={f.startDate} onChange={(e) => setF({ ...f, startDate: e.target.value, endDate: f.endDate && f.endDate >= e.target.value ? f.endDate : e.target.value })} required /></label>
        <label>To<input type="date" value={f.endDate} min={f.startDate} onChange={(e) => setF({ ...f, endDate: e.target.value })} required /></label>
        <label>Who covers your work<input value={f.cover} onChange={(e) => setF({ ...f, cover: e.target.value })} /></label>
        <label className="full">Reason<input value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} /></label>
        {count != null && (
          <p className="inline-note full">
            {count} {count === 1 ? 'day' : 'days'} of leave{left != null && `; you have ${days(left)} left`}. Weekends and public holidays are not counted for leave taken in working days.
          </p>
        )}
        <ErrorText error={error} />
        <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">Send request</button></div>
      </form>
    </Panel>
  );
}
