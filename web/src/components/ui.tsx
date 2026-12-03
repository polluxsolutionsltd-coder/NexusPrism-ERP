import type { ReactNode } from 'react';

export function PageHeader({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="page-header">
      <h2>{title}</h2>
      <div className="actions">{children}</div>
    </div>
  );
}

export function ErrorText({ error }: { error: string | null | undefined }) {
  return error ? <p className="error">{error}</p> : null;
}

export function Loading({ what }: { what?: string }) {
  return <p className="muted">Loading{what ? ` ${what}` : ''}…</p>;
}

export function Empty({ children }: { children: ReactNode }) {
  return <p className="muted empty">{children}</p>;
}

/** A bordered panel for forms and details. */
export function Panel({ title, onClose, children }: { title: string; onClose?: () => void; children: ReactNode }) {
  return (
    <section className="panel">
      <div className="panel-head">
        <h3>{title}</h3>
        {onClose && (
          <button type="button" className="link" onClick={onClose}>
            Close
          </button>
        )}
      </div>
      {children}
    </section>
  );
}

const STATUS_TONE: Record<string, string> = {
  ACTIVE: 'good',
  WON: 'good',
  COMPLETED: 'good',
  OPEN: 'info',
  ON_HOLD: 'neutral',
  NOT_BID: 'neutral',
  LOST: 'bad',
  STOPPED: 'bad',
  POSTED: 'good',
  PAID: 'good',
  ACCEPTED: 'good',
  APPROVED: 'good',
  SUBMITTED: 'good',
  BILLED: 'info',
  DUE: 'good',
  ENDED: 'neutral',
  CREDITED: 'neutral',
  AWAITING_PAYMENT: 'info',
  DRAFT: 'neutral',
  SENT: 'info',
  PARTIALLY_PAID: 'info',
  PENDING: 'info',
  INVOICED: 'info',
  DECLINED: 'bad',
  CANCELLED: 'bad',
  FAILED: 'bad',
  INACTIVE: 'bad',
  DISABLED: 'bad',
  PASS: 'good',
  FAIL: 'bad',
  PASSED: 'good',
  ISSUED: 'good',
  SIGNED: 'good',
  INSTALLED: 'info',
  PLANNED: 'neutral',
};

export function StatusTag({ status }: { status: string }) {
  return <span className={`tag tone-${STATUS_TONE[status] ?? 'neutral'}`}>{status.replaceAll('_', ' ')}</span>;
}

export function Num({ children }: { children: ReactNode }) {
  return <td className="num">{children}</td>;
}

/** Simple tab strip for sub-pages. */
export function Tabs({ tabs, active, onSelect }: { tabs: [string, string][]; active: string; onSelect: (key: string) => void }) {
  return (
    <nav className="tabs">
      {tabs.map(([key, label]) => (
        <button key={key} type="button" className={key === active ? 'active' : ''} onClick={() => onSelect(key)}>
          {label}
        </button>
      ))}
    </nav>
  );
}
