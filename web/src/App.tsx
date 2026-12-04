import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { api, ApiError, client, type LegalEntity, type Me } from './api';
import { useRoute } from './hooks';
import { SessionContext, type Session } from './session';
import { viewOnly, type ModuleInfo } from './permissions';
import { Overview } from './pages/Overview';
import { BillingPage } from './pages/Billing';
import { ImportPage, IMPORT_PERMISSIONS } from './pages/Import';
import { BillingBanner } from './billing/BillingBanner';
import { PlatformConsole } from './pages/Platform';
import { applyTheme, displayName, logoUrl, PoweredBy, rememberWorkspace, usePublicBranding, type Branding } from './branding';
import { AccountingPage } from './pages/accounting/AccountingPage';
import { SalesPage } from './pages/sales/SalesPage';
import { PurchasingPage } from './pages/purchasing/PurchasingPage';
import { IntercompanyPage } from './pages/intercompany/IntercompanyPage';
import { CommissionsPage } from './pages/commissions/CommissionsPage';
import { ProjectsPage } from './pages/projects/ProjectsPage';
import { InventoryPage } from './pages/inventory/InventoryPage';
import { PeoplePage } from './pages/people/PeoplePage';
import { ServicePage } from './pages/service/ServicePage';
import { EngineeringPage } from './pages/engineering/EngineeringPage';
import { Signup, useSignupOpen } from './pages/Signup';

const TOKEN_KEY = 'nexusprism.token';
const ENTITY_KEY = 'nexusprism.entity';

/** The portal's sections. A section shows only to users holding its permission (one of them, if separated by |). */
const SECTIONS: { key: string; label: string; permission?: string; render: (sub: string | undefined) => ReactNode }[] = [
  { key: 'overview', label: 'Overview', render: () => <Overview /> },
  { key: 'sales', label: 'Sales', permission: 'sales.read', render: (sub) => <SalesPage sub={sub} /> },
  { key: 'purchasing', label: 'Purchasing', permission: 'purchasing.read', render: (sub) => <PurchasingPage sub={sub} /> },
  { key: 'projects', label: 'Tenders & Projects', permission: 'projects.read', render: (sub) => <ProjectsPage sub={sub} /> },
  { key: 'service', label: 'Service', permission: 'service.read', render: (sub) => <ServicePage sub={sub} /> },
  { key: 'engineering', label: 'Engineering', permission: 'engineering.read', render: (sub) => <EngineeringPage sub={sub} /> },
  { key: 'inventory', label: 'Inventory', permission: 'inventory.read', render: (sub) => <InventoryPage sub={sub} /> },
  { key: 'people', label: 'People', render: (sub) => <PeoplePage sub={sub} /> },
  { key: 'commissions', label: 'Commissions', permission: 'commissions.read', render: (sub) => <CommissionsPage sub={sub} /> },
  { key: 'accounting', label: 'Accounting', permission: 'accounting.read', render: (sub) => <AccountingPage sub={sub} /> },
  { key: 'group', label: 'Group', permission: 'accounting.read', render: () => <IntercompanyPage /> },
  { key: 'import', label: 'Import', permission: IMPORT_PERMISSIONS, render: (sub) => <ImportPage sub={sub} /> },
  { key: 'billing', label: 'Billing', permission: 'billing.manage', render: () => <BillingPage /> },
];

export function App() {
  const [token, setToken] = useState<string | null>(() => sessionStorage.getItem(TOKEN_KEY));
  const [notice, setNotice] = useState<string | null>(null);

  const signOut = useCallback((reason?: string) => {
    sessionStorage.removeItem(TOKEN_KEY);
    setToken(null);
    setNotice(reason ?? null);
  }, []);

  const [signingUp, setSigningUp] = useState(() => window.location.hash.startsWith('#/signup'));
  // The platform operator's console, signed in with the operator key rather than a user.
  const [operator, setOperator] = useState(() => window.location.hash.startsWith('#/platform'));
  useEffect(() => {
    const onHash = () => setOperator(window.location.hash.startsWith('#/platform'));
    window.addEventListener('hashchange', onHash);
    return () => window.removeEventListener('hashchange', onHash);
  }, []);
  if (operator) return <PlatformConsole />;
  if (!token && signingUp) {
    return (
      <Signup
        onBack={() => { window.location.hash = ''; setSigningUp(false); }}
        onSignedIn={(t) => {
          sessionStorage.setItem(TOKEN_KEY, t);
          window.location.hash = '#/overview';
          setSigningUp(false);
          setToken(t);
        }}
      />
    );
  }
  if (!token) {
    return (
      <SignIn
        onSignUp={() => { window.location.hash = '#/signup'; setSigningUp(true); }}
        notice={notice}
        onSignedIn={(t) => {
          setNotice(null);
          sessionStorage.setItem(TOKEN_KEY, t);
          setToken(t);
        }}
      />
    );
  }
  return <Shell token={token} onSignOut={signOut} />;
}

/** The permissions a token was issued with; the server checks requests against these. */
function tokenPermissions(token: string): string[] | null {
  try {
    const payload = JSON.parse(atob(token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
    return Array.isArray(payload.perms) ? payload.perms : null;
  } catch {
    return null;
  }
}

function SignIn({ notice, onSignedIn, onSignUp }: { notice: string | null; onSignedIn: (token: string) => void; onSignUp: () => void }) {
  const signupOpen = useSignupOpen();
  const [brand, forget] = usePublicBranding();
  const [tenant, setTenant] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const workspace = brand?.slug ?? tenant.trim();

  useEffect(() => {
    document.title = brand ? `Sign in · ${displayName(brand, brand.name)}` : 'NexusPrism ERP';
  }, [brand]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const res = await api.login(workspace, email.trim(), password);
      rememberWorkspace(workspace.toLowerCase());
      onSignedIn(res.accessToken);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="card narrow">
      {brand?.hasLogo ? (
        <img className="login-logo brand-logo" src={logoUrl(brand)} alt={displayName(brand, brand.name)} />
      ) : brand ? (
        <h1 className="login-name">{displayName(brand, brand.name)}</h1>
      ) : (
        <img className="login-logo" src="/logo-full.png" alt="NexusPrism ERP — Manage your enterprise" />
      )}
      <form onSubmit={submit} className="stack">
        {notice && <p className="inline-note">{notice}</p>}
        {brand ? (
          <p className="signin-to">Sign in to <strong>{brand.name}</strong> <button type="button" className="link" onClick={forget}>Not your organisation?</button></p>
        ) : (
          <label>
            Organisation
            <input value={tenant} onChange={(e) => setTenant(e.target.value)} placeholder="Your organisation's workspace address" required />
          </label>
        )}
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
      {signupOpen && !brand && <p className="signup-link">New to NexusPrism? <button className="link" onClick={onSignUp}>Start a free trial</button></p>}
      <PoweredBy branding={brand} />
    </main>
  );
}

function Shell({ token, onSignOut }: { token: string; onSignOut: (reason?: string) => void }) {
  const http = useMemo(() => client(token), [token]);
  const [me, setMe] = useState<Me | null>(null);
  const [brand, setBrand] = useState<Branding | null>(null);

  // The workspace's own name, colour and logo; reloaded when an administrator changes them.
  useEffect(() => {
    const load = () => http.get<Branding>('/api/v1/branding').then((b) => {
      setBrand(b);
      applyTheme(b.primaryColor);
      document.title = displayName(b);
    }, () => undefined);
    load();
    window.addEventListener('branding-changed', load);
    return () => window.removeEventListener('branding-changed', load);
  }, [http]);
  const [catalog, setCatalog] = useState<ModuleInfo[]>([]);
  const [entities, setEntities] = useState<LegalEntity[]>([]);
  const [entityId, setEntityId] = useState<string | null>(() => localStorage.getItem(ENTITY_KEY));
  const [entitiesVersion, setEntitiesVersion] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [route, navigate] = useRoute();

  useEffect(() => {
    (async () => {
      try {
        const profile = await http.get<Me>('/api/v1/me');
        // Requests are checked against the permissions in the token, which are fixed at
        // sign-in. If the user's roles have changed since (e.g. an upgrade added new
        // permissions), start a fresh session rather than show screens that will be refused.
        const granted = tokenPermissions(token);
        if (granted && [...granted].sort().join() !== [...profile.permissions].sort().join()) {
          onSignOut('Your permissions have changed. Please sign in again.');
          return;
        }
        setMe(profile);
        setCatalog(await http.get<ModuleInfo[]>('/api/v1/permissions'));
        if (profile.permissions.includes('entities.read')) {
          setEntities(await http.get<LegalEntity[]>('/api/v1/legal-entities'));
        }
      } catch (err) {
        if (err instanceof ApiError && err.status === 401) onSignOut();
        else setError((err as Error).message);
      }
    })();
  }, [http, token, entitiesVersion, onSignOut]);

  const entity = entities.find((e) => e.id === entityId) ?? entities[0] ?? null;

  if (error) {
    return (
      <main className="card">
        <p className="error">{error}</p>
        <button onClick={() => onSignOut()}>Sign in again</button>
      </main>
    );
  }
  if (!me) return <main className="card">Loading…</main>;

  const can = (p: string) => me.permissions.includes(p);
  const session: Session = {
    api: http,
    me,
    entities,
    entity,
    can,
    catalog,
    refreshEntities: () => setEntitiesVersion((v) => v + 1),
  };
  const visible = SECTIONS.filter((s) => !s.permission || s.permission.split('|').some(can));
  const section = visible.find((s) => s.key === route[0]) ?? visible[0];
  const readOnly = (key: string) => viewOnly(catalog, key, me.permissions);

  return (
    <SessionContext.Provider value={session}>
      <div className="app">
        <header className="topbar">
          <div className="brand">
            {brand?.hasLogo ? <img className="brand-logo" src={logoUrl(brand)} alt="" /> : <img src="/logo-mark.png" alt="" />}
            <div>
              {!brand?.hasLogo && <h1>{brand?.appName ?? 'NEXUSPRISM ERP'}</h1>}
              <p>Signed in as {me.user.fullName}{brand?.hasLogo && brand.appName ? ` · ${brand.appName}` : ''}</p>
            </div>
          </div>
          <div className="topbar-actions">
            {entities.length > 0 && (
              <label className="entity-picker">
                Company
                <select
                  value={entity?.id ?? ''}
                  onChange={(e) => {
                    localStorage.setItem(ENTITY_KEY, e.target.value);
                    setEntityId(e.target.value);
                  }}
                >
                  {entities.map((e) => (
                    <option key={e.id} value={e.id}>
                      {e.name}
                    </option>
                  ))}
                </select>
              </label>
            )}
            {can('service.field') && <a className="button-link secondary" href="/field.html" title="The technicians' app for phones, works without signal">Field app</a>}
            <button className="secondary" onClick={() => onSignOut()}>
              Sign out
            </button>
          </div>
        </header>
        <nav className="mainnav">
          {visible.map((s) => (
            <a key={s.key} href={`#/${s.key}`} className={s === section ? 'active' : ''} title={readOnly(s.key) ? 'View only: you can look but not change anything here' : undefined}>
              {s.label}
              {readOnly(s.key) && <span className="nav-viewonly">view only</span>}
            </a>
          ))}
        </nav>
        <BillingBanner />
        <main className="content" key={`${section.key}-${entity?.id ?? ''}`}>
          {readOnly(section.key) && (
            <p className="viewonly-banner">
              <strong>View only.</strong> You can look at {section.label} but not change anything here{section.key === 'projects' && can('timesheets.record') ? ', apart from booking your own hours' : ''}. If you need to, ask an administrator to change your role.
            </p>
          )}
          {section.render(route[1])}
        </main>
      </div>
      <footer className="app-foot"><PoweredBy branding={brand} /></footer>
      <RouteFix route={route} navigate={navigate} />
    </SessionContext.Provider>
  );
}

/** Normalises an empty hash to the first section so links and reloads behave. */
function RouteFix({ route, navigate }: { route: string[]; navigate: (p: string) => void }) {
  useEffect(() => {
    if (route.length === 0) navigate('overview');
  }, [route, navigate]);
  return null;
}
