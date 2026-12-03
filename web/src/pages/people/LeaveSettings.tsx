import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { days, type Holiday, type LeaveType } from './types';

export function LeaveSettings() {
  return (<><LeaveTypes /><Holidays /></>);
}

function LeaveTypes() {
  const { api, can } = useSession();
  const types = useLoad(() => api.get<LeaveType[]>('/api/v1/hr/leave-types'), []);
  const [editing, setEditing] = useState<LeaveType | 'new' | null>(null);
  const manage = can('hr.manage');
  return (
    <>
      <h4 className="group-title">Leave types {manage && !editing && <button className="link" onClick={() => setEditing('new')}>Add</button>}</h4>
      {editing && <LeaveTypeForm type={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); types.reload(); }} />}
      <ErrorText error={types.error} />
      {!types.data ? <Loading /> : (
        <table className={manage ? 'clickable' : ''}>
          <thead><tr><th>Code</th><th>Leave</th><th className="num">Days a year</th><th>Counted in</th><th>Paid</th><th>Pro rata</th><th className="num">Carry over</th><th>Applies to</th><th>Status</th></tr></thead>
          <tbody>
            {types.data.map((t) => (
              <tr key={t.id} onClick={() => manage && setEditing(t)} className={t.isActive ? '' : 'inactive'}>
                <td>{t.code}</td><td>{t.name}</td><td className="num">{days(t.daysPerYear)}</td><td>{t.counts === 'WORKING' ? 'Working days' : 'Calendar days'}</td>
                <td>{t.isPaid ? 'Yes' : 'No'}</td><td>{t.proRata ? 'Yes' : 'No'}</td><td className="num">{Number(t.carryForward) ? days(t.carryForward) : ''}</td>
                <td>{t.gender === 'FEMALE' ? 'Women' : t.gender === 'MALE' ? 'Men' : 'Everyone'}</td><td><StatusTag status={t.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function LeaveTypeForm({ type, onClose, onSaved }: { type?: LeaveType; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({
    code: type?.code ?? '', name: type?.name ?? '', daysPerYear: type?.daysPerYear == null ? '' : String(type.daysPerYear), counts: type?.counts ?? 'WORKING',
    isPaid: type?.isPaid ?? true, proRata: type?.proRata ?? false, carryForward: String(type?.carryForward ?? 0), gender: type?.gender ?? '', isActive: type?.isActive ?? true,
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, daysPerYear: f.daysPerYear === '' ? null : f.daysPerYear, gender: f.gender || null };
    try {
      if (type) await api.put(`/api/v1/hr/leave-types/${type.id}`, body);
      else await api.post('/api/v1/hr/leave-types', body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={type ? type.name : 'New leave type'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Code<input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} disabled={!!type} required /></label>
        <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></label>
        <label>Days a year<input type="number" step="0.5" min={0} value={f.daysPerYear} onChange={(e) => setF({ ...f, daysPerYear: e.target.value })} placeholder="No limit" /></label>
        <label>Counted in
          <select value={f.counts} onChange={(e) => setF({ ...f, counts: e.target.value })}><option value="WORKING">Working days</option><option value="CALENDAR">Calendar days</option></select>
        </label>
        <label>Carry over up to<input type="number" step="0.5" min={0} value={f.carryForward} onChange={(e) => setF({ ...f, carryForward: e.target.value })} /></label>
        <label>Applies to
          <select value={f.gender} onChange={(e) => setF({ ...f, gender: e.target.value })}><option value="">Everyone</option><option value="FEMALE">Women</option><option value="MALE">Men</option></select>
        </label>
        <label className="check"><input type="checkbox" checked={f.isPaid} onChange={(e) => setF({ ...f, isPaid: e.target.checked })} /> Paid</label>
        <label className="check"><input type="checkbox" checked={f.proRata} onChange={(e) => setF({ ...f, proRata: e.target.checked })} /> Pro rata in the year someone joins or leaves</label>
        {type && <label className="check"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} /> Offered</label>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save leave type</button></div>
      </form>
    </Panel>
  );
}

function Holidays() {
  const { api, can } = useSession();
  const [year, setYear] = useState(new Date().getFullYear());
  const list = useLoad(() => api.get<Holiday[]>(`/api/v1/hr/holidays?year=${year}`), [year]);
  const [f, setF] = useState({ holidayDate: '', name: '' });
  const [error, setError] = useState<string | null>(null);
  const manage = can('hr.manage');
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <h4 className="group-title">
        Public holidays in{' '}
        <select value={year} onChange={(e) => setYear(Number(e.target.value))}>{[year - 1, year, year + 1].map((y) => <option key={y} value={y}>{y}</option>)}</select>
      </h4>
      <p className="inline-note">Leave counted in working days leaves these out. Add Eid al-Fitr and any holiday gazetted during the year by hand.</p>
      {manage && (
        <div className="actions">
          <button className="secondary" onClick={() => act(() => api.post(`/api/v1/hr/holidays/kenya?year=${year}`))}>Add Kenya's holidays for {year}</button>
          <form className="actions" onSubmit={(e) => { e.preventDefault(); act(async () => { await api.post('/api/v1/hr/holidays', f); setF({ holidayDate: '', name: '' }); }); }}>
            <input type="date" value={f.holidayDate} onChange={(e) => setF({ ...f, holidayDate: e.target.value })} required aria-label="Date" />
            <input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder="e.g. Idd-ul-Fitr" required aria-label="Holiday" />
            <button type="submit">Add</button>
          </form>
        </div>
      )}
      <ErrorText error={error ?? list.error} />
      {list.data && (list.data.length === 0 ? <p className="inline-note">No holidays entered for {year}.</p> : (
        <table>
          <thead><tr><th>Date</th><th>Day</th><th>Holiday</th>{manage && <th />}</tr></thead>
          <tbody>
            {list.data.map((h) => (
              <tr key={h.holidayDate}>
                <td>{h.holidayDate}</td><td>{new Date(`${h.holidayDate}T00:00:00`).toLocaleDateString(undefined, { weekday: 'long' })}</td><td>{h.name}</td>
                {manage && <td><button className="link" onClick={() => act(() => api.del(`/api/v1/hr/holidays/${h.holidayDate}`))}>Remove</button></td>}
              </tr>
            ))}
          </tbody>
        </table>
      ))}
    </>
  );
}
