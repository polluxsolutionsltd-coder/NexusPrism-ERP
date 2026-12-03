import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money, round2, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import { AccountSelect, BusinessLineFilter, BusinessLineSelect } from '../../components/pickers';
import { DocumentActions } from '../../components/DocumentActions';
import { useAccountingLookups } from '../accounting/lookups';
import type { Supplier, BillHeader, PaymentView } from './types';
import { PAYMENT_METHODS } from '../sales/Receipts';

export function Payments() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [adding, setAdding] = useState(false);
  const [line, setLine] = useState('');
  const list = useLoad(() => api.get<PaymentView[]>(`/api/v1/purchasing/payments?entityId=${entity!.id}${line ? `&businessLineId=${line}` : ''}`), [entity!.id, line]);
  return (
    <>
      <PageHeader title={`Supplier payments · ${entity!.name}`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        {can('purchasing.post') && !adding && <button onClick={() => setAdding(true)}>Record payment</button>}
      </PageHeader>
      {adding && <NewPayment onClose={() => setAdding(false)} onSaved={() => { setAdding(false); list.reload(); }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="receipts" /> : list.data.length === 0 ? <Empty>No payments yet.</Empty> : (
        <table>
          <thead><tr><th>Number</th><th>Date</th><th>Supplier</th><th>Business line</th><th>Method</th><th>From</th><th>Reference</th><th className="num">Cash</th><th className="num">Tax withheld</th><th>Document</th></tr></thead>
          <tbody>
            {list.data.map((r) => (
              <tr key={r.id}>
                <td>{r.number}</td><td>{r.paymentDate}</td><td>{r.supplierName}</td><td>{r.businessLineName ?? ''}</td>
                <td>{PAYMENT_METHODS.find((m) => m[0] === r.method)?.[1] ?? r.method}</td><td>{r.bankAccountName}</td><td>{r.reference ?? ''}</td>
                <td className="num">{r.currency} {money(r.amount)}</td>
                <td className="num">{Number(r.withheldVat) + Number(r.withheldTax) ? money(Number(r.withheldVat) + Number(r.withheldTax)) : ''}</td>
                <td><DocumentActions compact path={`/api/v1/documents/payments/${r.id}.pdf`} number={r.number} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function NewPayment({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }) {
  const { api, entity } = useSession();
  const { accounts, businessLines } = useAccountingLookups();
  const suppliers = useLoad(() => api.get<{ supplier: Supplier; balance: number }[]>(`/api/v1/purchasing/suppliers?entityId=${entity!.id}`), [entity!.id]);
  const [supplierId, setSupplierId] = useState('');
  const open = useLoad(
    () => (supplierId ? api.get<BillHeader[]>(`/api/v1/purchasing/bills?entityId=${entity!.id}&supplierId=${supplierId}&openOnly=true`) : undefined),
    [supplierId],
  );
  const [f, setF] = useState({ date: today(), method: 'BANK_TRANSFER', reference: '', bankAccountId: '', amount: '', withheldVat: '', withheldTax: '', exchangeRate: '', businessLineId: '' });
  const [alloc, setAlloc] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);

  const invoices = open.data ?? [];
  const currency = invoices[0]?.currency ?? suppliers.data?.find((c) => c.supplier.id === supplierId)?.supplier.currency ?? entity!.baseCurrency;
  const settled = round2((Number(f.amount) || 0) + (Number(f.withheldVat) || 0) + (Number(f.withheldTax) || 0));
  const allocated = round2(Object.values(alloc).reduce((s, v) => s + (Number(v) || 0), 0));

  /** Fills allocations oldest first from the amount settled. */
  function autoAllocate() {
    let left = settled;
    const next: Record<string, string> = {};
    for (const inv of [...invoices].filter((i) => i.currency === currency).sort((a, b) => a.dueDate.localeCompare(b.dueDate))) {
      const take = round2(Math.min(left, Number(inv.balanceDue)));
      if (take > 0) next[inv.id] = String(take);
      left = round2(left - take);
    }
    setAlloc(next);
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/purchasing/payments', {
        entityId: entity!.id,
        supplierId,
        paymentDate: f.date,
        currency,
        exchangeRate: currency === entity!.baseCurrency ? null : f.exchangeRate,
        method: f.method,
        reference: f.reference || null,
        bankAccountId: f.bankAccountId,
        amount: f.amount || '0',
        withheldVat: f.withheldVat || '0',
        withheldTax: f.withheldTax || '0',
        businessLineId: f.businessLineId || null,
        allocations: Object.entries(alloc).filter(([, v]) => Number(v) > 0).map(([billId, amount]) => ({ billId, amount })),
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title="Record a payment to a supplier" onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">Supplier
            <select value={supplierId} onChange={(e) => { setSupplierId(e.target.value); setAlloc({}); }} required>
              <option value="">Choose…</option>
              {(suppliers.data ?? []).filter((c) => Number(c.balance) > 0).map(({ supplier: c, balance }) => (
                <option key={c.id} value={c.id}>{c.name} · owed {entity!.baseCurrency} {money(balance)}</option>
              ))}
            </select>
          </label>
          <label>Date<input type="date" value={f.date} onChange={(e) => setF({ ...f, date: e.target.value })} required /></label>
          <label>Method
            <select value={f.method} onChange={(e) => setF({ ...f, method: e.target.value })}>
              {PAYMENT_METHODS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
          <label className="wide">Paid from<AccountSelect accounts={accounts.data ?? []} filter={(a) => a.isBank} value={f.bankAccountId} onChange={(v) => setF({ ...f, bankAccountId: v })} required /></label>
          <label>Business line
            <BusinessLineSelect lines={businessLines.data ?? []} value={f.businessLineId} onChange={(v) => setF({ ...f, businessLineId: v })} emptyLabel="As the bills" />
          </label>
          <label>Reference<input value={f.reference} onChange={(e) => setF({ ...f, reference: e.target.value })} placeholder="M-PESA code, cheque no." /></label>
          {currency !== entity!.baseCurrency && (
            <label>Rate to {entity!.baseCurrency}<input inputMode="decimal" value={f.exchangeRate} onChange={(e) => setF({ ...f, exchangeRate: e.target.value })} required /></label>
          )}
          <label>Cash paid ({currency})<input className="num" inputMode="decimal" value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} required /></label>
          <label>VAT withheld<input className="num" inputMode="decimal" value={f.withheldVat} onChange={(e) => setF({ ...f, withheldVat: e.target.value })} /></label>
          <label>Income tax withheld<input className="num" inputMode="decimal" value={f.withheldTax} onChange={(e) => setF({ ...f, withheldTax: e.target.value })} /></label>
        </div>
        {supplierId && (
          <>
            <div className="page-header">
              <h3 className="group-title">Allocate to open bills</h3>
              <button type="button" className="link" onClick={autoAllocate}>Allocate oldest first</button>
            </div>
            {invoices.length === 0 ? <Empty>This supplier has no open bills.</Empty> : (
              <table className="lines">
                <thead><tr><th>Bill</th><th>Date</th><th>Due</th><th className="num">Balance</th><th className="num" style={{ width: '10rem' }}>Allocate</th></tr></thead>
                <tbody>
                  {invoices.map((i) => (
                    <tr key={i.id}>
                      <td>{i.number} · {i.supplierInvoiceNumber}</td><td>{i.billDate}</td><td>{i.dueDate}</td>
                      <td className="num">{i.currency} {money(i.balanceDue)}</td>
                      <td><input className="num" inputMode="decimal" value={alloc[i.id] ?? ''} disabled={i.currency !== currency}
                        onChange={(e) => setAlloc({ ...alloc, [i.id]: e.target.value })} /></td>
                    </tr>
                  ))}
                </tbody>
                <tfoot><tr><td colSpan={4}>Allocated {money(allocated)} of {money(settled)}</td><td /></tr></tfoot>
              </table>
            )}
          </>
        )}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={!supplierId || settled === 0 || allocated !== settled}>Record payment</button></div>
      </form>
    </Panel>
  );
}
