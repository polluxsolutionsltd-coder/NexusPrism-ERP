import { useEffect, useState, type FormEvent } from 'react';
import { api, type LegalEntity, type Me, type UserSummary } from './api';

const TOKEN_KEY = 'nexusprism.token';

export function App() {
  const [token, setToken] = useState<string | null>(() => sessionStorage.getItem(TOKEN_KEY));

  const signOut = () => {
    sessionStorage.removeItem(TOKEN_KEY);
    setToken(null);
  };

  if (!token) {
    return (
      <SignIn
        onSignedIn={(t) => {
          sessionStorage.setItem(TOKEN_KEY, t);
          setToken(t);
        }}
      />
    );
  }
  return <Overview token={token} onSignOut={signOut} />;
}

function SignIn({ onSignedIn }: { onSignedIn: (token: string) => void }) {
  const [tenant, setTenant] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const res = await api.login(tenant.trim(), email.trim(), password);
      onSignedIn(res.accessToken);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="card narrow">
      <img className="login-logo" src="/logo-full.png" alt="NexusPrism ERP — Manage your enterprise" />
      <form onSubmit={submit}>
        <label>
          Organisation
          <input value={tenant} onChange={(e) => setTenant(e.target.value)} placeholder="e.g. pollux-group" required />
        </label>
        <label>
          Email
          <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required />
        </label>
        <label>
          Password
          <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required />
        </label>
        {error && <p className="error">{error}</p>}
        <button type="submit" disabled={busy}>
          {busy ? 'Signing in…' : 'Sign in'}
        </button>
      </form>
      <p className="tagline">Pollux Solutions · Millenium Instrumentation</p>
    </main>
  );
}

function Overview({ token, onSignOut }: { token: string; onSignOut: () => void }) {
  const [me, setMe] = useState<Me | null>(null);
  const [entities, setEntities] = useState<LegalEntity[]>([]);
  const [users, setUsers] = useState<UserSummary[]>([]);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    (async () => {
      try {
        const profile = await api.me(token);
        setMe(profile);
        if (profile.permissions.includes('entities.read')) setEntities(await api.legalEntities(token));
        if (profile.permissions.includes('users.read')) setUsers(await api.users(token));
      } catch (err) {
        setError((err as Error).message);
      }
    })();
  }, [token]);

  if (error) {
    return (
      <main className="card">
        <p className="error">{error}</p>
        <button onClick={onSignOut}>Sign in again</button>
      </main>
    );
  }
  if (!me) return <main className="card">Loading…</main>;

  return (
    <main className="card">
      <header>
        <div className="brand">
          <img src="/logo-mark.png" alt="" />
          <div>
            <h1>NEXUSPRISM ERP</h1>
            <p>Signed in as {me.user.fullName}</p>
          </div>
        </div>
        <button className="secondary" onClick={onSignOut}>Sign out</button>
      </header>

      <section>
        <h2>Companies</h2>
        <table>
          <thead>
            <tr><th>Code</th><th>Name</th><th>Tax PIN</th><th>Currency</th><th>Country</th><th>Status</th></tr>
          </thead>
          <tbody>
            {entities.map((e) => (
              <tr key={e.id}>
                <td>{e.code}</td><td>{e.name}</td><td>{e.taxPin ?? '—'}</td><td>{e.baseCurrency}</td><td>{e.countryCode}</td><td><StatusTag status={e.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>

      <section>
        <h2>Users</h2>
        <table>
          <thead>
            <tr><th>Name</th><th>Email</th><th>Roles</th><th>Status</th></tr>
          </thead>
          <tbody>
            {users.map((u) => (
              <tr key={u.id}>
                <td>{u.fullName}</td><td>{u.email}</td><td>{u.roles.map((r) => <RoleTag key={r} role={r} />)}</td><td><StatusTag status={u.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>
    </main>
  );
}

function RoleTag({ role }: { role: string }) {
  return <span className={`tag ${role === 'ADMIN' ? 'tag-admin' : 'tag-viewer'}`}>{role}</span>;
}

function StatusTag({ status }: { status: string }) {
  return <span className={`tag ${status === 'ACTIVE' ? 'tag-active' : 'tag-other'}`}>{status}</span>;
}
