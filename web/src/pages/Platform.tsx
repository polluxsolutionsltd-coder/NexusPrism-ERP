import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api';
import { money, today } from '../format';
import { AmountInput } from '../components/AmountInput';
import { Empty, ErrorText, Panel, StatusTag, Tabs } from '../components/ui';
import { INVOICE_STATUS, limit, type Plan, type SubscriptionInvoice } from '../billing/types';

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

/** The platform operator's console: every workspace, payments to confirm, and the plan catalogue. */
export function PlatformConsole() {
  const [key, setKey] = useState<string | null>(() => sessionStorage.getItem(KEY));
  const [tab, setTab] = useState('workspaces');
  const [workspaces, setWorkspaces] = useState<Workspace[] | null>(null);
  const [invoices, setInvoices] = useState<TenantInvoice[] | null>(null);
  const [plans, setPlans] = useState<Plan[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async (k: string) => {
    try {
      const [w, i, p] = await Promise.all([
        call<Workspace[]>(k, '/api/v1/platform/tenants'),
        call<TenantInvoice[]>(k, '/api/v1/platform/invoices'),
        call<Plan[]>(k, '/api/v1/platform/plans'),
      ]);
      setWorkspaces(w);
      setInvoices(i);
      setPlans(p);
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
        <Tabs tabs={[['workspaces', `Workspaces${workspaces ? ` (${workspaces.length})` : ''}`], ['payments', `Payments to confirm${waiting.length ? ` (${waiting.length})` : ''}`], ['invoices', 'All invoices'], ['plans', 'Plans']]} active={tab} onSelect={setTab} />
        <ErrorText error={error} />
        {tab === 'workspaces' && workspaces && plans && <Workspaces list={workspaces} plans={plans} run={run} />}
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

function Workspaces({ list, plans, run }: { list: Workspace[]; plans: Plan[]; run: Run }) {
  const [editing, setEditing] = useState<Workspace | null>(null);
  const [domainFor, setDomainFor] = useState<Workspace | null>(null);
  const { error, busy, act } = useAction();
  return (
    <section>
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
              <td>{plans.find((p) => p.code === w.planCode)?.name ?? w.planCode} · {w.billingCycle === 'ANNUAL' ? 'yearly' : 'monthly'}</td>
              <td>{subscriptionLine(w)}</td>
              <td className="num">{w.users}</td>
              <td className="num">{w.companies}</td>
              <td>{w.lastSignIn ? date(w.lastSignIn) : 'Never'}</td>
              <td><StatusTag status={w.status} /></td>
              <td className="row-actions">
                <button className="link" onClick={() => setEditing(w)}>Subscription</button>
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
