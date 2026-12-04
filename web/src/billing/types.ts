export interface Plan {
  code: string;
  name: string;
  description: string;
  currency: string;
  monthlyPrice: number;
  annualPrice: number;
  maxUsers: number | null;
  maxCompanies: number | null;
  active: boolean;
  sortOrder: number;
  whiteLabel: boolean;
}

export interface Subscription {
  plan: Plan;
  billingCycle: 'MONTHLY' | 'ANNUAL' | 'LICENCE';
  status: string;
  trialEndsAt: string | null;
  paidUntil: string | null;
  state: 'COMPLIMENTARY' | 'TRIAL' | 'TRIAL_ENDED' | 'ACTIVE' | 'OVERDUE' | 'LAPSED' | 'CANCELLED'
    | 'LICENSED' | 'LICENCE_GRACE' | 'LICENCE_EXPIRED' | 'UNLICENSED';
  readOnly: boolean;
  daysLeft: number | null;
  graceDays: number;
}

export interface SubscriptionInvoice {
  id: string;
  number: string;
  planCode: string;
  planName: string;
  billingCycle: 'MONTHLY' | 'ANNUAL';
  periodStart: string;
  periodEnd: string;
  amount: number;
  currency: string;
  status: 'ISSUED' | 'PAID' | 'VOID';
  issuedAt: string;
  dueDate: string;
  paidAt: string | null;
  paymentMethod: string | null;
  paymentReference: string | null;
}

export const STATE_LABEL: Record<Subscription['state'], string> = {
  COMPLIMENTARY: 'Complimentary',
  TRIAL: 'Free trial',
  TRIAL_ENDED: 'Trial ended',
  ACTIVE: 'Paid',
  OVERDUE: 'Payment overdue',
  LAPSED: 'Read-only: payment overdue',
  CANCELLED: 'Cancelled',
  LICENSED: 'Licensed',
  LICENCE_GRACE: 'Licence expired: grace period',
  LICENCE_EXPIRED: 'Read-only: licence expired',
  UNLICENSED: 'Read-only: no licence',
};

/** What a signed licence grants an on-premise installation (see Licence.java). */
export interface Licence {
  id: string;
  customer: string;
  plan: string;
  maxUsers: number | null;
  maxCompanies: number | null;
  maxWorkspaces: number;
  whiteLabel: boolean;
  issuedOn: string;
  expiresOn: string;
  graceDays: number;
  supportUntil: string | null;
}

export interface LicenceStatus {
  mode: 'SAAS' | 'ON_PREMISE';
  state: 'NOT_REQUIRED' | 'LICENSED' | 'EXPIRING' | 'GRACE' | 'EXPIRED' | 'MISSING' | 'INVALID';
  readOnly: boolean;
  licence: Licence | null;
  daysLeft: number | null;
  source: 'database' | 'environment' | 'file' | null;
  problem: string | null;
}

export const LICENCE_STATE: Record<LicenceStatus['state'], string> = {
  NOT_REQUIRED: 'Not needed',
  LICENSED: 'Valid',
  EXPIRING: 'Valid, ends soon',
  GRACE: 'Expired: grace period',
  EXPIRED: 'Expired: read-only',
  MISSING: 'No licence: read-only',
  INVALID: 'Licence refused: read-only',
};

export const INVOICE_STATUS: Record<SubscriptionInvoice['status'], string> = {
  ISSUED: 'AWAITING_PAYMENT',
  PAID: 'PAID',
  VOID: 'CANCELLED',
};

export function limit(n: number | null, one: string, many: string) {
  return n === null ? `Unlimited ${many}` : `${n} ${n === 1 ? one : many}`;
}

/** The line the banner shows, or null when nothing needs attention. */
export function attention(s: Subscription): string | null {
  const days = s.daysLeft ?? 0;
  switch (s.state) {
    case 'TRIAL':
      return days <= 7 ? `Your free trial ends in ${days} day${days === 1 ? '' : 's'}.` : null;
    case 'TRIAL_ENDED':
      return 'Your free trial has ended. You can still see everything, but changes need a paid plan.';
    case 'ACTIVE':
      return days <= 5 ? `Your ${s.plan.name} plan is paid until ${new Date(s.paidUntil!).toLocaleDateString()}.` : null;
    case 'OVERDUE':
      return `Payment is overdue. The workspace turns read-only ${s.graceDays + days} day${s.graceDays + days === 1 ? '' : 's'} from now.`;
    case 'LAPSED':
      return 'Payment is overdue, so the workspace is read-only. You can still see everything.';
    case 'CANCELLED':
      return 'This subscription is cancelled, so the workspace is read-only.';
    case 'LICENSED':
      return days <= 30 ? `This installation's licence ends on ${new Date(s.paidUntil!).toLocaleDateString()}. Ask Pollux to renew it.` : null;
    case 'LICENCE_GRACE':
      return `This installation's licence has expired. It turns read-only ${s.graceDays + days} day${s.graceDays + days === 1 ? '' : 's'} from now. Ask Pollux to renew it.`;
    case 'LICENCE_EXPIRED':
      return "This installation's licence has expired, so it is read-only. You can still see everything.";
    case 'UNLICENSED':
      return 'This installation has no valid licence, so it is read-only. Your IT team installs the licence key from Pollux.';
    default:
      return null;
  }
}
