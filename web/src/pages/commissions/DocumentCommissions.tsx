import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { StatusTag } from '../../components/ui';
import { AgreementForm } from './AgreementForm';
import { describeRate, describeTerm, type Agreement, type Commission } from './types';

/**
 * The commission side of a quotation or invoice: agreements tied to it, and on a posted
 * invoice the commission it has earned. Shown only to people who can see commissions;
 * it is never printed on the customer's copy.
 */
export function DocumentCommissions({ entityId, customerId, quotationId, invoiceId, posted }: {
  entityId: string;
  customerId: string;
  quotationId?: string;
  invoiceId?: string;
  posted?: boolean;
}) {
  const { api, can, entity } = useSession();
  const allowed = can('commissions.read');
  const docId = quotationId ?? invoiceId!;
  const agreements = useLoad(
    () => (allowed ? api.get<Agreement[]>(`/api/v1/commissions/agreements?entityId=${entityId}&customerId=${customerId}`) : undefined),
    [entityId, customerId, allowed],
  );
  const earned = useLoad(
    () => (allowed && invoiceId && posted ? api.get<Commission[]>(`/api/v1/commissions?entityId=${entityId}&invoiceId=${invoiceId}`) : undefined),
    [entityId, invoiceId, posted, allowed],
  );
  const [adding, setAdding] = useState(false);
  if (!allowed) return null;

  // Agreements that apply here: tied to this document, or running for the customer.
  const relevant = (agreements.data ?? []).filter((a) =>
    a.quotationId === docId || a.invoiceId === docId || (a.status === 'ACTIVE' && !a.quotationId && !a.invoiceId));
  const rows = earned.data ?? [];

  return (
    <div className="stack">
      <div className="page-header">
        <h3 className="group-title">Commission (internal, not printed)</h3>
        {can('commissions.manage') && !adding && <button type="button" className="link" onClick={() => setAdding(true)}>Add commission</button>}
      </div>
      {adding && (
        <AgreementForm customerId={customerId} quotationId={quotationId} invoiceId={invoiceId}
          onClose={() => setAdding(false)} onSaved={() => { setAdding(false); agreements.reload(); earned.reload(); }} />
      )}
      {rows.length > 0 ? (
        <table>
          <thead><tr><th>Agent</th><th>Terms</th><th className="num">Commission</th><th className="num">Due now</th><th>Status</th></tr></thead>
          <tbody>
            {rows.map((c) => (
              <tr key={c.id}>
                <td>{c.agentName}</td>
                <td>{describeRate({ basis: c.basis, rate: c.rate, fixedAmount: c.amount }, entity!.baseCurrency, money)}</td>
                <td className="num">{money(c.amountAfterCredits)}</td>
                <td className="num">{money(c.payableNow)}</td>
                <td><StatusTag status={c.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : relevant.length > 0 ? (
        <ul className="plain">
          {relevant.map((a) => (
            <li key={a.id}>
              <strong>{a.agentName}</strong>: {describeRate(a, entity!.baseCurrency, money)}
              {a.businessLineName ? ` of ${a.businessLineName}` : ''}. {describeTerm(a)}.
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted">No commission agent is linked to this customer.</p>
      )}
    </div>
  );
}
