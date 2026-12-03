import { useState } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { LinesTable, fromServerLines } from '../../components/LineEditor';
import { useAccountingLookups } from '../accounting/lookups';
import { DocumentForm, type DocumentFormValues } from '../sales/DocumentForm';
import { DocumentActions } from '../../components/DocumentActions';
import { BusinessLineFilter } from '../../components/pickers';
import type { Bill, BillHeader } from './types';

export function billStatus(b: BillHeader): string {
  if (b.status !== 'POSTED') return b.status;
  if (Number(b.balanceDue) === 0) return 'PAID';
  if (Number(b.amountPaid) > 0) return 'PARTIALLY_PAID';
  return 'POSTED';
}

const supplierInvoiceField = (v: DocumentFormValues, set: (p: Partial<DocumentFormValues>) => void) => (
  <label>Supplier invoice no.<input value={v.extra} onChange={(e) => set({ extra: e.target.value })} required /></label>
);

export function Bills() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [line, setLine] = useState('');
  const [mode, setMode] = useState<{ kind: 'new' } | { kind: 'edit'; bill: Bill } | { kind: 'view'; id: string } | null>(null);
  const list = useLoad(() => api.get<BillHeader[]>(`/api/v1/purchasing/bills${qs({ entityId: entity!.id, status, businessLineId: line })}`), [entity!.id, status, line]);

  const form = (bill?: Bill) => (
    <DocumentForm
      title={bill ? `Edit ${bill.header.number}` : 'New supplier bill'}
      partyLabel="Supplier"
      partyPath={`/api/v1/purchasing/suppliers?entityId=${entity!.id}`}
      secondDateLabel="Due date"
      secondDateFromTerms
      accountLabel="Expense or asset account"
      accountType="EXPENSE"
      submitLabel="Save draft"
      extraFields={supplierInvoiceField}
      initial={bill ? {
        partyId: bill.header.supplierId, date: bill.header.billDate, secondDate: bill.header.dueDate,
        currency: bill.header.currency, exchangeRate: String(bill.header.exchangeRate), notes: bill.header.notes ?? '',
        extra: bill.header.supplierInvoiceNumber, businessLineId: bill.header.businessLineId ?? '',
        projectId: bill.header.projectId ?? '',
        lines: fromServerLines(bill.lines, bill.header.businessLineId),
      } : undefined}
      onClose={() => setMode(bill ? { kind: 'view', id: bill.header.id } : null)}
      onSubmit={async (v, body) => {
        const payload = { ...body, entityId: entity!.id, supplierId: v.partyId, supplierInvoiceNumber: v.extra, billDate: v.date, dueDate: v.secondDate || null };
        const saved = bill
          ? await api.put<Bill>(`/api/v1/purchasing/bills/${bill.header.id}`, payload)
          : await api.post<Bill>('/api/v1/purchasing/bills', payload);
        list.reload();
        setMode({ kind: 'view', id: saved.header.id });
      }}
    />
  );

  return (
    <>
      <PageHeader title={`Supplier bills · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <select value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">All statuses</option>
          <option value="DRAFT">Drafts</option>
          <option value="POSTED">Posted</option>
          <option value="CANCELLED">Cancelled</option>
        </select>
        {can('purchasing.manage') && mode?.kind !== 'new' && <button onClick={() => setMode({ kind: 'new' })}>New bill</button>}
      </PageHeader>
      {mode?.kind === 'new' && form()}
      {mode?.kind === 'edit' && form(mode.bill)}
      {mode?.kind === 'view' && <BillDetail id={mode.id} onClose={() => setMode(null)} onEdit={(bill) => setMode({ kind: 'edit', bill })} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="bills" /> : list.data.length === 0 ? <Empty>No bills yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Supplier invoice</th><th>Date</th><th>Supplier</th><th>Business line</th><th>Due</th><th className="num">Total</th><th className="num">Balance</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((b) => (
              <tr key={b.id} onClick={() => setMode({ kind: 'view', id: b.id })}>
                <td>{b.number}</td><td>{b.supplierInvoiceNumber}</td><td>{b.billDate}</td><td>{b.supplierName}</td><td>{b.businessLineName ?? ''}</td><td>{b.dueDate}</td>
                <td className="num">{b.currency} {money(b.total)}</td>
                <td className="num">{Number(b.balanceDue) ? money(b.balanceDue) : ''}</td>
                <td><StatusTag status={billStatus(b)} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function BillDetail({ id, onClose, onEdit, onChanged }: { id: string; onClose: () => void; onEdit: (b: Bill) => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const bill = useLoad(() => api.get<Bill>(`/api/v1/purchasing/bills/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);

  async function act(path: string, confirmText: string) {
    if (!confirm(confirmText)) return;
    setError(null);
    try {
      await api.post(path);
      bill.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const h = bill.data?.header;
  return (
    <Panel title={h ? `Bill ${h.number}` : 'Bill'} onClose={onClose}>
      <ErrorText error={error ?? bill.error} />
      {bill.data && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/bills/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Supplier</span>{h.supplierName}</div>
            <div><span>Supplier invoice</span>{h.supplierInvoiceNumber}</div>
            <div><span>Date</span>{h.billDate}</div>
            <div><span>Due</span>{h.dueDate}</div>
            <div><span>Status</span><StatusTag status={billStatus(h)} /></div>
            <div><span>Business line</span>{h.businessLineName ?? 'Mixed or not set'}</div>
            {h.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${h.projectId}`}>{h.projectNumber} · {h.projectName}</a></div>}
            <div><span>Currency</span>{h.currency}{Number(h.exchangeRate) !== 1 && ` at ${Number(h.exchangeRate)}`}</div>
            {h.purchaseOrderNumber && <div><span>Purchase order</span>{h.purchaseOrderNumber}</div>}
            {h.sourceInvoiceNumber && <div><span>Group invoice</span>{h.sourceInvoiceNumber} <span className="tag tone-info">intercompany</span></div>}
            {Number(h.amountCredited) > 0 && <div><span>Credited</span>{money(h.amountCredited)}</div>}
            {h.status === 'POSTED' && <div><span>Balance due</span><strong>{money(h.balanceDue)}</strong></div>}
          </div>
          <LinesTable lines={bill.data.lines} currency={h.currency} subtotal={h.subtotal} taxTotal={h.taxTotal} total={h.total} businessLines={businessLines.data ?? []} />
          {h.notes && <p className="inline-note">{h.notes}</p>}
          {h.status === 'DRAFT' && (
            <div className="form-actions">
              {can('purchasing.manage') && <button className="secondary" onClick={() => act(`/api/v1/purchasing/bills/${id}/cancel`, 'Cancel this draft bill?')}>Cancel draft</button>}
              {can('purchasing.manage') && <button className="secondary" onClick={() => onEdit(bill.data!)}>Edit</button>}
              {can('purchasing.post') && <button onClick={() => act(`/api/v1/purchasing/bills/${id}/post`, 'Post this bill? It cannot be changed afterwards.')}>Post bill</button>}
            </div>
          )}
        </>
      )}
    </Panel>
  );
}
