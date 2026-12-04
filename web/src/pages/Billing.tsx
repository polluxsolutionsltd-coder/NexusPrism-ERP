import { useState } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import { money } from '../format';
import { Empty, ErrorText, Loading, StatusTag } from '../components/ui';
import { INVOICE_STATUS, LICENCE_STATE, STATE_LABEL, limit, type LicenceStatus, type Plan, type Subscription, type SubscriptionInvoice } from '../billing/types';

interface Billing {
  subscription: Subscription;
  usage: { users: number; companies: number };
  plans: Plan[];
  invoices: SubscriptionInvoice[];
  paymentInstructions: string;
}

const date = (d: string | null) => (d ? new Date(d).toLocaleDateString() : '—');

/** The workspace's plan, what it uses of it, choosing a plan, and the invoices to pay. */
export function BillingPage() {
  const { api } = useSession();
  const b = useLoad(() => api.get<Billing>('/api/v1/billing'), []);
  const [chosenCycle, setCycle] = useState<'MONTHLY' | 'ANNUAL' | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function act(f: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await f();
      b.reload();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  if (b.error) return <ErrorText error={b.error} />;
  if (!b.data) return <Loading what="billing" />;
  const { subscription: s, usage, plans, invoices } = b.data;
  if (s.billingCycle === 'LICENCE') return <LicencePage usage={usage} />;
  const open = invoices.find((i) => i.status === 'ISSUED');
  const billed = s.state !== 'COMPLIMENTARY';
  const cycle = chosenCycle ?? s.billingCycle;

  return (
    <section>
      <h2>Plan and billing</h2>
      <div className="billing-summary">
        <div className="stat">
          <span className="muted small">Plan</span>
          <strong>{s.plan.name}</strong>
          <span className={`tag ${s.readOnly ? 'tone-bad' : s.state === 'OVERDUE' ? 'tone-info' : 'tone-good'}`}>{STATE_LABEL[s.state]}</span>
        </div>
        <div className="stat">
          <span className="muted small">{s.state === 'TRIAL' || s.state === 'TRIAL_ENDED' ? 'Trial ends' : 'Paid until'}</span>
          <strong>{s.state === 'COMPLIMENTARY' ? 'No end date' : date(s.state.startsWith('TRIAL') ? s.trialEndsAt : s.paidUntil)}</strong>
          {s.daysLeft !== null && s.daysLeft >= 0 && <span className="muted small">{s.daysLeft} day{s.daysLeft === 1 ? '' : 's'} left</span>}
        </div>
        <div className="stat">
          <span className="muted small">Active users</span>
          <strong>{usage.users}{s.plan.maxUsers !== null && ` of ${s.plan.maxUsers}`}</strong>
        </div>
        <div className="stat">
          <span className="muted small">Companies</span>
          <strong>{usage.companies}{s.plan.maxCompanies !== null && ` of ${s.plan.maxCompanies}`}</strong>
        </div>
      </div>
      <ErrorText error={error} />

      {open && (
        <section className="panel">
          <div className="panel-head">
            <h3>Invoice {open.number} is waiting for payment</h3>
            <button className="link" disabled={busy} onClick={() => act(() => api.post(`/api/v1/billing/invoices/${open.id}/cancel`))}>Withdraw</button>
          </div>
          <p>
            <strong>{open.currency} {money(open.amount)}</strong> for the {open.planName} plan, {open.billingCycle === 'ANNUAL' ? 'one year' : 'one month'} from {date(open.periodStart)} to {date(open.periodEnd)}. Due by {date(open.dueDate)}.
          </p>
          <p className="pay-instructions">{b.data.paymentInstructions}</p>
          <p className="muted small">Quote <strong>{open.number}</strong> as the payment reference.</p>
        </section>
      )}

      {billed ? (
        <>
          <div className="panel-head">
            <h3>Choose a plan</h3>
            <div className="seg">
              <button type="button" className={cycle === 'MONTHLY' ? 'active' : ''} onClick={() => setCycle('MONTHLY')}>Monthly</button>
              <button type="button" className={cycle === 'ANNUAL' ? 'active' : ''} onClick={() => setCycle('ANNUAL')}>Yearly</button>
            </div>
          </div>
          <div className="plan-grid">
            {plans.map((p) => {
              const current = p.code === s.plan.code && (s.state === 'ACTIVE' || s.state === 'OVERDUE');
              const tooSmall = (p.maxUsers !== null && usage.users > p.maxUsers) || (p.maxCompanies !== null && usage.companies > p.maxCompanies);
              return (
                <div key={p.code} className={`plan-card${current ? ' current' : ''}`}>
                  <h4>{p.name}</h4>
                  <p className="muted small">{p.description}</p>
                  <p className="price">{p.currency} {money(cycle === 'ANNUAL' ? p.annualPrice : p.monthlyPrice)}<span className="muted small"> / {cycle === 'ANNUAL' ? 'year' : 'month'}</span></p>
                  {cycle === 'ANNUAL' && p.monthlyPrice * 12 > p.annualPrice && (
                    <p className="ok-text small">Saves {p.currency} {money(p.monthlyPrice * 12 - p.annualPrice)} a year</p>
                  )}
                  <ul>
                    <li>{limit(p.maxUsers, 'user', 'users')}</li>
                    <li>{limit(p.maxCompanies, 'company', 'companies')}</li>
                    <li>Every module, your country&apos;s tax and payroll</li>
                  </ul>
                  {tooSmall ? (
                    <p className="muted small">You have more users or companies than this plan allows.</p>
                  ) : (
                    <button disabled={busy} onClick={() => act(() => api.post('/api/v1/billing/invoices', { planCode: p.code, billingCycle: cycle }))}>
                      {current ? 'Renew' : `Choose ${p.name}`}
                    </button>
                  )}
                </div>
              );
            })}
          </div>
          <p className="muted small">Choosing a plan issues an invoice. The new period starts when your trial or paid period ends. The plan and its limits apply once the payment is confirmed.</p>
        </>
      ) : (
        <p className="inline-note">This workspace is complimentary and is not billed.</p>
      )}

      <h3>Invoices</h3>
      {invoices.length === 0 ? <Empty>No invoices yet.</Empty> : (
        <table>
          <thead><tr><th>Number</th><th>Plan</th><th>Period</th><th className="num">Amount</th><th>Due</th><th>Status</th><th>Paid</th></tr></thead>
          <tbody>
            {invoices.map((i) => (
              <tr key={i.id} className={i.status === 'VOID' ? 'inactive' : ''}>
                <td>{i.number}</td>
                <td>{i.planName} · {i.billingCycle === 'ANNUAL' ? 'yearly' : 'monthly'}</td>
                <td>{date(i.periodStart)} – {date(i.periodEnd)}</td>
                <td className="num">{i.currency} {money(i.amount)}</td>
                <td>{date(i.dueDate)}</td>
                <td><StatusTag status={INVOICE_STATUS[i.status]} /></td>
                <td>{i.paidAt ? `${date(i.paidAt)}${i.paymentMethod ? ` · ${i.paymentMethod}` : ''}${i.paymentReference ? ` ${i.paymentReference}` : ''}` : ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}

/** An on-premise installation: the licence from Pollux in place of plans and invoices. */
function LicencePage({ usage }: { usage: { users: number; companies: number } }) {
  const { api } = useSession();
  const st = useLoad(() => api.get<LicenceStatus>('/api/v1/licence'), []);
  if (st.error) return <ErrorText error={st.error} />;
  if (!st.data) return <Loading what="the licence" />;
  const { licence: l, state, daysLeft } = st.data;
  const tone = st.data.readOnly ? 'tone-bad' : state === 'LICENSED' ? 'tone-good' : 'tone-info';
  return (
    <section>
      <h2>Licence</h2>
      <p className="muted small">This copy of NexusPrism ERP runs on your own servers under a licence from Pollux Solutions.</p>
      <div className="billing-summary">
        <div className="stat">
          <span className="muted small">Licensed to</span>
          <strong>{l?.customer ?? '—'}</strong>
          <span className={`tag ${tone}`}>{LICENCE_STATE[state]}</span>
        </div>
        <div className="stat">
          <span className="muted small">Valid until</span>
          <strong>{l ? date(l.expiresOn) : '—'}</strong>
          {daysLeft !== null && daysLeft >= 0 && <span className="muted small">{daysLeft} day{daysLeft === 1 ? '' : 's'} left</span>}
        </div>
        <div className="stat">
          <span className="muted small">Active users</span>
          <strong>{usage.users}{l?.maxUsers != null && ` of ${l.maxUsers}`}</strong>
        </div>
        <div className="stat">
          <span className="muted small">Companies</span>
          <strong>{usage.companies}{l?.maxCompanies != null && ` of ${l.maxCompanies}`}</strong>
        </div>
      </div>
      {l ? (
        <table className="details">
          <tbody>
            <tr><th>Edition</th><td>{l.plan}</td></tr>
            <tr><th>Users</th><td>{limit(l.maxUsers, 'user', 'users')} in each workspace</td></tr>
            <tr><th>Companies</th><td>{limit(l.maxCompanies, 'company', 'companies')} in each workspace</td></tr>
            <tr><th>Workspaces</th><td>{l.maxWorkspaces}</td></tr>
            <tr><th>Own branding without “Powered by”</th><td>{l.whiteLabel ? 'Included' : 'Not included'}</td></tr>
            <tr><th>Support and updates until</th><td>{l.supportUntil ? date(l.supportUntil) : 'Not included'}</td></tr>
            <tr><th>Grace after expiry</th><td>{l.graceDays} days, then read-only until renewed</td></tr>
            <tr><th>Licence number</th><td className="muted small">{l.id}</td></tr>
          </tbody>
        </table>
      ) : (
        <p className="inline-note">{st.data.problem ?? 'No licence is installed.'} Your IT team installs the licence key from Pollux in the operator console (/#/platform).</p>
      )}
      <p className="muted small">To renew or add users, contact Pollux Solutions. The new licence key is installed in the operator console and works straight away.</p>
    </section>
  );
}
