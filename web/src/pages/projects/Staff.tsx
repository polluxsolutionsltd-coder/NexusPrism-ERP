import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import type { Staff } from './deliveryTypes';

const blank = { code: '', name: '', jobTitle: '', costRate: '', chargeRate: '', userId: '', isActive: true };

/** The people who book time, with what an hour costs and what it is charged at. */
export function StaffList() {
  const { api, entity, can } = useSession();
  const manage = can('projects.manage');
  // Who someone is and whether they still work here is HR's; projects set the rates.
  const hrFields = can('hr.manage');
  const list = useLoad(() => api.get<Staff[]>(`/api/v1/projects/staff?entityId=${entity!.id}`), [entity!.id]);
  const users = useLoad(() => (manage ? api.get<{ id: string; fullName: string; email: string }[]>('/api/v1/projects/staff/users') : undefined), [manage]);
  const [editing, setEditing] = useState<Staff | 'new' | null>(null);
  const [f, setF] = useState(blank);
  const [error, setError] = useState<string | null>(null);

  function open(s: Staff | 'new') {
    setEditing(s);
    setError(null);
    setF(s === 'new' ? blank : {
      code: s.code, name: s.name, jobTitle: s.jobTitle ?? '', costRate: String(s.costRate), chargeRate: s.chargeRate == null ? '' : String(s.chargeRate),
      userId: s.userId ?? '', isActive: s.isActive,
    });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, entityId: entity!.id, costRate: f.costRate.replace(/,/g, ''), chargeRate: f.chargeRate ? f.chargeRate.replace(/,/g, '') : null, userId: f.userId || null };
    try {
      if (editing === 'new') await api.post('/api/v1/projects/staff', body);
      else await api.put(`/api/v1/projects/staff/${(editing as Staff).id}`, body);
      setEditing(null);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`Staff and rates · ${entity!.name}`}>
        {manage && !editing && <button onClick={() => open('new')}>Add person</button>}
      </PageHeader>
      <p className="inline-note">Rates are per hour in {entity!.baseCurrency}. Approved hours are costed at the cost rate; the charge rate is used when time is billed. Tie a person to their sign-in so they can record their own hours.</p>
      {editing && (
        <Panel title={editing === 'new' ? 'New person' : `Edit ${f.name}`} onClose={() => setEditing(null)}>
          <form onSubmit={submit} className="grid-form">
            {editing !== 'new' && !hrFields && <p className="inline-note full">You can change the rates. Name, job title, sign-in and status are part of the employee record, which HR keeps: ask HR from People &gt; Employees.</p>}
            <label>Code<input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} disabled={editing !== 'new'} required placeholder="e.g. JMWANGI" /></label>
            <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} disabled={editing !== 'new' && !hrFields} required /></label>
            <label>Job title<input value={f.jobTitle} onChange={(e) => setF({ ...f, jobTitle: e.target.value })} disabled={editing !== 'new' && !hrFields} placeholder="Cabling technician" /></label>
            <label>Cost per hour<AmountInput value={f.costRate} onChange={(e) => setF({ ...f, costRate: e.target.value })} required /></label>
            <label>Charge per hour<AmountInput value={f.chargeRate} onChange={(e) => setF({ ...f, chargeRate: e.target.value })} /></label>
            <label className="wide">Sign-in
              <select value={f.userId} onChange={(e) => setF({ ...f, userId: e.target.value })} disabled={editing !== 'new' && !hrFields}>
                <option value="">None</option>
                {(users.data ?? []).map((u) => <option key={u.id} value={u.id}>{u.fullName} ({u.email})</option>)}
              </select>
            </label>
            {editing !== 'new' && <label className="check"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} disabled={!hrFields} />Active</label>}
            <ErrorText error={error} />
            <div className="form-actions"><button type="submit">Save</button></div>
          </form>
        </Panel>
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No staff yet.</Empty> : (
        <table className={manage ? 'clickable' : ''}>
          <thead><tr><th>Code</th><th>Name</th><th>Job title</th><th className="num">Cost / h</th><th className="num">Charge / h</th><th>Sign-in</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((s) => (
              <tr key={s.id} onClick={() => manage && open(s)}>
                <td>{s.code}</td><td>{s.name}</td><td>{s.jobTitle ?? ''}</td><td className="num">{money(s.costRate)}</td>
                <td className="num">{money(s.chargeRate)}</td><td>{s.userName ?? ''}</td><td><StatusTag status={s.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
