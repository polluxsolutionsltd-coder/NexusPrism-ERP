import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import type { UserSummary } from '../../api';
import { Attachments } from '../../components/Attachments';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { label } from '../projects/types';
import { UserForm } from '../Users';
import type { Role } from '../../permissions';
import { ChangeRequests } from './ChangeRequests';
import { BalancesTable } from './MyLeave';
import { CERT_STATE, EMPLOYMENT_TYPES, days, type Adjustment, type Certification, type Employee, type EmployeeDetail, type LeaveType } from './types';

const go = (id?: string) => (window.location.hash = `#/people/employees${id ? `/${id}` : ''}`);

export function Employees({ id }: { id?: string }) {
  const { api, entity, can } = useSession();
  const [show, setShow] = useState<'active' | 'all'>('active');
  const [q, setQ] = useState('');
  const list = useLoad(() => api.get<Employee[]>(`/api/v1/hr/employees?entityId=${entity!.id}${show === 'active' ? '&active=true' : ''}`), [entity!.id, show]);
  const manage = can('hr.manage');
  if (id) return <EmployeeView id={id} all={list.data ?? []} onChanged={list.reload} />;
  const rows = (list.data ?? []).filter((e) => !q || `${e.code} ${e.name} ${e.jobTitle ?? ''} ${e.department ?? ''}`.toLowerCase().includes(q.toLowerCase()));
  return (
    <>
      <PageHeader title={`Employees · ${entity!.name}`}>
        <input placeholder="Search" value={q} onChange={(e) => setQ(e.target.value)} />
        <select value={show} onChange={(e) => setShow(e.target.value as 'active' | 'all')}>
          <option value="active">Current employees</option><option value="all">Including those who left</option>
        </select>
        {manage && <button onClick={() => go('new')}>New employee</button>}
      </PageHeader>
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="employees" /> : rows.length === 0 ? <Empty>No employees yet. Add your team here; people who book project time are already listed.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Staff no.</th><th>Name</th><th>Job title</th><th>Department</th><th>Type</th><th>Started</th><th>Reports to</th><th>Certifications</th><th>Status</th></tr></thead>
            <tbody>
              {rows.map((e) => (
                <tr key={e.id} onClick={() => go(e.id)} className={e.isActive ? '' : 'inactive'}>
                  <td>{e.code}</td><td>{e.name}</td><td>{e.jobTitle ?? ''}</td><td>{e.department ?? ''}</td>
                  <td>{label(EMPLOYMENT_TYPES, e.employmentType)}</td><td>{e.hireDate ?? ''}</td><td>{e.managerName ?? ''}</td>
                  <td>{e.certificationsDue > 0 && <span className="tag tone-warn">{e.certificationsDue} due</span>}</td>
                  <td><StatusTag status={e.isActive ? 'ACTIVE' : 'INACTIVE'} />{e.endDate && <div className="inline-note">Left {e.endDate}</div>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function EmployeeView({ id, all, onChanged }: { id: string; all: Employee[]; onChanged: () => void }) {
  const { api, can, entity } = useSession();
  const taxIdLabel = entity?.countryPack?.taxIdLabel ?? 'KRA PIN';
  const [year, setYear] = useState(new Date().getFullYear());
  const isNew = id === 'new';
  const d = useLoad(() => (isNew ? undefined : api.get<EmployeeDetail>(`/api/v1/hr/employees/${id}?year=${year}`)), [id, year]);
  const [editing, setEditing] = useState<boolean | 'request'>(isNew);
  const [notice, setNotice] = useState<string | null>(null);
  const manage = can('hr.manage');
  const canRequest = !manage && can('hr.request');
  if (isNew) return <EmployeeForm all={all} onClose={() => go()} onSaved={(e) => { onChanged(); go(e.id); }} />;
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const e = d.data.employee;
  return (
    <>
      <PageHeader title={`${e.code} · ${e.name}`}>
        <button className="secondary" onClick={() => go()}>All employees</button>
        {manage && !editing && <button onClick={() => setEditing(true)}>Edit details</button>}
        {canRequest && !editing && <button onClick={() => { setNotice(null); setEditing('request'); }}>Ask HR to change details</button>}
      </PageHeader>
      {!manage && (
        <p className="inline-note" style={{ marginBottom: '0.75rem' }}>
          Employee records are kept by HR.{canRequest ? ' You can ask for a change: it is made only when HR approves it.' : ' You can view this record but not change it.'}
        </p>
      )}
      {notice && <p className="inline-note"><strong>{notice}</strong></p>}
      {(manage || can('hr.request')) && <ChangeRequests key={`${id}-${notice ?? ''}`} staffId={id} onDecided={() => { d.reload(); onChanged(); }} />}
      {editing === 'request' ? (
        <EmployeeForm employee={e} all={all} request onClose={() => setEditing(false)}
          onSaved={() => { setEditing(false); setNotice('Sent to HR. The record will change once HR approves it.'); }} />
      ) : editing ? (
        <EmployeeForm employee={e} all={all} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />
      ) : (
        <div className="detail-grid">
          <div><span>Status</span><StatusTag status={e.isActive ? 'ACTIVE' : 'INACTIVE'} /></div>
          <div><span>Job title</span>{e.jobTitle ?? '–'}</div>
          <div><span>Department</span>{e.department ?? '–'}</div>
          <div><span>Employment</span>{label(EMPLOYMENT_TYPES, e.employmentType)}</div>
          <div><span>Started</span>{e.hireDate ?? '–'}</div>
          {e.endDate && <div><span>Left</span>{e.endDate} · {e.endReason}</div>}
          <div><span>Reports to</span>{e.managerName ?? '–'}</div>
          <div><span>Sign-in</span>{e.userName ?? 'Not linked'}</div>
          <div><span>ID number</span>{e.nationalId ?? '–'}</div>
          <div><span>{taxIdLabel}</span>{e.kraPin ?? '–'}</div>
          <div><span>NSSF number</span>{e.nssfNumber ?? '–'}</div>
          <div><span>SHA/SHIF number</span>{e.shifNumber ?? '–'}</div>
          <div><span>Date of birth</span>{e.dateOfBirth ?? '–'}</div>
          <div><span>Phone</span>{e.phone ?? '–'}</div>
          <div><span>Email</span>{e.email ?? '–'}</div>
          {e.address && <div><span>Address</span>{e.address}</div>}
          <div><span>Next of kin</span>{e.nextOfKin ?? '–'}{e.nextOfKinPhone && ` · ${e.nextOfKinPhone}`}</div>
        </div>
      )}
      <h4 className="group-title">
        Leave in{' '}
        <select value={year} onChange={(ev) => setYear(Number(ev.target.value))}>
          {[year - 1, year, year + 1].map((y) => <option key={y} value={y}>{y}</option>)}
        </select>
      </h4>
      <BalancesTable balances={d.data.balances} />
      {d.data.leave.length > 0 && (
        <table>
          <thead><tr><th>Leave</th><th>Dates</th><th className="num">Days</th><th>Status</th><th>Note</th></tr></thead>
          <tbody>
            {d.data.leave.map((l) => (
              <tr key={l.id}><td>{l.typeName}</td><td>{l.startDate} to {l.endDate}</td><td className="num">{days(l.days)}</td><td><StatusTag status={l.status} /></td><td>{l.decisionNote ?? l.reason ?? ''}</td></tr>
            ))}
          </tbody>
        </table>
      )}
      <Adjustments employeeId={id} year={year} manage={manage} onChanged={d.reload} />
      <CertificationsOf employeeId={id} certs={d.data.certifications} manage={manage} onChanged={() => { d.reload(); onChanged(); }} />
      <h4 className="group-title">Files</h4>
      <Attachments recordType="EMPLOYEE" recordId={id} manage={manage} intro="Contract, ID copy, certificates, appraisal letters and other documents." />
    </>
  );
}

const blankEmployee = {
  code: '', name: '', jobTitle: '', employmentType: 'PERMANENT', department: '', nationalId: '', kraPin: '', nssfNumber: '', shifNumber: '',
  dateOfBirth: '', gender: '', phone: '', email: '', address: '', nextOfKin: '', nextOfKinPhone: '', hireDate: '', endDate: '', endReason: '',
  managerId: '', userId: '',
};

function EmployeeForm({ employee, all, request, onClose, onSaved }: {
  employee?: Employee; all: Employee[]; request?: boolean; onClose: () => void; onSaved: (e: Employee) => void;
}) {
  const { api, entity, can } = useSession();
  const users = useLoad(() => (can('users.read') ? api.get<UserSummary[]>('/api/v1/users') : undefined), []);
  const roles = useLoad(() => (can('roles.read') ? api.get<Role[]>('/api/v1/roles') : undefined), []);
  const [reason, setReason] = useState('');
  const [newSignIn, setNewSignIn] = useState(false);
  const [f, setF] = useState(() => {
    if (!employee) return blankEmployee;
    const v = { ...blankEmployee };
    for (const k of Object.keys(blankEmployee) as (keyof typeof blankEmployee)[]) v[k] = (employee[k as keyof Employee] as string | null) ?? '';
    return v;
  });
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body: Record<string, string | null> = { entityId: entity!.id };
    for (const [k, v] of Object.entries(f)) body[k] = v.trim() === '' ? null : v.trim();
    try {
      if (request && employee) {
        await api.post(`/api/v1/hr/employees/${employee.id}/change-requests`, { changes: body, reason: reason.trim() });
        onSaved(employee);
        return;
      }
      const saved = employee
        ? await api.put<EmployeeDetail>(`/api/v1/hr/employees/${employee.id}`, body)
        : await api.post<EmployeeDetail>('/api/v1/hr/employees', body);
      onSaved(saved.employee);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const managers = all.filter((m) => m.isActive && m.id !== employee?.id);
  // Sign-ins already linked to another employee of this company cannot be picked again.
  const linked = new Set(all.filter((x) => x.userId && x.id !== employee?.id).map((x) => x.userId!));
  return (
    <Panel title={request ? `Ask HR to change ${employee!.name}'s record` : employee ? `Edit ${employee.name}` : 'New employee'} onClose={onClose}>
      {request && <p className="inline-note">Change what needs changing and say why. HR will see exactly what you changed and approve or reject it; the record stays as it is until then.</p>}
      {newSignIn && (
        <UserForm
          roles={roles.data ?? []}
          defaultRole="STAFF"
          initial={{ fullName: f.name, email: f.email }}
          onClose={() => setNewSignIn(false)}
          onSaved={(u) => { setNewSignIn(false); users.reload(); setF((cur) => ({ ...cur, userId: u.id })); }}
        />
      )}
      <form onSubmit={submit} className="grid-form">
        <label>Staff number<input value={f.code} onChange={set('code')} disabled={!!employee} placeholder="e.g. PSL014" required /></label>
        <label className="wide">Full name<input value={f.name} onChange={set('name')} required /></label>
        <label>Job title<input value={f.jobTitle} onChange={set('jobTitle')} /></label>
        <label>Department<input value={f.department} onChange={set('department')} list="departments" placeholder="e.g. Field services" /></label>
        <datalist id="departments">{[...new Set(all.map((x) => x.department).filter(Boolean))].map((x) => <option key={x!} value={x!} />)}</datalist>
        <label>Employment
          <select value={f.employmentType} onChange={set('employmentType')}>{EMPLOYMENT_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select>
        </label>
        <label>Start date<input type="date" value={f.hireDate} onChange={set('hireDate')} /></label>
        <label>Reports to
          <select value={f.managerId} onChange={set('managerId')}>
            <option value="">No one</option>{managers.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}
          </select>
        </label>
        {users.data && (
          <label className="wide">Sign-in (lets them see their own leave and pay)
            <select value={f.userId} onChange={set('userId')}>
              <option value="">Not linked</option>
              {users.data.filter((u) => u.id === f.userId || (u.status === 'ACTIVE' && !linked.has(u.id))).map((u) => <option key={u.id} value={u.id}>{u.fullName} ({u.email})</option>)}
            </select>
            {can('users.manage') && !f.userId && <button type="button" className="link" style={{ alignSelf: 'flex-start' }} onClick={() => setNewSignIn(true)}>Create a new sign-in for this employee</button>}
          </label>
        )}
        <label>ID or passport number<input value={f.nationalId} onChange={set('nationalId')} /></label>
        <label>{entity?.countryPack?.taxIdLabel ?? 'KRA PIN'}<input value={f.kraPin} onChange={set('kraPin')} placeholder={entity?.countryCode === 'KE' ? 'A123456789Z' : undefined} /></label>
        <label>NSSF number<input value={f.nssfNumber} onChange={set('nssfNumber')} /></label>
        <label>SHA/SHIF number<input value={f.shifNumber} onChange={set('shifNumber')} /></label>
        <label>Date of birth<input type="date" value={f.dateOfBirth} onChange={set('dateOfBirth')} /></label>
        <label>Gender
          <select value={f.gender} onChange={set('gender')}><option value="">Not given</option><option value="FEMALE">Female</option><option value="MALE">Male</option></select>
        </label>
        <label>Phone<input value={f.phone} onChange={set('phone')} /></label>
        <label>Email<input type="email" value={f.email} onChange={set('email')} /></label>
        <label className="wide">Address<input value={f.address} onChange={set('address')} /></label>
        <label>Next of kin<input value={f.nextOfKin} onChange={set('nextOfKin')} /></label>
        <label>Next of kin's phone<input value={f.nextOfKinPhone} onChange={set('nextOfKinPhone')} /></label>
        {employee && (
          <>
            <label>Leaving date<input type="date" value={f.endDate} onChange={set('endDate')} /></label>
            <label className="wide">Reason for leaving<input value={f.endReason} onChange={set('endReason')} placeholder="e.g. Resigned, end of contract" /></label>
          </>
        )}
        {request && <label className="full">Why is this change needed?<input value={reason} onChange={(e) => setReason(e.target.value)} placeholder="e.g. Promoted to senior technician from 1 December" required /></label>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">{request ? 'Send to HR for approval' : 'Save employee'}</button></div>
      </form>
    </Panel>
  );
}

function CertificationsOf({ employeeId, certs, manage, onChanged }: { employeeId: string; certs: Certification[]; manage: boolean; onChanged: () => void }) {
  const { api } = useSession();
  const [form, setForm] = useState<Certification | 'new' | null>(null);
  const [f, setF] = useState({ name: '', issuer: '', number: '', issuedOn: '', expiresOn: '', notes: '' });
  const [error, setError] = useState<string | null>(null);
  const base = `/api/v1/hr/employees/${employeeId}/certifications`;
  function open(c: Certification | 'new') {
    setForm(c);
    setError(null);
    setF(c === 'new' ? { name: '', issuer: '', number: '', issuedOn: '', expiresOn: '', notes: '' }
      : { name: c.name, issuer: c.issuer ?? '', number: c.number ?? '', issuedOn: c.issuedOn ?? '', expiresOn: c.expiresOn ?? '', notes: c.notes ?? '' });
  }
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      setForm(null);
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const body = () => Object.fromEntries(Object.entries(f).map(([k, v]) => [k, v.trim() === '' ? null : v.trim()]));
  return (
    <>
      <h4 className="group-title">Certifications {manage && !form && <button className="link" onClick={() => open('new')}>Add</button>}</h4>
      {form && (
        <form className="grid-form panel" onSubmit={(e) => { e.preventDefault(); act(() => (form === 'new' ? api.post(base, body()) : api.put(`${base}/${form.id}`, body()))); }}>
          <label className="wide">Certification<input value={f.name} onChange={set('name')} placeholder="e.g. Working at heights" required /></label>
          <label>Issued by<input value={f.issuer} onChange={set('issuer')} /></label>
          <label>Number<input value={f.number} onChange={set('number')} /></label>
          <label>Issued on<input type="date" value={f.issuedOn} onChange={set('issuedOn')} /></label>
          <label>Expires on<input type="date" value={f.expiresOn} onChange={set('expiresOn')} /></label>
          <label className="full">Notes<input value={f.notes} onChange={set('notes')} /></label>
          <ErrorText error={error} />
          <div className="form-actions">
            {form !== 'new' && <button type="button" className="secondary" onClick={() => confirm('Remove this certification?') && act(() => api.del(`${base}/${form.id}`))}>Remove</button>}
            <button type="button" className="secondary" onClick={() => setForm(null)}>Cancel</button>
            <button type="submit">Save</button>
          </div>
        </form>
      )}
      {certs.length === 0 ? <p className="inline-note">None recorded.</p> : (
        <table className={manage ? 'clickable' : ''}>
          <thead><tr><th>Certification</th><th>Issued by</th><th>Number</th><th>Issued</th><th>Expires</th><th>State</th></tr></thead>
          <tbody>
            {certs.map((c) => (
              <tr key={c.id} onClick={() => manage && open(c)}>
                <td>{c.name}</td><td>{c.issuer ?? ''}</td><td>{c.number ?? ''}</td><td>{c.issuedOn ?? ''}</td><td>{c.expiresOn ?? ''}</td>
                <td><span className={`tag tone-${CERT_STATE[c.state][1]}`}>{CERT_STATE[c.state][0]}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function Adjustments({ employeeId, year, manage, onChanged }: { employeeId: string; year: number; manage: boolean; onChanged: () => void }) {
  const { api } = useSession();
  const list = useLoad(() => api.get<Adjustment[]>(`/api/v1/hr/employees/${employeeId}/leave-adjustments`), [employeeId]);
  const types = useLoad(() => api.get<LeaveType[]>('/api/v1/hr/leave-types'), []);
  const [open, setOpen] = useState(false);
  const [f, setF] = useState({ leaveTypeId: '', days: '', reason: '' });
  const [error, setError] = useState<string | null>(null);
  const rows = (list.data ?? []).filter((a) => a.leaveYear === year);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post(`/api/v1/hr/employees/${employeeId}/leave-adjustments`, { leaveTypeId: f.leaveTypeId || types.data?.[0]?.id, leaveYear: year, days: f.days, reason: f.reason });
      setOpen(false);
      setF({ leaveTypeId: '', days: '', reason: '' });
      list.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  if (!manage && rows.length === 0) return null;
  return (
    <>
      {(rows.length > 0 || open) && <h4 className="group-title">Balance adjustments for {year}</h4>}
      {rows.length > 0 && (
        <table>
          <thead><tr><th>Leave</th><th className="num">Days</th><th>Reason</th><th>By</th></tr></thead>
          <tbody>{rows.map((a) => <tr key={a.id}><td>{a.typeName}</td><td className="num">{Number(a.days) > 0 ? '+' : ''}{days(a.days)}</td><td>{a.reason}</td><td>{a.createdByName ?? ''}</td></tr>)}</tbody>
        </table>
      )}
      {manage && !open && <p><button className="link" onClick={() => setOpen(true)}>Adjust a {year} balance</button> <span className="inline-note">for opening balances or corrections</span></p>}
      {open && (
        <form className="grid-form panel" onSubmit={submit}>
          <label>Leave
            <select value={f.leaveTypeId} onChange={(e) => setF({ ...f, leaveTypeId: e.target.value })}>
              {(types.data ?? []).filter((t) => t.daysPerYear != null).map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}
            </select>
          </label>
          <label>Days (+ or −)<input type="number" step="0.5" value={f.days} onChange={(e) => setF({ ...f, days: e.target.value })} required /></label>
          <label className="wide">Reason<input value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} placeholder="e.g. Balance brought over from the old system" required /></label>
          <ErrorText error={error} />
          <div className="form-actions"><button type="button" className="secondary" onClick={() => setOpen(false)}>Cancel</button><button type="submit">Save adjustment</button></div>
        </form>
      )}
    </>
  );
}
