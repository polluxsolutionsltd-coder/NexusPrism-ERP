import { AmountInput } from '../../components/AmountInput';
import { useState, type FormEvent, type ReactNode } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { addDays, today } from '../../format';
import { ErrorText, Panel } from '../../components/ui';
import { BusinessLineSelect } from '../../components/pickers';
import { blankLine, LineEditor, toRequestLines, type LineDraft } from '../../components/LineEditor';
import { useAccountingLookups } from '../accounting/lookups';

export interface DocumentFormValues {
  partyId: string;
  date: string;
  secondDate: string;
  currency: string;
  exchangeRate: string;
  reference: string;
  notes: string;
  /** The business line the document belongs to; lines without their own take it. */
  businessLineId: string;
  /** The project the document belongs to, if any. */
  projectId: string;
  /** The IFRS 15 revenue arrangement an invoice bills, if any. */
  revenueArrangementId?: string;
  /** A document-specific field, such as the supplier's invoice number on a bill. */
  extra: string;
  lines: LineDraft[];
}

interface ProjectOption {
  id: string;
  number: string;
  name: string;
  status: string;
  businessLineId: string | null;
}

interface Party {
  id: string;
  name: string;
  code: string;
  currency: string;
  paymentTermsDays: number;
  isActive: boolean;
}

/**
 * The header and lines form shared by quotations, invoices, purchase orders and bills.
 * `onSubmit` receives the request-ready body (without entityId).
 */
export function DocumentForm({
  title,
  partyLabel,
  partyPath,
  secondDateLabel,
  secondDateFromTerms,
  initial,
  accountLabel,
  accountType,
  submitLabel,
  onSubmit,
  onClose,
  extraFields,
  revenue = false,
}: {
  /** Sales invoices: service periods on lines and the revenue arrangement the invoice bills. */
  revenue?: boolean;
  title: string;
  partyLabel: string;
  /** API path listing parties as {customer|supplier, balance} rows or plain rows. */
  partyPath: string;
  secondDateLabel: string;
  secondDateFromTerms: boolean;
  initial?: Partial<DocumentFormValues>;
  accountLabel?: string;
  accountType?: 'INCOME' | 'EXPENSE';
  submitLabel: string;
  onSubmit: (values: DocumentFormValues, body: Record<string, unknown>) => Promise<void>;
  onClose: () => void;
  extraFields?: (values: DocumentFormValues, set: (v: Partial<DocumentFormValues>) => void) => ReactNode;
}) {
  const { api, entity, can } = useSession();
  const { accounts, businessLines } = useAccountingLookups();
  const parties = useLoad(
    () => api.get<Record<string, unknown>[]>(partyPath).then((rows) => rows.map((r) => ((r.customer ?? r.supplier ?? r) as unknown) as Party)),
    [partyPath],
  );
  const projects = useLoad(
    () => (can('projects.read') ? api.get<ProjectOption[]>(`/api/v1/projects?entityId=${entity!.id}`) : undefined),
    [entity!.id],
  );
  const [v, setV] = useState<DocumentFormValues>({
    partyId: '',
    date: today(),
    secondDate: '',
    currency: entity!.baseCurrency,
    exchangeRate: '',
    reference: '',
    notes: '',
    businessLineId: '',
    projectId: '',
    extra: '',
    lines: [blankLine()],
    ...initial,
  });
  const arrangements = useLoad(
    () => (revenue && v.partyId
      ? api.get<{ id: string; number: string; title: string; status: string }[]>(`/api/v1/revenue/arrangements?entityId=${entity!.id}&customerId=${v.partyId}`)
        .then((rows) => rows.filter((a) => a.status !== 'CANCELLED'))
      : undefined),
    [entity!.id, v.partyId, revenue],
  );
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (patch: Partial<DocumentFormValues>) => setV((cur) => ({ ...cur, ...patch }));
  const foreign = v.currency !== entity!.baseCurrency;

  function chooseParty(id: string) {
    const p = parties.data?.find((x) => x.id === id);
    set({
      partyId: id,
      currency: p?.currency ?? v.currency,
      secondDate: p && secondDateFromTerms ? addDays(v.date, p.paymentTermsDays) : v.secondDate,
    });
  }

  /** Choosing a project fills in its business line when the document has none yet. */
  function chooseProject(id: string) {
    const p = projects.data?.find((x) => x.id === id);
    set({ projectId: id, businessLineId: v.businessLineId || p?.businessLineId || '' });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await onSubmit(v, {
        currency: v.currency,
        exchangeRate: foreign ? v.exchangeRate || null : null,
        reference: v.reference || null,
        notes: v.notes || null,
        businessLineId: v.businessLineId || null,
        projectId: v.projectId || null,
        ...(revenue ? { revenueArrangementId: v.revenueArrangementId || null } : {}),
        lines: toRequestLines(v.lines),
      });
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={title} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">
            {partyLabel}
            <select value={v.partyId} onChange={(e) => chooseParty(e.target.value)} required>
              <option value="">Choose…</option>
              {(parties.data ?? []).filter((p) => p.isActive || p.id === v.partyId).map((p) => (
                <option key={p.id} value={p.id}>{p.name} ({p.code})</option>
              ))}
            </select>
          </label>
          <label>Date<input type="date" value={v.date} onChange={(e) => set({ date: e.target.value })} required /></label>
          <label>{secondDateLabel}<input type="date" value={v.secondDate} onChange={(e) => set({ secondDate: e.target.value })} /></label>
          <label>Currency<input value={v.currency} maxLength={3} onChange={(e) => set({ currency: e.target.value.toUpperCase() })} required /></label>
          {foreign && (
            <label>Rate to {entity!.baseCurrency}<AmountInput value={v.exchangeRate} onChange={(e) => set({ exchangeRate: e.target.value })} placeholder="e.g. 129.35" required /></label>
          )}
          <label>
            Business line
            <BusinessLineSelect lines={businessLines.data ?? []} value={v.businessLineId} onChange={(id) => set({ businessLineId: id })} emptyLabel="Choose…" required />
          </label>
          {(can('projects.read') || v.projectId) && (
            <label>
              Project
              <select value={v.projectId} onChange={(e) => chooseProject(e.target.value)}>
                <option value="">No project</option>
                {(projects.data ?? [])
                  .filter((p) => p.status === 'ACTIVE' || p.status === 'ON_HOLD' || p.id === v.projectId)
                  .map((p) => (
                    <option key={p.id} value={p.id}>{p.number} · {p.name}</option>
                  ))}
              </select>
            </label>
          )}
          <label className="wide">Reference<input value={v.reference} onChange={(e) => set({ reference: e.target.value })} placeholder="Customer PO or tender number" /></label>
          {revenue && (arrangements.data?.length || v.revenueArrangementId) ? (
            <label title="Its income waits in deferred revenue and is recognised as the arrangement is delivered">
              Revenue arrangement
              <select value={v.revenueArrangementId ?? ''} onChange={(e) => set({ revenueArrangementId: e.target.value })}>
                <option value="">None</option>
                {(arrangements.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.title}</option>)}
              </select>
            </label>
          ) : null}
          {extraFields?.(v, set)}
        </div>
        <LineEditor
          lines={v.lines}
          onChange={(lines) => set({ lines })}
          businessLines={businessLines.data ?? []}
          accounts={accountType ? accounts.data ?? [] : undefined}
          accountFilter={accountType ? (a) => a.type === accountType : undefined}
          accountLabel={accountLabel}
          currency={v.currency}
          lineBusinessLineLabel="Same as document"
          servicePeriods={revenue}
        />
        <label>Notes<textarea rows={2} value={v.notes} onChange={(e) => set({ notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : submitLabel}</button></div>
      </form>
    </Panel>
  );
}
