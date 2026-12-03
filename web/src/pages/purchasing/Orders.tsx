import { useState } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { LinesTable, fromServerLines } from '../../components/LineEditor';
import { useAccountingLookups } from '../accounting/lookups';
import { DocumentForm } from '../sales/DocumentForm';
import { DocumentActions } from '../../components/DocumentActions';
import { BusinessLineFilter } from '../../components/pickers';
import type { OrderHeader, PurchaseOrder } from './types';

export function Orders() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [line, setLine] = useState('');
  const [mode, setMode] = useState<{ kind: 'new' } | { kind: 'edit'; po: PurchaseOrder } | { kind: 'view'; id: string } | null>(null);
  const list = useLoad(() => api.get<OrderHeader[]>(`/api/v1/purchasing/orders${qs({ entityId: entity!.id, status, businessLineId: line })}`), [entity!.id, status, line]);

  const form = (po?: PurchaseOrder) => (
    <DocumentForm
      title={po ? `Edit ${po.header.number}` : 'New purchase order'}
      partyLabel="Supplier"
      partyPath={`/api/v1/purchasing/suppliers?entityId=${entity!.id}`}
      secondDateLabel="Expected delivery"
      secondDateFromTerms={false}
      accountLabel="Expense or asset account"
      accountType="EXPENSE"
      submitLabel="Save order"
      initial={po ? {
        partyId: po.header.supplierId, date: po.header.orderDate, secondDate: po.header.expectedDate ?? '',
        currency: po.header.currency, exchangeRate: String(po.header.exchangeRate), reference: po.header.reference ?? '',
        notes: po.header.notes ?? '', businessLineId: po.header.businessLineId ?? '', projectId: po.header.projectId ?? '',
        lines: fromServerLines(po.lines, po.header.businessLineId),
      } : undefined}
      onClose={() => setMode(po ? { kind: 'view', id: po.header.id } : null)}
      onSubmit={async (v, body) => {
        const payload = { ...body, entityId: entity!.id, supplierId: v.partyId, orderDate: v.date, expectedDate: v.secondDate || null };
        const saved = po
          ? await api.put<PurchaseOrder>(`/api/v1/purchasing/orders/${po.header.id}`, payload)
          : await api.post<PurchaseOrder>('/api/v1/purchasing/orders', payload);
        list.reload();
        setMode({ kind: 'view', id: saved.header.id });
      }}
    />
  );

  return (
    <>
      <PageHeader title={`Purchase orders · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <select value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">All statuses</option>
          {['DRAFT', 'APPROVED', 'CLOSED', 'CANCELLED'].map((s) => <option key={s} value={s}>{s.toLowerCase()}</option>)}
        </select>
        {can('purchasing.manage') && mode?.kind !== 'new' && <button onClick={() => setMode({ kind: 'new' })}>New purchase order</button>}
      </PageHeader>
      {mode?.kind === 'new' && form()}
      {mode?.kind === 'edit' && form(mode.po)}
      {mode?.kind === 'view' && <OrderDetail id={mode.id} onClose={() => setMode(null)} onEdit={(po) => setMode({ kind: 'edit', po })} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="purchase orders" /> : list.data.length === 0 ? <Empty>No purchase orders yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Supplier</th><th>Business line</th><th>Reference</th><th className="num">Total</th><th className="num">Billed</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((o) => (
              <tr key={o.id} onClick={() => setMode({ kind: 'view', id: o.id })}>
                <td>{o.number}</td><td>{o.orderDate}</td><td>{o.supplierName}</td><td>{o.businessLineName ?? ''}</td><td>{o.reference ?? ''}</td>
                <td className="num">{o.currency} {money(o.total)}</td>
                <td className="num">{Number(o.billed) ? money(o.billed) : ''}</td>
                <td><StatusTag status={o.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function OrderDetail({ id, onClose, onEdit, onChanged }: { id: string; onClose: () => void; onEdit: (po: PurchaseOrder) => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const po = useLoad(() => api.get<PurchaseOrder>(`/api/v1/purchasing/orders/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      po.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function bill() {
    const number = prompt("Supplier's invoice number?");
    if (!number) return;
    await act(async () => {
      await api.post(`/api/v1/purchasing/orders/${id}/bill`, { supplierInvoiceNumber: number, billDate: today() });
      window.location.hash = '#/purchasing/bills';
    });
  }

  const h = po.data?.header;
  return (
    <Panel title={h ? `Purchase order ${h.number}` : 'Purchase order'} onClose={onClose}>
      <ErrorText error={error ?? po.error} />
      {po.data && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/purchase-orders/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Supplier</span>{h.supplierName}</div>
            <div><span>Date</span>{h.orderDate}</div>
            {h.expectedDate && <div><span>Expected</span>{h.expectedDate}</div>}
            <div><span>Status</span><StatusTag status={h.status} /></div>
            <div><span>Business line</span>{h.businessLineName ?? 'Not set'}</div>
            {h.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${h.projectId}`}>{h.projectNumber} · {h.projectName}</a></div>}
            {h.reference && <div><span>Reference</span>{h.reference}</div>}
            {h.approvedByName && <div><span>Approved by</span>{h.approvedByName}</div>}
            <div><span>Billed</span>{money(h.billed)} of {money(h.total)}</div>
          </div>
          <LinesTable lines={po.data.lines} currency={h.currency} subtotal={h.subtotal} taxTotal={h.taxTotal} total={h.total} businessLines={businessLines.data ?? []} />
          {h.notes && <p className="inline-note">{h.notes}</p>}
          <div className="form-actions">
            {h.status === 'DRAFT' && can('purchasing.manage') && <button className="secondary" onClick={() => onEdit(po.data!)}>Edit</button>}
            {(h.status === 'DRAFT' || (h.status === 'APPROVED' && Number(h.billed) === 0)) && can('purchasing.manage') && (
              <button className="secondary" onClick={() => confirm('Cancel this purchase order?') && act(() => api.post(`/api/v1/purchasing/orders/${id}/status`, { status: 'CANCELLED' }))}>Cancel order</button>
            )}
            {h.status === 'APPROVED' && can('purchasing.manage') && (
              <button className="secondary" onClick={() => act(() => api.post(`/api/v1/purchasing/orders/${id}/status`, { status: 'CLOSED' }))}>Close order</button>
            )}
            {h.status === 'DRAFT' && can('purchasing.approve') && <button onClick={() => act(() => api.post(`/api/v1/purchasing/orders/${id}/approve`))}>Approve</button>}
            {h.status === 'APPROVED' && can('inventory.manage') && (
              <button className="secondary" onClick={() => (window.location.hash = `#/inventory/receipts/new/${id}`)}>Receive goods</button>
            )}
            {h.status === 'APPROVED' && can('purchasing.manage') && <button onClick={bill}>Create bill</button>}
          </div>
        </>
      )}
    </Panel>
  );
}
