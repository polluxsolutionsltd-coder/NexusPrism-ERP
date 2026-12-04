import { useState } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { LinesTable, fromServerLines } from '../../components/LineEditor';
import { useAccountingLookups } from '../accounting/lookups';
import { DocumentForm } from './DocumentForm';
import { DocumentActions } from '../../components/DocumentActions';
import { EtimsStatus } from '../etims/EtimsStatus';
import { BusinessLineFilter } from '../../components/pickers';
import { DocumentCommissions } from '../commissions/DocumentCommissions';
import type { Invoice, InvoiceHeader } from './types';

export function Invoices() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [line, setLine] = useState('');
  const [mode, setMode] = useState<{ kind: 'new' } | { kind: 'edit'; invoice: Invoice } | { kind: 'view'; id: string } | null>(null);
  const list = useLoad(() => api.get<InvoiceHeader[]>(`/api/v1/sales/invoices${qs({ entityId: entity!.id, status, businessLineId: line })}`), [entity!.id, status, line]);

  return (
    <>
      <PageHeader title={`Invoices and credit notes · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <select value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">All statuses</option>
          <option value="DRAFT">Drafts</option>
          <option value="POSTED">Posted</option>
          <option value="CANCELLED">Cancelled</option>
        </select>
        {can('sales.manage') && mode?.kind !== 'new' && <button onClick={() => setMode({ kind: 'new' })}>New invoice</button>}
      </PageHeader>

      {mode?.kind === 'new' && (
        <DocumentForm
          title="New invoice"
          partyLabel="Customer"
          partyPath={`/api/v1/sales/customers?entityId=${entity!.id}`}
          secondDateLabel="Due date"
          secondDateFromTerms
          accountLabel="Income account"
          accountType="INCOME"
          submitLabel="Save draft"
          revenue
          onClose={() => setMode(null)}
          onSubmit={async (v, body) => {
            const created = await api.post<Invoice>('/api/v1/sales/invoices', {
              ...body, entityId: entity!.id, customerId: v.partyId, invoiceDate: v.date, dueDate: v.secondDate || null,
            });
            list.reload();
            setMode({ kind: 'view', id: created.header.id });
          }}
        />
      )}
      {mode?.kind === 'edit' && (
        <DocumentForm
          title={`Edit ${mode.invoice.header.number}`}
          partyLabel="Customer"
          partyPath={`/api/v1/sales/customers?entityId=${entity!.id}`}
          secondDateLabel="Due date"
          secondDateFromTerms
          accountLabel="Income account"
          accountType="INCOME"
          submitLabel="Save draft"
          initial={{
            partyId: mode.invoice.header.customerId,
            date: mode.invoice.header.invoiceDate,
            secondDate: mode.invoice.header.dueDate,
            currency: mode.invoice.header.currency,
            exchangeRate: String(mode.invoice.header.exchangeRate),
            reference: mode.invoice.header.reference ?? '',
            notes: mode.invoice.header.notes ?? '',
            businessLineId: mode.invoice.header.businessLineId ?? '',
            projectId: mode.invoice.header.projectId ?? '',
            revenueArrangementId: mode.invoice.header.revenueArrangementId ?? '',
            lines: fromServerLines(mode.invoice.lines, mode.invoice.header.businessLineId),
          }}
          revenue
          onClose={() => setMode({ kind: 'view', id: mode.invoice.header.id })}
          onSubmit={async (v, body) => {
            await api.put(`/api/v1/sales/invoices/${mode.invoice.header.id}`, {
              ...body, entityId: entity!.id, customerId: v.partyId, invoiceDate: v.date, dueDate: v.secondDate || null,
            });
            list.reload();
            setMode({ kind: 'view', id: mode.invoice.header.id });
          }}
        />
      )}
      {mode?.kind === 'view' && (
        <InvoiceDetail
          id={mode.id}
          onClose={() => setMode(null)}
          onEdit={(invoice) => setMode({ kind: 'edit', invoice })}
          onOpen={(id) => setMode({ kind: 'view', id })}
          onChanged={list.reload}
        />
      )}

      <ErrorText error={list.error} />
      {!list.data ? <Loading what="invoices" /> : list.data.length === 0 ? <Empty>No invoices yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Customer</th><th>Business line</th><th>Due</th><th className="num">Total</th><th className="num">Balance</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((i) => (
              <tr key={i.id} onClick={() => setMode({ kind: 'view', id: i.id })}>
                <td>{i.number}{i.kind === 'CREDIT_NOTE' && <span className="tag tone-info">credit note</span>}</td>
                <td>{i.invoiceDate}</td>
                <td>{i.customerName}</td>
                <td>{i.businessLineName ?? ''}</td>
                <td>{i.kind === 'INVOICE' ? i.dueDate : ''}</td>
                <td className="num">{i.currency} {money(i.kind === 'CREDIT_NOTE' ? -i.total : i.total)}</td>
                <td className="num">{Number(i.balanceDue) ? money(i.balanceDue) : ''}</td>
                <td><StatusTag status={paymentStatus(i)} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function paymentStatus(i: InvoiceHeader): string {
  if (i.status !== 'POSTED' || i.kind !== 'INVOICE') return i.status;
  if (Number(i.balanceDue) === 0) return 'PAID';
  if (Number(i.amountPaid) + Number(i.amountCredited) > 0) return 'PARTIALLY_PAID';
  return 'POSTED';
}

function InvoiceDetail({ id, onClose, onEdit, onOpen, onChanged }: {
  id: string;
  onClose: () => void;
  onEdit: (invoice: Invoice) => void;
  onOpen: (id: string) => void;
  onChanged: () => void;
}) {
  const { api, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const invoice = useLoad(() => api.get<Invoice>(`/api/v1/sales/invoices/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function act(path: string, body?: unknown, confirmText?: string) {
    if (confirmText && !confirm(confirmText)) return;
    setBusy(true);
    setError(null);
    try {
      const result = await api.post<Invoice>(path, body);
      onChanged();
      if (result.header.id !== id) onOpen(result.header.id);
      else invoice.reload();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  const inv = invoice.data;
  const h = inv?.header;
  return (
    <Panel title={h ? `${h.kind === 'CREDIT_NOTE' ? 'Credit note' : 'Invoice'} ${h.number}` : 'Invoice'} onClose={onClose}>
      <ErrorText error={error ?? invoice.error} />
      {inv && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/invoices/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Customer</span>{h.customerName}</div>
            <div><span>Date</span>{h.invoiceDate}</div>
            {h.kind === 'INVOICE' && <div><span>Due</span>{h.dueDate}</div>}
            <div><span>Status</span><StatusTag status={paymentStatus(h)} /></div>
            <div><span>Business line</span>{h.businessLineName ?? 'Not set'}</div>
            {h.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${h.projectId}`}>{h.projectNumber} · {h.projectName}</a></div>}
            {h.revenueArrangementNumber && <div><span>Revenue arrangement</span><a href={`#/accounting/revenue/${h.revenueArrangementId}`}>{h.revenueArrangementNumber}</a></div>}
            <div><span>Currency</span>{h.currency}{Number(h.exchangeRate) !== 1 && ` at ${Number(h.exchangeRate)}`}</div>
            {h.reference && <div><span>Reference</span>{h.reference}</div>}
            {h.kind === 'INVOICE' && h.status === 'POSTED' && (
              <>
                <div><span>Paid</span>{money(h.amountPaid)}</div>
                <div><span>Credited</span>{money(h.amountCredited)}</div>
                <div><span>Balance due</span><strong>{money(h.balanceDue)}</strong></div>
              </>
            )}
            {h.originalInvoiceId && (
              <div><span>Credits</span><button className="link" onClick={() => onOpen(h.originalInvoiceId!)}>original invoice</button></div>
            )}
          </div>
          <LinesTable lines={inv.lines} currency={h.currency} subtotal={h.subtotal} taxTotal={h.taxTotal} total={h.total} businessLines={businessLines.data ?? []} />
          {h.notes && <p className="inline-note">{h.notes}</p>}
          {h.status === 'POSTED' && <EtimsStatus invoiceId={h.id} />}
          {h.kind === 'INVOICE' && h.status !== 'CANCELLED' && (
            <DocumentCommissions entityId={h.legalEntityId} customerId={h.customerId} invoiceId={h.id} posted={h.status === 'POSTED'} />
          )}
          <div className="form-actions">
            {h.status === 'DRAFT' && can('sales.manage') && (
              <>
                <button className="secondary" disabled={busy} onClick={() => act(`/api/v1/sales/invoices/${id}/cancel`, undefined, 'Cancel this draft?')}>Cancel draft</button>
                <button className="secondary" disabled={busy} onClick={() => onEdit(inv)}>Edit</button>
              </>
            )}
            {h.status === 'DRAFT' && can('sales.post') && (
              <button disabled={busy} onClick={() => act(`/api/v1/sales/invoices/${id}/post`, undefined, 'Post this invoice? It cannot be changed afterwards.')}>Post invoice</button>
            )}
            {h.status === 'POSTED' && h.kind === 'INVOICE' && Number(h.amountPaid) + Number(h.amountCredited) === 0 && can('sales.post') && (
              <button className="secondary" disabled={busy}
                onClick={() => {
                  const reason = prompt('Reason for crediting this invoice in full?');
                  if (reason !== null) act(`/api/v1/sales/invoices/${id}/credit-note`, { reason });
                }}>
                Credit in full
              </button>
            )}
          </div>
        </>
      )}
    </Panel>
  );
}
