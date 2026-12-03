import { AmountInput } from '../../components/AmountInput';
import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { today } from '../../format';
import { ErrorText, Panel } from '../../components/ui';
import { BusinessLineSelect } from '../../components/pickers';
import { useAccountingLookups } from '../accounting/lookups';
import type { Agent } from './types';

/**
 * A new commission agreement. Pass `quotationId` or `invoiceId` (with `customerId`) to tie a
 * one-off commission to that document.
 */
export function AgreementForm({ customerId, quotationId, invoiceId, businessLineId, onClose, onSaved }: {
  customerId?: string;
  quotationId?: string;
  invoiceId?: string;
  businessLineId?: string | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const { api, entity } = useSession();
  const { businessLines } = useAccountingLookups();
  const agents = useLoad(() => api.get<Agent[]>('/api/v1/commissions/agents'), []);
  const customers = useLoad(
    () => (customerId ? undefined : api.get<{ customer: { id: string; name: string; code: string; isActive: boolean } }[]>(`/api/v1/sales/customers?entityId=${entity!.id}`)),
    [entity!.id, customerId],
  );
  const forDocument = Boolean(quotationId || invoiceId);
  const [f, setF] = useState({
    agentId: '',
    customerId: customerId ?? '',
    businessLineId: forDocument ? '' : businessLineId ?? '',
    basis: 'PERCENT',
    rate: '',
    fixedAmount: '',
    term: forDocument ? 'ONE_OFF' : 'RECURRING',
    payableOn: 'PAYMENT',
    startDate: forDocument ? '' : today(),
    endDate: '',
    notes: '',
  });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (patch: Partial<typeof f>) => setF((cur) => ({ ...cur, ...patch }));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.post('/api/v1/commissions/agreements', {
        entityId: entity!.id,
        agentId: f.agentId,
        customerId: f.customerId || null,
        businessLineId: f.businessLineId || null,
        basis: f.basis,
        rate: f.basis === 'PERCENT' ? f.rate : null,
        fixedAmount: f.basis === 'FIXED' ? f.fixedAmount : null,
        term: f.term,
        payableOn: f.payableOn,
        quotationId: f.term === 'ONE_OFF' ? quotationId ?? null : null,
        invoiceId: f.term === 'ONE_OFF' ? invoiceId ?? null : null,
        startDate: f.startDate || null,
        endDate: f.endDate || null,
        notes: f.notes || null,
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={forDocument ? 'Add a commission for this document' : 'New commission agreement'} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">Agent who brought the business
            <select value={f.agentId} onChange={(e) => set({ agentId: e.target.value })} required>
              <option value="">Choose…</option>
              {(agents.data ?? []).filter((a) => a.isActive).map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
            </select>
          </label>
          {!customerId && (
            <label className="wide">Customer they introduced
              <select value={f.customerId} onChange={(e) => set({ customerId: e.target.value })} required>
                <option value="">Choose…</option>
                {(customers.data ?? []).filter((c) => c.customer.isActive).map(({ customer: c }) => <option key={c.id} value={c.id}>{c.name} ({c.code})</option>)}
              </select>
            </label>
          )}
          <label>Commission
            <select value={f.basis} onChange={(e) => set({ basis: e.target.value })}>
              <option value="PERCENT">Percentage before VAT</option>
              <option value="FIXED">Fixed per invoice</option>
            </select>
          </label>
          {f.basis === 'PERCENT'
            ? <label>Rate %<AmountInput className="num" value={f.rate} onChange={(e) => set({ rate: e.target.value })} placeholder="e.g. 5" required /></label>
            : <label>Amount ({entity!.baseCurrency})<AmountInput className="num" value={f.fixedAmount} onChange={(e) => set({ fixedAmount: e.target.value })} required /></label>}
          <label>How long
            <select value={f.term} onChange={(e) => set({ term: e.target.value })}>
              <option value="RECURRING">Every invoice, ongoing</option>
              <option value="ONE_OFF">{forDocument ? 'Once, on this document' : 'Once, on the next invoice'}</option>
            </select>
          </label>
          <label>Due
            <select value={f.payableOn} onChange={(e) => set({ payableOn: e.target.value })}>
              <option value="PAYMENT">As the customer pays</option>
              <option value="INVOICE">When the invoice is posted</option>
            </select>
          </label>
          <label>Business line
            <BusinessLineSelect lines={businessLines.data ?? []} value={f.businessLineId} onChange={(v) => set({ businessLineId: v })} emptyLabel="All their work" />
          </label>
          {f.term === 'RECURRING' && (
            <>
              <label>From<input type="date" value={f.startDate} onChange={(e) => set({ startDate: e.target.value })} required /></label>
              <label>Until (optional)<input type="date" value={f.endDate} onChange={(e) => set({ endDate: e.target.value })} /></label>
            </>
          )}
          <label className="wide">Notes<input value={f.notes} onChange={(e) => set({ notes: e.target.value })} placeholder="e.g. as agreed in the introducer letter of 3 Dec" /></label>
        </div>
        <p className="muted">
          Commission is worked out in {entity!.baseCurrency} on each posted invoice. Credit notes reduce it, and it is paid
          through a bill from the agent under Purchasing, where withholding tax can be deducted.
        </p>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : 'Save agreement'}</button></div>
      </form>
    </Panel>
  );
}
