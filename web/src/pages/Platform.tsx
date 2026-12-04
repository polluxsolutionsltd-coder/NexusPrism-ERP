import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api';
import { money, today } from '../format';
import { AmountInput } from '../components/AmountInput';
import { Empty, ErrorText, Panel, StatusTag, Tabs } from '../components/ui';
import { INVOICE_STATUS, LICENCE_STATE, limit, type Licence, type LicenceStatus, type Plan, type SubscriptionInvoice } from '../billing/types';

const KEY = 'nexusprism.platformKey';

interface Workspace {
  id: string;
  slug: string;
  name: string;
  countryCode: string;
  status: string;
  signupSource: string;
  contactEmail: string | null;
  trialEndsAt: string | null;
  createdAt: string;
  users: number;
  companies: number;
  lastSignIn: string | null;
  planCode: string;
  billingCycle: 'MONTHLY' | 'ANNUAL';
  subscriptionStatus: string;
  paidUntil: string | null;
  customDomain: string | null;
}

interface TenantInvoice {
  tenantId: string;
  tenantName: string;
  tenantSlug: string;
  invoice: SubscriptionInvoice;
}

async function call<T>(key: string, path: string, method = 'GET', body?: unknown): Promise<T> {
  const res = await fetch(path, {
    method,
    headers: { 'X-Platform-Admin-Key': key, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  if (!res.ok) {
    const problem = await res.json().catch(() => null);
    throw new ApiError(res.status, res.status === 401 ? 'That key was not accepted.' : problem?.detail ?? `Request failed (${res.status})`);
  }
  const text = await res.text();
  return (text ? JSON.parse(text) : null) as T;
}

const date = (d: string | null) => (d ? new Date(d).toLocaleDateString() : '—');

interface IssuedLicence extends Omit<Licence, 'id'> {
  id: string;
  notes: string;
  licence: string;
}

interface IssuedList {
  canIssue: boolean;
  licences: IssuedLicence[];
}

function download(name: string, text: string) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([text + '\n'], { type: 'text/plain' }));
  a.download = name;
  a.click();
  URL.revokeObjectURL(a.href);
}

const fileName = (customer: string) => `${customer.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')}.licence`;

function LicenceDetails({ l }: { l: Licence }) {
  return (
    <table className="details">
      <tbody>
        <tr><th>Licensed to</th><td><strong>{l.customer}</strong></td></tr>
        <tr><th>Edition</th><td>{l.plan}</td></tr>
        <tr><th>Valid until</th><td>{date(l.expiresOn)} (then {l.graceDays} days' grace, then read-only)</td></tr>
        <tr><th>Users per workspace</th><td>{l.maxUsers ?? 'No limit'}</td></tr>
        <tr><th>Companies per workspace</th><td>{l.maxCompanies ?? 'No limit'}</td></tr>
        <tr><th>Workspaces</th><td>{l.maxWorkspaces}</td></tr>
        <tr><th>White-label</th><td>{l.whiteLabel ? 'Yes' : 'No'}</td></tr>
        <tr><th>Support and updates until</th><td>{l.supportUntil ? date(l.supportUntil) : 'Not included'}</td></tr>
        <tr><th>Licence number</th><td className="muted small">{l.id}</td></tr>
      </tbody>
    </table>
  );
}

/** On-premise: this installation's licence, and installing a new key from Pollux. */
function InstalledLicence({ status, run }: { status: LicenceStatus; run: Run }) {
  const [text, setText] = useState('');
  const [preview, setPreview] = useState<Licence | null>(null);
  const { error, busy, act } = useAction();
  const key = sessionStorage.getItem(KEY) ?? '';
  async function check(e: FormEvent) {
    e.preventDefault();
    await act(async () => setPreview(await call<Licence>(key, '/api/v1/platform/licence/check', 'POST', { licence: text })));
  }
  async function install() {
    if (await act(() => run('/api/v1/platform/licence', 'PUT', { licence: text }))) {
      setText('');
      setPreview(null);
    }
  }
  return (
    <section>
      <h2>This installation's licence</h2>
      <p>
        <span className={`tag ${status.readOnly ? 'tone-bad' : status.state === 'LICENSED' ? 'tone-good' : 'tone-info'}`}>{LICENCE_STATE[status.state]}</span>
        {status.daysLeft !== null && <span className="muted small"> {status.daysLeft >= 0 ? `${status.daysLeft} days left` : `${-status.daysLeft} days past the end date`}</span>}
      </p>
      {status.problem && <p className="error">{status.problem}</p>}
      {status.licence && <LicenceDetails l={status.licence} />}
      {status.source && status.source !== 'database' && (
        <p className="muted small">This licence comes from the server's {status.source === 'file' ? 'licence file' : 'NEXUSPRISM_LICENCE setting'}. A key installed here takes its place.</p>
      )}
      <h3>Install a licence key</h3>
      <p className="muted small">Paste the licence key from Pollux, as received. It takes effect straight away for every workspace; no restart needed.</p>
      <form className="stack" onSubmit={check}>
        <textarea className="licence-input" value={text} placeholder="NPLIC1.…" onChange={(e) => { setText(e.target.value); setPreview(null); }} required />
        <ErrorText error={error} />
        {preview ? (
          <>
            <p className="ok-text">This key is genuine. It grants:</p>
            <LicenceDetails l={preview} />
            <p><button type="button" disabled={busy} onClick={install}>Install this licence</button></p>
          </>
        ) : <p><button type="submit" disabled={busy || !text.trim()}>Check the key</button></p>}
      </form>
    </section>
  );
}

/** Pollux's own service: issuing licence keys to on-premise customers, and the register of those issued. */
function IssueLicences({ list, run }: { list: IssuedLicence[]; run: Run }) {
  const nextYear = new Date(Date.now() + 365 * 86_400_000).toISOString().slice(0, 10);
  const blank = { customer: '', plan: 'Enterprise', maxUsers: '', maxCompanies: '', maxWorkspaces: '1', whiteLabel: false,
    expiresOn: nextYear, graceDays: '14', supportUntil: nextYear, notes: '' };
  const [f, setF] = useState(blank);
  const [shown, setShown] = useState<IssuedLicence | null>(null);
  const [copied, setCopied] = useState(false);
  const { error, busy, act } = useAction();
  const key = sessionStorage.getItem(KEY) ?? '';
  const n = (v: string) => (v.trim() === '' ? null : Number(v));
  async function submit(e: FormEvent) {
    e.preventDefault();
    await act(async () => {
      const made = await call<IssuedLicence>(key, '/api/v1/platform/licences', 'POST', {
        ...f, maxUsers: n(f.maxUsers), maxCompanies: n(f.maxCompanies), maxWorkspaces: n(f.maxWorkspaces),
        graceDays: n(f.graceDays), supportUntil: f.supportUntil || null,
      });
      setShown(made);
      setF(blank);
      await run('/api/v1/platform/licences', 'GET');
    });
  }
  const copy = (text: string) => navigator.clipboard?.writeText(text).then(() => { setCopied(true); setTimeout(() => setCopied(false), 1500); });
  const fromRow = (l: IssuedLicence) => setF({
    customer: l.customer, plan: l.plan, maxUsers: l.maxUsers?.toString() ?? '', maxCompanies: l.maxCompanies?.toString() ?? '',
    maxWorkspaces: String(l.maxWorkspaces), whiteLabel: l.whiteLabel, expiresOn: nextYear, graceDays: String(l.graceDays),
    supportUntil: nextYear, notes: `Renewal of ${l.id.slice(0, 8)}`,
  });
  return (
    <section>
      <h2>Issue licences</h2>
      <p className="muted small">
        Licence keys for customers who run NexusPrism on their own servers. Send the key to the customer's IT team; they
        install it in their operator console. A key cannot be changed without breaking it, so for more users or a new end date, issue a new one.
      </p>
      {shown && (
        <Panel title={`Licence for ${shown.customer}`} onClose={() => setShown(null)}>
          <div className="licence-key">{shown.licence}</div>
          <p>
            <button type="button" onClick={() => copy(shown.licence)}>{copied ? 'Copied' : 'Copy the key'}</button>{' '}
            <button type="button" className="secondary" onClick={() => download(fileName(shown.customer), shown.licence)}>Download as a file</button>
          </p>
        </Panel>
      )}
      <form className="grid-form" onSubmit={submit}>
        <label>Customer<input value={f.customer} required maxLength={120} onChange={(e) => setF({ ...f, customer: e.target.value })} /></label>
        <label>Edition<input value={f.plan} required maxLength={60} onChange={(e) => setF({ ...f, plan: e.target.value })} /></label>
        <label>Users per workspace (blank: no limit)<input type="number" min={1} value={f.maxUsers} onChange={(e) => setF({ ...f, maxUsers: e.target.value })} /></label>
        <label>Companies per workspace (blank: no limit)<input type="number" min={1} value={f.maxCompanies} onChange={(e) => setF({ ...f, maxCompanies: e.target.value })} /></label>
        <label>Workspaces<input type="number" min={1} required value={f.maxWorkspaces} onChange={(e) => setF({ ...f, maxWorkspaces: e.target.value })} /></label>
        <label>Valid until<input type="date" required min={today()} value={f.expiresOn} onChange={(e) => setF({ ...f, expiresOn: e.target.value })} /></label>
        <label>Grace days after expiry<input type="number" min={0} max={90} required value={f.graceDays} onChange={(e) => setF({ ...f, graceDays: e.target.value })} /></label>
        <label>Support and updates until (blank: not included)<input type="date" value={f.supportUntil} onChange={(e) => setF({ ...f, supportUntil: e.target.value })} /></label>
        <label className="check"><input type="checkbox" checked={f.whiteLabel} onChange={(e) => setF({ ...f, whiteLabel: e.target.checked })} /> White-label (may hide “Powered by NexusPrism ERP”)</label>
        <label className="wide">Notes (only for you)<input value={f.notes} maxLength={500} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Issue the licence</button></div>
      </form>
      <h3>Issued</h3>
      {list.length === 0 ? <Empty>No licences issued yet.</Empty> : (
        <table>
          <thead><tr><th>Customer</th><th>Edition</th><th>Users</th><th>Issued</th><th>Valid until</th><th>Support until</th><th>Notes</th><th /></tr></thead>
          <tbody>
            {list.map((l) => {
              const ended = l.expiresOn < today();
              return (
                <tr key={l.id} className={ended ? 'inactive' : ''}>
                  <td><strong>{l.customer}</strong><br /><span className="muted small">{l.id.slice(0, 8)}</span></td>
                  <td>{l.plan}{l.whiteLabel ? ' · white-label' : ''}</td>
                  <td>{l.maxUsers ?? 'No limit'}</td>
                  <td>{date(l.issuedOn)}</td>
                  <td>{date(l.expiresOn)}{ended && <span className="muted small"> (ended)</span>}</td>
                  <td>{date(l.supportUntil)}</td>
                  <td className="muted small">{l.notes}</td>
                  <td className="row-actions">
                    <button className="link" onClick={() => setShown(l)}>Key</button>
                    <button className="link" onClick={() => fromRow(l)}>Renew</button>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}

/** The platform operator's console: every workspace, payments to confirm, and the plan catalogue. */
export function PlatformConsole() {
  const [key, setKey] = useState<string | null>(() => sessionStorage.getItem(KEY));
  const [tab, setTab] = useState('workspaces');
  const [workspaces, setWorkspaces] = useState<Workspace[] | null>(null);
  const [invoices, setInvoices] = useState<TenantInvoice[] | null>(null);
  const [plans, setPlans] = useState<Plan[] | null>(null);
  const [licence, setLicence] = useState<LicenceStatus | null>(null);
  const [issued, setIssued] = useState<IssuedList | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (k: string) => {
    try {
      const [w, i, p, l, r] = await Promise.all([
        call<Workspace[]>(k, '/api/v1/platform/tenants'),
        call<TenantInvoice[]>(k, '/api/v1/platform/invoices'),
        call<Plan[]>(k, '/api/v1/platform/plans'),
        call<LicenceStatus>(k, '/api/v1/platform/licence'),
        call<IssuedList>(k, '/api/v1/platform/licences'),
      ]);
      setWorkspaces(w);
      setInvoices(i);
      setPlans(p);
      setLicence(l);
      setIssued(r);
      setError(null);
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        sessionStorage.removeItem(KEY);
        setKey(null);
      }
      setError((e as Error).message);
    }
  }, []);

  useEffect(() => {
    if (key) load(key);
  }, [key, load]);

  if (!key) return <KeyForm error={error} onKey={(k) => { sessionStorage.setItem(KEY, k); setKey(k); }} />;
  const run = (path: string, method = 'POST', body?: unknown) => call(key, path, method, body).then(() => load(key));
  const waiting = invoices?.filter((i) => i.invoice.status === 'ISSUED') ?? [];
  const onPremise = licence?.mode === 'ON_PREMISE';
  const tabs: [string, string][] = [['workspaces', `Workspaces${workspaces ? ` (${workspaces.length})` : ''}`]];
  if (onPremise) {
    tabs.push(['licence', 'Licence']);
  } else {
    tabs.push(['payments', `Payments to confirm${waiting.length ? ` (${waiting.length})` : ''}`], ['invoices', 'All invoices'], ['plans', 'Plans']);
  }
  if (issued?.canIssue) tabs.push(['issue', `Issue licences${issued.licences.length ? ` (${issued.licences.length})` : ''}`]);

  return (
    <div className="app">
      <header className="topbar">
        <div className="brand">
          <img src="/logo-mark.png" alt="" />
          <div><h1>NEXUSPRISM ERP</h1><p>Operator console</p></div>
        </div>
        <div className="topbar-actions">
          <button className="secondary" onClick={() => { sessionStorage.removeItem(KEY); setKey(null); window.location.hash = ''; }}>Leave</button>
        </div>
      </header>
      <main className="content">
        <Tabs tabs={tabs} active={tab} onSelect={setTab} />
        <ErrorText error={error} />
        {onPremise && licence && tab !== 'licence' && licence.state !== 'LICENSED' && (
          <p className={`billing-banner${licence.readOnly ? ' blocked' : ''}`}>
            Licence: {LICENCE_STATE[licence.state]}. <button className="link" onClick={() => setTab('licence')}>Install a licence key</button>
          </p>
        )}
        {tab === 'licence' && licence && <InstalledLicence status={licence} run={run} />}
        {tab === 'issue' && issued && <IssueLicences list={issued.licences} run={run} />}
        {tab === 'workspaces' && workspaces && plans && <Workspaces list={workspaces} plans={plans} run={run} onPremise={onPremise} />}
        {tab === 'payments' && <Invoices list={waiting} run={run} confirm />}
        {tab === 'invoices' && invoices && <Invoices list={invoices} run={run} />}
        {tab === 'plans' && plans && <Plans list={plans} run={run} />}
      </main>
    </div>
  );
}

function KeyForm({ error, onKey }: { error: string | null; onKey: (k: string) => void }) {
  const [k, setK] = useState('');
  return (
    <main className="card narrow">
      <img className="login-logo" src="/logo-full.png" alt="NexusPrism ERP" />
      <form className="stack" onSubmit={(e) => { e.preventDefault(); onKey(k.trim()); }}>
        <p className="muted small">Operator console. Enter the platform admin key set on the server (PLATFORM_ADMIN_KEY).</p>
        <label>Platform admin key<input type="password" value={k} onChange={(e) => setK(e.target.value)} required autoFocus /></label>
        <ErrorText error={error} />
        <button type="submit">Open the console</button>
      </form>
    </main>
  );
}

type Run = (path: string, method?: string, body?: unknown) => Promise<unknown>;

function useAction() {
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const act = async (f: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await f();
      return true;
    } catch (e) {
      setError((e as Error).message);
      return false;
    } finally {
      setBusy(false);
    }
  };
  return { error, busy, act };
}

function subscriptionLine(w: Workspace) {
  switch (w.subscriptionStatus) {
    case 'TRIAL': return `Trial to ${date(w.trialEndsAt)}`;
    case 'ACTIVE': return w.paidUntil ? `Paid to ${date(w.paidUntil)}` : 'Paid';
    case 'CANCELLED': return 'Cancelled';
    default: return 'Complimentary';
  }
}

function Workspaces({ list, plans, run, onPremise }: { list: Workspace[]; plans: Plan[]; run: Run; onPremise: boolean }) {
  const [editing, setEditing] = useState<Workspace | null>(null);
  const [domainFor, setDomainFor] = useState<Workspace | null>(null);
  const [adding, setAdding] = useState(false);
  const { error, busy, act } = useAction();
  return (
    <section>
      {adding
        ? <NewWorkspace run={run} onClose={() => setAdding(false)} />
        : <p><button onClick={() => setAdding(true)}>New workspace</button></p>}
      {editing && <SubscriptionForm w={editing} plans={plans} run={run} onClose={() => setEditing(null)} />}
      {domainFor && <DomainForm w={domainFor} run={run} onClose={() => setDomainFor(null)} />}
      <ErrorText error={error} />
      <table>
        <thead><tr><th>Workspace</th><th>Country</th><th>Plan</th><th>Subscription</th><th className="num">Users</th><th className="num">Companies</th><th>Last sign-in</th><th>Status</th><th /></tr></thead>
        <tbody>
          {list.map((w) => (
            <tr key={w.id} className={w.status === 'ACTIVE' ? '' : 'inactive'}>
              <td><strong>{w.name}</strong><br /><span className="muted small">{w.slug}{w.contactEmail ? ` · ${w.contactEmail}` : ''}{w.signupSource === 'SELF' ? ' · signed up' : ''}</span>{w.customDomain && <><br /><span className="muted small">🌐 {w.customDomain}</span></>}</td>
              <td>{w.countryCode}</td>
              <td>{onPremise ? 'Licence' : `${plans.find((p) => p.code === w.planCode)?.name ?? w.planCode} · ${w.billingCycle === 'ANNUAL' ? 'yearly' : 'monthly'}`}</td>
              <td>{onPremise ? '—' : subscriptionLine(w)}</td>
              <td className="num">{w.users}</td>
              <td className="num">{w.companies}</td>
              <td>{w.lastSignIn ? date(w.lastSignIn) : 'Never'}</td>
              <td><StatusTag status={w.status} /></td>
              <td className="row-actions">
                {!onPremise && <button className="link" onClick={() => setEditing(w)}>Subscription</button>}
                <button className="link" onClick={() => setDomainFor(w)}>Domain</button>
                <button className="link" disabled={busy} onClick={() => act(() => run(`/api/v1/platform/tenants/${w.id}/${w.status === 'ACTIVE' ? 'suspend' : 'activate'}`))}>
                  {w.status === 'ACTIVE' ? 'Suspend' : 'Reactivate'}
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

/** Sets up a workspace with its first company and administrator. */
function NewWorkspace({ run, onClose }: { run: Run; onClose: () => void }) {
  const [countries, setCountries] = useState<{ code: string; name: string; defaultCurrency: string | null }[]>([]);
  const [f, setF] = useState({ name: '', slug: '', countryCode: 'KE', baseCurrency: 'KES', fiscalYearStartMonth: 1,
    companyCode: 'MAIN', companyName: '', taxPin: '', adminName: '', adminEmail: '', adminPassword: '' });
  const [slugTouched, setSlugTouched] = useState(false);
  const { error, busy, act } = useAction();
  useEffect(() => {
    fetch('/api/v1/signup').then((r) => r.json()).then((s) => setCountries(s.countries ?? [])).catch(() => undefined);
  }, []);
  const slugFrom = (name: string) => name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40);
  async function submit(e: FormEvent) {
    e.preventDefault();
    const ok = await act(() => run('/api/v1/platform/tenants', 'POST', {
      slug: f.slug, name: f.name.trim(), baseCurrency: f.baseCurrency, countryCode: f.countryCode,
      fiscalYearStartMonth: f.fiscalYearStartMonth,
      legalEntity: { code: f.companyCode, name: (f.companyName || f.name).trim(), taxPin: f.taxPin.trim() || null },
      admin: { email: f.adminEmail.trim(), fullName: f.adminName.trim(), password: f.adminPassword },
    }));
    if (ok) onClose();
  }
  return (
    <Panel title="New workspace" onClose={onClose}>
      <p className="muted small">A workspace is one organisation's own ERP: its companies, people and data, kept apart from every other.</p>
      <form className="grid-form" onSubmit={submit}>
        <label>Organisation name<input value={f.name} required onChange={(e) => setF({ ...f, name: e.target.value, slug: slugTouched ? f.slug : slugFrom(e.target.value) })} /></label>
        <label>Workspace address (used to sign in)<input value={f.slug} required pattern="[a-z0-9][a-z0-9-]{1,62}" onChange={(e) => { setSlugTouched(true); setF({ ...f, slug: e.target.value.toLowerCase() }); }} /></label>
        <label>Country<select value={f.countryCode} onChange={(e) => {
          const c = countries.find((x) => x.code === e.target.value);
          setF({ ...f, countryCode: e.target.value, baseCurrency: c?.defaultCurrency ?? f.baseCurrency });
        }}>{(countries.length ? countries : [{ code: 'KE', name: 'Kenya', defaultCurrency: 'KES' }]).map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}</select></label>
        <label>Currency<input value={f.baseCurrency} maxLength={3} required onChange={(e) => setF({ ...f, baseCurrency: e.target.value.toUpperCase() })} /></label>
        <label>Financial year starts<select value={f.fiscalYearStartMonth} onChange={(e) => setF({ ...f, fiscalYearStartMonth: Number(e.target.value) })}>
          {Array.from({ length: 12 }, (_, i) => <option key={i + 1} value={i + 1}>{new Date(2000, i, 1).toLocaleString(undefined, { month: 'long' })}</option>)}
        </select></label>
        <label>First company's code<input value={f.companyCode} required pattern="[A-Za-z0-9_-]{2,20}" onChange={(e) => setF({ ...f, companyCode: e.target.value.toUpperCase() })} /></label>
        <label>First company's legal name<input value={f.companyName} placeholder={f.name} onChange={(e) => setF({ ...f, companyName: e.target.value })} /></label>
        <label>Tax number (optional)<input value={f.taxPin} onChange={(e) => setF({ ...f, taxPin: e.target.value.toUpperCase() })} /></label>
        <label>Administrator's name<input value={f.adminName} required onChange={(e) => setF({ ...f, adminName: e.target.value })} /></label>
        <label>Administrator's email<input type="email" value={f.adminEmail} required onChange={(e) => setF({ ...f, adminEmail: e.target.value })} /></label>
        <label>Administrator's password (at least 12 characters)<input type="password" value={f.adminPassword} minLength={12} required onChange={(e) => setF({ ...f, adminPassword: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Create the workspace</button></div>
      </form>
    </Panel>
  );
}

/** A workspace's own web address. The domain must also be added on the host and in DNS. */
function DomainForm({ w, run, onClose }: { w: Workspace; run: Run; onClose: () => void }) {
  const [domain, setDomain] = useState(w.customDomain ?? '');
  const { error, busy, act } = useAction();
  async function submit(e: FormEvent) {
    e.preventDefault();
    const ok = await act(() => run(`/api/v1/platform/tenants/${w.id}/domain`, 'PUT', { domain: domain.trim().toLowerCase() || null }));
    if (ok) onClose();
  }
  return (
    <Panel title={`Web address: ${w.name}`} onClose={onClose}>
      <p className="muted small">
        Opening the ERP on this address shows the workspace's own sign-in page. Add the domain to the web service on Render,
        and ask the customer to point a CNAME record at it, before you give them the address. Leave blank to remove it.
      </p>
      <form className="grid-form" onSubmit={submit}>
        <label className="wide">Domain<input value={domain} placeholder="erp.example.com" onChange={(e) => setDomain(e.target.value)} /></label>
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Save</button></div>
      </form>
    </Panel>
  );
}

function SubscriptionForm({ w, plans, run, onClose }: { w: Workspace; plans: Plan[]; run: Run; onClose: () => void }) {
  const [f, setF] = useState({ planCode: w.planCode, billingCycle: w.billingCycle, status: w.subscriptionStatus,
    paidUntil: w.paidUntil ?? '', trialEndsAt: w.trialEndsAt ? w.trialEndsAt.slice(0, 10) : '' });
  const { error, busy, act } = useAction();
  async function submit(e: FormEvent) {
    e.preventDefault();
    const ok = await act(() => run(`/api/v1/platform/tenants/${w.id}/subscription`, 'PUT', {
      ...f, paidUntil: f.paidUntil || null, trialEndsAt: f.trialEndsAt ? `${f.trialEndsAt}T23:59:59Z` : null,
    }));
    if (ok) onClose();
  }
  return (
    <Panel title={`Subscription: ${w.name}`} onClose={onClose}>
      <p className="muted small">For a free month, a longer trial, or a cancellation. Paying an invoice sets this for you.</p>
      <form className="grid-form" onSubmit={submit}>
        <label>Plan<select value={f.planCode} onChange={(e) => setF({ ...f, planCode: e.target.value })}>{plans.map((p) => <option key={p.code} value={p.code}>{p.name}</option>)}</select></label>
        <label>Billed<select value={f.billingCycle} onChange={(e) => setF({ ...f, billingCycle: e.target.value as Workspace['billingCycle'] })}><option value="MONTHLY">Monthly</option><option value="ANNUAL">Yearly</option></select></label>
        <label>Subscription<select value={f.status} onChange={(e) => setF({ ...f, status: e.target.value })}>
          <option value="TRIAL">Free trial</option><option value="ACTIVE">Paid</option><option value="COMPLIMENTARY">Complimentary (never billed)</option><option value="CANCELLED">Cancelled (read-only)</option>
        </select></label>
        {f.status === 'TRIAL' && <label>Trial ends<input type="date" value={f.trialEndsAt} onChange={(e) => setF({ ...f, trialEndsAt: e.target.value })} /></label>}
        {f.status === 'ACTIVE' && <label>Paid until<input type="date" value={f.paidUntil} onChange={(e) => setF({ ...f, paidUntil: e.target.value })} /></label>}
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Save</button></div>
      </form>
    </Panel>
  );
}

function Invoices({ list, run, confirm = false }: { list: TenantInvoice[]; run: Run; confirm?: boolean }) {
  const [paying, setPaying] = useState<TenantInvoice | null>(null);
  const { error, busy, act } = useAction();
  if (list.length === 0) return <Empty>{confirm ? 'No payments waiting to be confirmed.' : 'No invoices yet.'}</Empty>;
  return (
    <section>
      {confirm && <p className="muted small">Check your bank or M-Pesa statement for the invoice number, then confirm the payment. The workspace moves to its plan and is paid up to the end of the period at once.</p>}
      {paying && <PaymentForm t={paying} run={run} onClose={() => setPaying(null)} />}
      <ErrorText error={error} />
      <table>
        <thead><tr><th>Number</th><th>Workspace</th><th>Plan</th><th>Period</th><th className="num">Amount</th><th>Due</th><th>Status</th><th /></tr></thead>
        <tbody>
          {list.map((t) => {
            const i = t.invoice;
            return (
              <tr key={i.id} className={i.status === 'VOID' ? 'inactive' : ''}>
                <td>{i.number}</td>
                <td>{t.tenantName}<br /><span className="muted small">{t.tenantSlug}</span></td>
                <td>{i.planName} · {i.billingCycle === 'ANNUAL' ? 'yearly' : 'monthly'}</td>
                <td>{date(i.periodStart)} – {date(i.periodEnd)}</td>
                <td className="num">{i.currency} {money(i.amount)}</td>
                <td>{date(i.dueDate)}</td>
                <td><StatusTag status={INVOICE_STATUS[i.status]} />{i.paidAt && <span className="muted small"> {i.paymentMethod} {i.paymentReference}</span>}</td>
                <td className="row-actions">
                  {i.status === 'ISSUED' && <>
                    <button onClick={() => setPaying(t)}>Confirm payment</button>
                    <button className="link" disabled={busy} onClick={() => act(() => run(`/api/v1/platform/tenants/${t.tenantId}/invoices/${i.id}/void`))}>Cancel</button>
                  </>}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </section>
  );
}

function PaymentForm({ t, run, onClose }: { t: TenantInvoice; run: Run; onClose: () => void }) {
  const [f, setF] = useState({ method: 'M-Pesa', reference: '', paidOn: today() });
  const { error, busy, act } = useAction();
  async function submit(e: FormEvent) {
    e.preventDefault();
    const ok = await act(() => run(`/api/v1/platform/tenants/${t.tenantId}/invoices/${t.invoice.id}/paid`, 'POST', f));
    if (ok) onClose();
  }
  return (
    <Panel title={`Confirm payment of ${t.invoice.number}: ${t.invoice.currency} ${money(t.invoice.amount)} from ${t.tenantName}`} onClose={onClose}>
      <form className="grid-form" onSubmit={submit}>
        <label>Paid by<select value={f.method} onChange={(e) => setF({ ...f, method: e.target.value })}>
          <option>M-Pesa</option><option>Bank transfer</option><option>Cheque</option><option>Cash</option><option>Card</option><option>Other</option>
        </select></label>
        <label>Reference (M-Pesa code, bank reference)<input value={f.reference} onChange={(e) => setF({ ...f, reference: e.target.value.toUpperCase() })} /></label>
        <label>Paid on<input type="date" value={f.paidOn} onChange={(e) => setF({ ...f, paidOn: e.target.value })} required /></label>
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Confirm payment</button></div>
      </form>
    </Panel>
  );
}

function Plans({ list, run }: { list: Plan[]; run: Run }) {
  const [editing, setEditing] = useState<Plan | 'new' | null>(null);
  return (
    <section>
      <div className="panel-head">
        <p className="muted small">A price change applies to invoices issued from now on. A plan that is not offered stays on workspaces that already have it.</p>
        {!editing && <button onClick={() => setEditing('new')}>New plan</button>}
      </div>
      {editing && <PlanForm plan={editing === 'new' ? undefined : editing} run={run} onClose={() => setEditing(null)} />}
      <table className="clickable">
        <thead><tr><th>Plan</th><th className="num">Monthly</th><th className="num">Yearly</th><th>Users</th><th>Companies</th><th>White-label</th><th>Offered</th></tr></thead>
        <tbody>
          {list.map((p) => (
            <tr key={p.code} onClick={() => setEditing(p)} className={p.active ? '' : 'inactive'}>
              <td><strong>{p.name}</strong> <span className="muted small">{p.code}</span><br /><span className="muted small">{p.description}</span></td>
              <td className="num">{p.currency} {money(p.monthlyPrice)}</td>
              <td className="num">{p.currency} {money(p.annualPrice)}</td>
              <td>{limit(p.maxUsers, 'user', 'users')}</td>
              <td>{limit(p.maxCompanies, 'company', 'companies')}</td>
              <td>{p.whiteLabel ? 'Yes' : 'No'}</td>
              <td>{p.active ? 'Yes' : 'No'}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

function PlanForm({ plan, run, onClose }: { plan?: Plan; run: Run; onClose: () => void }) {
  const [f, setF] = useState({
    code: plan?.code ?? '', name: plan?.name ?? '', description: plan?.description ?? '', currency: plan?.currency ?? 'KES',
    monthlyPrice: plan ? String(plan.monthlyPrice) : '', annualPrice: plan ? String(plan.annualPrice) : '',
    maxUsers: plan?.maxUsers?.toString() ?? '', maxCompanies: plan?.maxCompanies?.toString() ?? '',
    active: plan?.active ?? true, sortOrder: plan?.sortOrder ?? 10, whiteLabel: plan?.whiteLabel ?? false,
  });
  const { error, busy, act } = useAction();
  const n = (v: string) => (v.trim() === '' ? null : Number(v.replace(/,/g, '')));
  async function submit(e: FormEvent) {
    e.preventDefault();
    const ok = await act(() => run(`/api/v1/platform/plans/${f.code.trim().toUpperCase()}`, 'PUT', {
      name: f.name, description: f.description, currency: f.currency, monthlyPrice: n(f.monthlyPrice), annualPrice: n(f.annualPrice),
      maxUsers: n(f.maxUsers), maxCompanies: n(f.maxCompanies), active: f.active, sortOrder: f.sortOrder, whiteLabel: f.whiteLabel,
    }));
    if (ok) onClose();
  }
  return (
    <Panel title={plan ? `Plan: ${plan.name}` : 'New plan'} onClose={onClose}>
      <form className="grid-form" onSubmit={submit}>
        <label>Code<input value={f.code} disabled={!!plan} required onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase().replace(/[^A-Z0-9_]/g, '') })} /></label>
        <label>Name<input value={f.name} required onChange={(e) => setF({ ...f, name: e.target.value })} /></label>
        <label className="wide">Description<input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></label>
        <label>Currency<input value={f.currency} maxLength={3} required onChange={(e) => setF({ ...f, currency: e.target.value.toUpperCase() })} /></label>
        <label>Price a month<AmountInput value={f.monthlyPrice} required onChange={(e) => setF({ ...f, monthlyPrice: e.target.value })} /></label>
        <label>Price a year<AmountInput value={f.annualPrice} required onChange={(e) => setF({ ...f, annualPrice: e.target.value })} /></label>
        <label>Most users (blank: no limit)<input type="number" min={1} value={f.maxUsers} onChange={(e) => setF({ ...f, maxUsers: e.target.value })} /></label>
        <label>Most companies (blank: no limit)<input type="number" min={1} value={f.maxCompanies} onChange={(e) => setF({ ...f, maxCompanies: e.target.value })} /></label>
        <label>Order on the page<input type="number" value={f.sortOrder} onChange={(e) => setF({ ...f, sortOrder: Number(e.target.value) })} /></label>
        <label className="check"><input type="checkbox" checked={f.active} onChange={(e) => setF({ ...f, active: e.target.checked })} /> Offered to workspaces</label>
        <label className="check"><input type="checkbox" checked={f.whiteLabel} onChange={(e) => setF({ ...f, whiteLabel: e.target.checked })} /> Full white-label (hide “Powered by”, own domain)</label>
        <ErrorText error={error} />
        <div className="wide"><button type="submit" disabled={busy}>Save plan</button></div>
      </form>
    </Panel>
  );
}
