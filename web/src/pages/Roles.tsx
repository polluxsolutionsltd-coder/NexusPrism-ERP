import { useState, type FormEvent } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import { Empty, ErrorText, Panel } from '../components/ui';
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
  return (
    <section>
      <div className="panel-head">
        <h2>Roles and permissions</h2>
        {manage && !open && <button onClick={() => { setCopyOf(null); setOpen('new'); }}>New role</button>}
      </div>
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
          catalog={catalog}
          readOnly={!manage}
          onClose={() => setOpen(null)}
          onCopy={(r) => { setCopyOf(r); setOpen('new'); }}
          onSaved={() => { setOpen(null); roles.reload(); }}
        />
      )}
      <ErrorText error={roles.error} />
      {roles.data && roles.data.length === 0 && <Empty>No roles yet.</Empty>}
      {roles.data && roles.data.length > 0 && (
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

function RoleEditor({ role, copyOf, catalog, readOnly, onClose, onCopy, onSaved }: {
  role?: Role; copyOf?: Role; catalog: ModuleInfo[]; readOnly: boolean;
  onClose: () => void; onCopy: (r: Role) => void; onSaved: () => void;
}) {
  const { api, can } = useSession();
  const source = role ?? copyOf;
  const [name, setName] = useState(role?.name ?? (copyOf ? `${copyOf.name} (copy)` : ''));
  const [description, setDescription] = useState(source?.description ?? '');
  const [perms, setPerms] = useState<Set<string>>(new Set(source?.permissions ?? ['entities.read']));
  const [error, setError] = useState<string | null>(null);
  const locked = readOnly || role?.code === 'ADMIN';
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
    const body = { name: name.trim(), description: description.trim() || null, permissions: [...perms] };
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
        {role?.code === 'ADMIN' && <p className="inline-note">The group administrator can do everything, in every company. This role cannot be narrowed: give people a department role instead.</p>}
        {readOnly && role?.code !== 'ADMIN' && <p className="inline-note">Only administrators can change roles.</p>}
        <div className="grid-form">
          <label className="wide">Role name<input value={name} onChange={(e) => setName(e.target.value)} disabled={locked} required maxLength={80} /></label>
          {role && <label>Code<input value={role.code} disabled /></label>}
          <label className="full">What this role is for
            <textarea rows={2} value={description} onChange={(e) => setDescription(e.target.value)} disabled={locked} maxLength={500} placeholder="e.g. Site supervisors: run their projects, cannot approve or see finance" />
          </label>
        </div>
        {catalog.map((m) => {
          const access = accessIn(m, perms);
          return (
            <div key={m.key} className="perm-module">
              <h4>
                <span>{m.name} <AccessCell access={access} /></span>
                {!locked && (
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
                    disabled={locked || (!perms.has(p.code) && !can(p.code))} />
                  <span className={`level level-${p.level}`}>{LEVEL_LABEL[p.level]}</span>
                  <span>{p.label}<small>{p.description}{!can(p.code) && !locked ? ' (you cannot give this: you do not have it yourself)' : ''}</small></span>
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

/** What the signed-in person can do, by part of the ERP. */
export function MyAccess() {
  const { me, catalog } = useSession();
  const roleNames = me.user.roles.map((c) => c.charAt(0) + c.slice(1).toLowerCase().replaceAll('_', ' ')).join(', ');
  return (
    <section>
      <h2>Your access</h2>
      <p className="muted small">Your roles: {roleNames || 'none'}. This is what you can do in each part of the ERP.</p>
      <table>
        <thead><tr><th>Part of the ERP</th><th>Access</th><th>You can</th></tr></thead>
        <tbody>
          {catalog.map((m) => {
            const mine = m.permissions.filter((p) => me.permissions.includes(p.code));
            return (
              <tr key={m.key}>
                <td>{m.name}</td>
                <td><AccessCell access={accessIn(m, me.permissions)} /></td>
                <td className="small">{mine.length ? mine.map((p) => p.label).join(' · ') : <span className="muted">Nothing</span>}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </section>
  );
}
