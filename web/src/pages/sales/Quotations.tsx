import { useState } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { addDays, money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { LinesTable, fromServerLines } from '../../components/LineEditor';
import { useAccountingLookups } from '../accounting/lookups';
import { DocumentForm } from './DocumentForm';
import { DocumentActions } from '../../components/DocumentActions';
import { BusinessLineFilter } from '../../components/pickers';
import { DocumentCommissions } from '../commissions/DocumentCommissions';
import type { Quotation, QuotationHeader } from './types';

export function Quotations() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [line, setLine] = useState('');
  const [mode, setMode] = useState<{ kind: 'new' } | { kind: 'edit'; q: Quotation } | { kind: 'view'; id: string } | null>(null);
  const list = useLoad(() => api.get<QuotationHeader[]>(`/api/v1/sales/quotations${qs({ entityId: entity!.id, status, businessLineId: line })}`), [entity!.id, status, line]);

  const form = (q?: Quotation) => (
    <DocumentForm
      title={q ? `Edit ${q.header.number}` : 'New quotation'}
      partyLabel="Customer"
      partyPath={`/api/v1/sales/customers?entityId=${entity!.id}`}
      secondDateLabel="Valid until"
      secondDateFromTerms={false}
      submitLabel="Save quotation"
      initial={q ? {
        partyId: q.header.customerId, date: q.header.quoteDate, secondDate: q.header.validUntil, currency: q.header.currency,
        exchangeRate: String(q.header.exchangeRate), reference: q.header.reference ?? '', notes: q.header.notes ?? '',
        businessLineId: q.header.businessLineId ?? '', projectId: q.header.projectId ?? '', lines: fromServerLines(q.lines, q.header.businessLineId),
      } : { secondDate: addDays(today(), 30) }}
      onClose={() => setMode(q ? { kind: 'view', id: q.header.id } : null)}
      onSubmit={async (v, body) => {
        const payload = { ...body, entityId: entity!.id, customerId: v.partyId, quoteDate: v.date, validUntil: v.secondDate || null };
        const saved = q
          ? await api.put<Quotation>(`/api/v1/sales/quotations/${q.header.id}`, payload)
          : await api.post<Quotation>('/api/v1/sales/quotations', payload);
        list.reload();
        setMode({ kind: 'view', id: saved.header.id });
      }}
    />
  );

  return (
    <>
      <PageHeader title={`Quotations · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        <select value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">All statuses</option>
          {['DRAFT', 'SENT', 'ACCEPTED', 'DECLINED', 'INVOICED'].map((s) => <option key={s} value={s}>{s.toLowerCase()}</option>)}
        </select>
        {can('sales.manage') && mode?.kind !== 'new' && <button onClick={() => setMode({ kind: 'new' })}>New quotation</button>}
      </PageHeader>
      {mode?.kind === 'new' && form()}
      {mode?.kind === 'edit' && form(mode.q)}
      {mode?.kind === 'view' && (
        <QuotationDetail id={mode.id} onClose={() => setMode(null)} onEdit={(q) => setMode({ kind: 'edit', q })} onChanged={list.reload} />
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="quotations" /> : list.data.length === 0 ? <Empty>No quotations yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Customer</th><th>Business line</th><th>Valid until</th><th className="num">Total</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((q) => (
              <tr key={q.id} onClick={() => setMode({ kind: 'view', id: q.id })}>
                <td>{q.number}</td><td>{q.quoteDate}</td><td>{q.customerName}</td><td>{q.businessLineName ?? ''}</td><td>{q.validUntil}</td>
                <td className="num">{q.currency} {money(q.total)}</td><td><StatusTag status={q.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function QuotationDetail({ id, onClose, onEdit, onChanged }: { id: string; onClose: () => void; onEdit: (q: Quotation) => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const q = useLoad(() => api.get<Quotation>(`/api/v1/sales/quotations/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      q.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const h = q.data?.header;
  const editable = h && (h.status === 'DRAFT' || h.status === 'SENT') && can('sales.manage');
  return (
    <Panel title={h ? `Quotation ${h.number}` : 'Quotation'} onClose={onClose}>
      <ErrorText error={error ?? q.error} />
      {q.data && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/quotations/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Customer</span>{h.customerName}</div>
            <div><span>Date</span>{h.quoteDate}</div>
            <div><span>Valid until</span>{h.validUntil}</div>
            <div><span>Business line</span>{h.businessLineName ?? 'Not set'}</div>
            {h.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${h.projectId}`}>{h.projectNumber} · {h.projectName}</a></div>}
            <div><span>Status</span><StatusTag status={h.status} /></div>
            {h.reference && <div><span>Reference</span>{h.reference}</div>}
            {h.invoiceId && <div><span>Invoice</span><a href="#/sales/invoices">see Invoices</a></div>}
          </div>
          <LinesTable lines={q.data.lines} currency={h.currency} subtotal={h.subtotal} taxTotal={h.taxTotal} total={h.total} businessLines={businessLines.data ?? []} />
          {h.notes && <p className="inline-note">{h.notes}</p>}
          <DocumentCommissions entityId={h.legalEntityId} customerId={h.customerId} quotationId={h.id} />
          {can('sales.manage') && h.status !== 'INVOICED' && (
            <div className="form-actions">
              {editable && <button className="secondary" onClick={() => onEdit(q.data!)}>Edit</button>}
              {h.status === 'DRAFT' && <button className="secondary" onClick={() => act(() => api.post(`/api/v1/sales/quotations/${id}/status`, { status: 'SENT' }))}>Mark sent</button>}
              {(h.status === 'SENT' || h.status === 'DRAFT') && <button className="secondary" onClick={() => act(() => api.post(`/api/v1/sales/quotations/${id}/status`, { status: 'DECLINED' }))}>Mark declined</button>}
              {h.status !== 'DECLINED' && !h.invoiceId && (
                <button onClick={() => act(async () => { await api.post(`/api/v1/sales/quotations/${id}/invoice`); window.location.hash = '#/sales/invoices'; })}>
                  Create draft invoice
                </button>
              )}
            </div>
          )}
        </>
      )}
    </Panel>
  );
}
