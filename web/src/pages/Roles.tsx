import { useState, type FormEvent } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import { Empty, ErrorText, Panel, Tabs } from '../components/ui';
import { ACCESS_LABEL, accessIn, type Access, type ModuleInfo, type Role } from '../permissions';

const LEVEL_LABEL = { VIEW: 'View', EDIT: 'Edit', APPROVE: 'Approve' } as const;

export function AccessCell({ access }: { access: Access }) {
  return <span className={`access access-${access}`}>{ACCESS_LABEL[access]}</span>;
}

export function AccessLegend() {
  return (
    <div className="access-legend">
      {(['none', 'self', 'view', 'request', 'some-edit', 'edit', 'full'] as Access[]).map((a) => <AccessCell key={a} access={a} />)}
      <span>
        View only: can look, cannot change. View, ask HR: can look and send changes to HR for approval. Limited edit: can change some
        things (open the role for the detail). Full: can also approve, post or pay.
      </span>
    </div>
  );
}

/**
 * Every role and what it may do in each part of the ERP, side by side. Administrators can
 * open a role to see and change exactly what it allows, and add roles of their own.
 */
export function RolesAndPermissions() {
  const { api, can, catalog } = useSession();
  const manage = can('roles.manage');
  const roles = useLoad(() => api.get<Role[]>('/api/v1/roles'), []);
  const [open, setOpen] = useState<Role | 'new' | null>(null);
  const [copyOf, setCopyOf] = useState<Role | null>(null);
  const [view, setView] = useState<'org' | 'matrix'>('org');
  const [under, setUnder] = useState<Role | null>(null);
  return (
    <section>
      <div className="panel-head">
        <h2>Departments, roles and permissions</h2>
        {manage && !open && <button onClick={() => { setCopyOf(null); setUnder(null); setOpen('new'); }}>New role</button>}
      </div>
      <Tabs tabs={[['org', 'By department'], ['matrix', 'Permissions table']]} active={view} onSelect={(k) => setView(k as 'org' | 'matrix')} />
      <p className="muted small">
        Each person gets one or more roles, and can do whatever any of their roles allows. Select a role to see exactly what it
        allows{manage ? ' and change it' : ''}. Changes take effect the next time each person signs in.
      </p>
      <AccessLegend />
      {open && (
        <RoleEditor
          key={open === 'new' ? `new-${copyOf?.id ?? ''}` : open.id}
          role={open === 'new' ? undefined : open}
          copyOf={copyOf ?? undefined}
          under={under ?? undefined}
          all={roles.data ?? []}
          catalog={catalog}
          readOnly={!manage}
          onClose={() => setOpen(null)}
          onCopy={(r) => { setCopyOf(r); setUnder(null); setOpen('new'); }}
          onSaved={() => { setOpen(null); roles.reload(); }}
        />
      )}
      <ErrorText error={roles.error} />
      {roles.data && roles.data.length === 0 && <Empty>No roles yet.</Empty>}
      {roles.data && roles.data.length > 0 && view === 'org' && (
        <OrgChart roles={roles.data} catalog={catalog} manage={manage}
          onOpen={(r) => setOpen(r)} onAddUnder={(r) => { setCopyOf(null); setUnder(r); setOpen('new'); }} />
      )}
      {roles.data && roles.data.length > 0 && view === 'matrix' && (
        <div className="scroll-x">
          <table className="access-matrix">
            <thead>
              <tr>
                <th>Part of the ERP</th>
                {roles.data.map((r) => (
                  <th key={r.id}>
                    <button type="button" className="link" onClick={() => setOpen(r)} title={r.description ?? ''}>{r.name}</button>
                    <div className="muted small">{r.users} {r.users === 1 ? 'person' : 'people'}</div>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {catalog.map((m) => (
                <tr key={m.key}>
                  <td>{m.name}</td>
                  {roles.data!.map((r) => <td key={r.id}><AccessCell access={accessIn(m, r.permissions)} /></td>)}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function RoleEditor({ role, copyOf, under, all, catalog, readOnly, onClose, onCopy, onSaved }: {
  role?: Role; copyOf?: Role; under?: Role; all: Role[]; catalog: ModuleInfo[]; readOnly: boolean;
  onClose: () => void; onCopy: (r: Role) => void; onSaved: () => void;
}) {
  const { api, can } = useSession();
  const source = role ?? copyOf;
  const [name, setName] = useState(role?.name ?? (copyOf ? `${copyOf.name} (copy)` : ''));
  const [description, setDescription] = useState(source?.description ?? '');
  const [perms, setPerms] = useState<Set<string>>(new Set(source?.permissions ?? ['entities.read']));
  const [department, setDepartment] = useState(role?.department ?? under?.department ?? copyOf?.department ?? '');
  const [reportsToId, setReportsToId] = useState(role?.reportsToId ?? under?.id ?? copyOf?.reportsToId ?? '');
  const [error, setError] = useState<string | null>(null);
  // The administrator's title, job description and place can change; its access cannot.
  const locked = readOnly;
  const permsLocked = readOnly || role?.code === 'ADMIN';
  const head = all.find((r) => r.id === reportsToId);
  // Roles below this one cannot become its head.
  const below = new Set<string>();
  if (role) {
    let grew = true;
    below.add(role.id);
    while (grew) {
      grew = false;
      for (const r of all) if (r.reportsToId && below.has(r.reportsToId) && !below.has(r.id)) { below.add(r.id); grew = true; }
    }
  }
  const beyondHead = head && head.code !== 'ADMIN' ? [...perms].filter((p) => !head.permissions.includes(p)) : [];
  const labelOf = (code: string) => catalog.flatMap((m) => m.permissions).find((p) => p.code === code)?.label ?? code;
  const toggle = (code: string) => {
    const next = new Set(perms);
    if (next.has(code)) next.delete(code); else next.add(code);
    setPerms(next);
  };
  const setModule = (m: ModuleInfo, level: 'none' | 'view' | 'full') => {
    const next = new Set(perms);
    for (const p of m.permissions) {
      const on = level === 'full' || (level === 'view' && p.level === 'VIEW');
      if (on) next.add(p.code); else next.delete(p.code);
    }
    setPerms(next);
  };

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (perms.size === 0) { setError('Pick at least one thing this role may do'); return; }
    setError(null);
    const body = { name: name.trim(), description: description.trim() || null, permissions: [...perms],
      department: department.trim() || null, reportsToId: reportsToId || null };
    try {
      if (role) await api.put(`/api/v1/roles/${role.id}`, body);
      else await api.post('/api/v1/roles', body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  async function remove() {
    if (!role || !confirm(`Remove the ${role.name} role?`)) return;
    try {
      await api.del(`/api/v1/roles/${role.id}`);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title={role ? role.name : 'New role'} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        {role?.code === 'ADMIN' && <p className="inline-note">The group administrator can do everything, in every company. You can rename it and change its job description, but not narrow its access: give people a department role instead.</p>}
        {readOnly && role?.code !== 'ADMIN' && <p className="inline-note">Only administrators can change roles.</p>}
        <div className="grid-form">
          <label className="wide">Role title<input value={name} onChange={(e) => setName(e.target.value)} disabled={locked} required maxLength={80} /></label>
          {role && <label>Code<input value={role.code} disabled /></label>}
          <label>Department
            <input value={department} onChange={(e) => setDepartment(e.target.value)} disabled={locked} list="role-departments" placeholder="e.g. Projects" />
          </label>
          <datalist id="role-departments">{[...new Set(all.map((r) => r.department).filter(Boolean))].map((d) => <option key={d!} value={d!} />)}</datalist>
          <label className="wide">Reports to
            <select value={reportsToId} onChange={(e) => setReportsToId(e.target.value)} disabled={locked}>
              <option value="">No one: head of the department</option>
              {all.filter((r) => !below.has(r.id)).map((r) => <option key={r.id} value={r.id}>{r.name}{r.department ? ` (${r.department})` : ''}</option>)}
            </select>
          </label>
          <label className="full">Job description
            <textarea rows={3} value={description} onChange={(e) => setDescription(e.target.value)} disabled={locked} maxLength={1000} placeholder="e.g. Leads work on site, books the team's hours, cannot approve or see finance" />
          </label>
        </div>
        <h4 className="group-title">Access rights</h4>
        {beyondHead.length > 0 && (
          <p className="inline-note">Note: this role can do things its head ({head!.name}) cannot: {beyondHead.map(labelOf).join(', ')}.</p>
        )}
        {catalog.map((m) => {
          const access = accessIn(m, perms);
          return (
            <div key={m.key} className="perm-module">
              <h4>
                <span>{m.name} <AccessCell access={access} /></span>
                {!permsLocked && (
                  <span className="small">
                    <button type="button" className="link" onClick={() => setModule(m, 'none')}>None</button>{' · '}
                    <button type="button" className="link" onClick={() => setModule(m, 'view')}>View only</button>{' · '}
                    <button type="button" className="link" onClick={() => setModule(m, 'full')}>Everything</button>
                  </span>
                )}
              </h4>
              {m.permissions.map((p) => (
                <label key={p.code} className="perm-row">
                  <input type="checkbox" checked={perms.has(p.code)} onChange={() => toggle(p.code)}
                    disabled={permsLocked || (!perms.has(p.code) && !can(p.code))} />
                  <span className={`level level-${p.level}`}>{LEVEL_LABEL[p.level]}</span>
                  <span>{p.label}<small>{p.description}{!can(p.code) && !permsLocked ? ' (you cannot give this: you do not have it yourself)' : ''}</small></span>
                </label>
              ))}
            </div>
          );
        })}
        <ErrorText error={error} />
        <div className="form-actions">
          {role && !role.system && !readOnly && <button type="button" className="secondary" onClick={remove}>Remove role</button>}
          {role && !readOnly && <button type="button" className="secondary" onClick={() => onCopy(role)}>Copy as a new role</button>}
          <button type="button" className="secondary" onClick={onClose}>{locked ? 'Close' : 'Cancel'}</button>
          {!locked && <button type="submit">{role ? 'Save role' : 'Add role'}</button>}
        </div>
      </form>
    </Panel>
  );
}

/** Each department with its head at the top and the roles reporting to it underneath. */
function OrgChart({ roles, catalog, manage, onOpen, onAddUnder }: {
  roles: Role[]; catalog: ModuleInfo[]; manage: boolean; onOpen: (r: Role) => void; onAddUnder: (r: Role) => void;
}) {
  const ids = new Set(roles.map((r) => r.id));
  const dept = (r: Role) => r.department ?? 'No department';
  const kids = (h: Role) => roles.filter((r) => r.reportsToId === h.id && dept(r) === dept(h));
  const departments = [...new Set(roles.map((r) => r.department ?? 'No department'))];
  const node = (r: Role, isHead: boolean) => (
    <div key={r.id} className={`org-node${isHead ? ' head' : ''}`}>
      <button type="button" className="link" onClick={() => onOpen(r)}>{r.name}</button>
      <span className="muted small"> · {r.users} {r.users === 1 ? 'person' : 'people'}{isHead ? ' · head' : ''}</span>
      {manage && <> <button type="button" className="link small" onClick={() => onAddUnder(r)}>+ add a role under</button></>}
      {r.description && <div className="small">{r.description}</div>}
      <div className="chips">
        {catalog.map((m) => ({ m, a: accessIn(m, r.permissions) })).filter(({ a }) => a !== 'none').map(({ m, a }) => (
          <span key={m.key} className="small">{m.name} <AccessCell access={a} /></span>
        ))}
      </div>
      {kids(r).length > 0 && <div className="org-kids">{kids(r).map((k) => node(k, false))}</div>}
    </div>
  );
  return (
    <>
      <p className="muted small">
        Each department has a head; the roles under it report up to it. Open a role to change its title, job description, department,
        who it reports to and what it can do in the system.
      </p>
      {departments.map((d) => {
        // Heads: roles in this department whose head is outside it (or who have none).
        const inDept = roles.filter((r) => (r.department ?? 'No department') === d);
        const tops = inDept.filter((r) => !r.reportsToId || !ids.has(r.reportsToId)
          || (roles.find((h) => h.id === r.reportsToId)?.department ?? 'No department') !== d);
        return (
          <div key={d} className="org-dept">
            <h3>{d}</h3>
            {tops.map((r) => node(r, !r.reportsToId))}
          </div>
        );
      })}
    </>
  );
}
