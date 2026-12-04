import { useSession } from '../session';
import { useLoad } from '../hooks';
import { attention, type Subscription } from './types';

/** A line above every page when the trial is ending, payment is due, or the workspace is read-only. */
export function BillingBanner() {
  const { api, can } = useSession();
  const s = useLoad(() => api.get<Subscription>('/api/v1/billing/status'), []);
  if (!s.data) return null;
  const line = attention(s.data);
  if (!line) return null;
  return (
    <p className={`billing-banner${s.data.readOnly ? ' blocked' : ''}`}>
      {line}{' '}
      {s.data.billingCycle === 'LICENCE'
        ? (can('billing.manage') && <a href="#/billing">See the licence</a>)
        : can('billing.manage')
        ? <a href="#/billing">{s.data.readOnly || s.data.state === 'OVERDUE' ? 'Pay now' : 'Choose a plan'}</a>
        : 'Ask an administrator to choose a plan.'}
    </p>
  );
}
