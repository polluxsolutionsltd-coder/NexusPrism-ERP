import { useState, type FormEvent } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import type { UserSummary } from '../api';
import { Empty, ErrorText, Panel, StatusTag } from '../components/ui';

interface Role { id: string; code: string; name: string }

/** Anyone in the list can sign in with their email; admins add people, change roles, disable and reset passwords. */
export function Users() {
  const { api, can, me } = useSession();
  const manage = can('users.manage');
  const users = useLoad(() => api.get<UserSummary[]>('/api/v1/users'), []);
  const roles = useLoad(() => (can('roles.read') ? api.get<Role[]>('/api/v1/roles') : undefined), []);
  const [form, setForm] = useState<UserSummary | 'new' | null>(null);
  return (
    <section>
      <div className="panel-head">
        <h2>Users</h2>
        {manage && !form && <button onClick={() => setForm('new')}>Add user</button>}
      </div>
      <p className="muted small">
        Each person who signs in needs their own user, with their own email address.
        {manage && ' To give an employee a sign-in, add them here, then pick them under Sign-in on their employee record.'}
      </p>
      {form && (
        <UserForm
          user={form === 'new' ? undefined : form}
          roles={roles.data ?? []}
          self={form !== 'new' && form.id === me.user.id}
          onClose={() => setForm(null)}
          onSaved={() => { setForm(null); users.reload(); }}
        />
      )}
      <ErrorText error={users.error} />
      {users.data && users.data.length === 0 && <Empty>No users yet.</Empty>}
      {users.data && users.data.length > 0 && (
        <table className={manage ? 'clickable' : ''}>
          <thead><tr><th>Name</th><th>Email</th><th>Roles</th><th>Last signed in</th><th>Status</th></tr></thead>
          <tbody>
            {users.data.map((u) => (
              <tr key={u.id} onClick={manage ? () => setForm(u) : undefined} className={u.status === 'ACTIVE' ? '' : 'inactive'}>
                <td>{u.fullName}{u.id === me.user.id && <span className="muted small"> (you)</span>}</td><td>{u.email}</td>
                <td>{u.roles.map((r) => <span key={r} className={`tag ${r === 'ADMIN' ? 'tag-admin' : 'tag-viewer'}`}>{r}</span>)}</td>
                <td>{u.lastLoginAt ? new Date(u.lastLoginAt).toLocaleString() : 'Never'}</td>
                <td><StatusTag status={u.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

/** Adds a user, or edits one. Also used from the employee form to create a sign-in for an employee. */
export function UserForm({ user, roles, self, initial, onClose, onSaved }: {
  user?: UserSummary; roles: Role[]; self?: boolean;
  initial?: { fullName?: string; email?: string };
  onClose: () => void; onSaved: (u: UserSummary) => void;
}) {
  const { api } = useSession();
  const [fullName, setFullName] = useState(user?.fullName ?? initial?.fullName ?? '');
  const [email, setEmail] = useState(user?.email ?? initial?.email ?? '');
  const [password, setPassword] = useState('');
  const [picked, setPicked] = useState<string[]>(user?.roles ?? ['VIEWER']);
  const [status, setStatus] = useState(user?.status ?? 'ACTIVE');
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const roleList = roles.length ? roles : [{ id: 'ADMIN', code: 'ADMIN', name: 'Administrator' }, { id: 'VIEWER', code: 'VIEWER', name: 'Read-only viewer' }];
  const toggle = (code: string) => setPicked(picked.includes(code) ? picked.filter((c) => c !== code) : [...picked, code]);

  async function run(fn: () => Promise<UserSummary>) {
    setError(null);
    setNotice(null);
    try {
      onSaved(await fn());
    } catch (err) {
      setError((err as Error).message);
    }
  }
  function submit(e: FormEvent) {
    e.preventDefault();
    if (picked.length === 0) { setError('Pick at least one role'); return; }
    run(() => (user
      ? api.put<UserSummary>(`/api/v1/users/${user.id}`, { fullName: fullName.trim(), roles: picked, status })
      : api.post<UserSummary>('/api/v1/users', { fullName: fullName.trim(), email: email.trim(), password, roles: picked })));
  }
  async function resetPassword() {
    if (!user) return;
    setError(null);
    setNotice(null);
    try {
      await api.post(`/api/v1/users/${user.id}/password`, { password });
      setPassword('');
      setNotice(`Password changed. Give the new password to ${user.fullName}; they can sign in with it now.`);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title={user ? `Edit ${user.fullName}` : 'Add user'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Full name<input value={fullName} onChange={(e) => setFullName(e.target.value)} required /></label>
        <label className="wide">Email (used to sign in)
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} disabled={!!user} required />
        </label>
        {!user && (
          <label className="wide">Temporary password
            <input type="text" value={password} onChange={(e) => setPassword(e.target.value)} minLength={12} required autoComplete="new-password" placeholder="At least 12 characters" />
          </label>
        )}
        <fieldset className="full roles">
          <legend>Roles</legend>
          {roleList.map((r) => (
            <label key={r.code} className="check">
              <input type="checkbox" checked={picked.includes(r.code)} onChange={() => toggle(r.code)} disabled={self && r.code === 'ADMIN'} />
              {r.name} <span className="muted small">({r.code})</span>
            </label>
          ))}
          <p className="muted small">Administrators can do everything. Read-only viewers can look but not change anything. A change takes effect the next time the person signs in.</p>
        </fieldset>
        {user && (
          <label>Status
            <select value={status} onChange={(e) => setStatus(e.target.value)} disabled={self}>
              <option value="ACTIVE">Active</option><option value="DISABLED">Disabled (cannot sign in)</option>
            </select>
          </label>
        )}
        <ErrorText error={error} />
        {notice && <p className="muted">{notice}</p>}
        <div className="form-actions">
          <button type="button" className="secondary" onClick={onClose}>Cancel</button>
          <button type="submit">{user ? 'Save changes' : 'Add user'}</button>
        </div>
      </form>
      {user && (
        <form className="grid-form" onSubmit={(e) => { e.preventDefault(); resetPassword(); }}>
          <label className="wide">New password
            <input type="text" value={password} onChange={(e) => setPassword(e.target.value)} minLength={12} required autoComplete="new-password" placeholder="At least 12 characters" />
          </label>
          <div className="form-actions"><button type="submit" className="secondary">Reset password</button></div>
        </form>
      )}
    </Panel>
  );
}
