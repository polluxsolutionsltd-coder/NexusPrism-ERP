import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { AccountSelect, BusinessLineSelect } from '../../components/pickers';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { CustomerSelect, useCustomers } from '../projects/shared';
import { useAccountingLookups } from './lookups';

interface Position {
  deferredRevenueBalance: number;
  unrecognisedOnInvoices: number;
  contractLiabilities: number;
  contractAssets: number;
  dueNow: number;
  toCome: { month: string; amount: number }[];
}

interface Arrangement {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  title: string;
  transactionPrice: number;
  contractDate: string;
  status: string;
  notes: string | null;
  billed: number;
  recognised: number;
  contractAsset: number;
  contractLiability: number;
}

interface Obligation {
  id: string;
  lineNo: number;
  description: string;
  standalonePrice: number;
  allocatedPrice: number | null;
  pattern: 'OVER_TIME' | 'POINT_IN_TIME';
  startDate: string | null;
  endDate: string | null;
  satisfiedOn: string | null;
  incomeAccountId: string | null;
  incomeAccountCode: string | null;
  incomeAccountName: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  recognised: number;
}

interface ArrangementDetail {
  arrangement: Arrangement;
  obligations: Obligation[];
  invoices: { id: string; number: string; kind: string; status: string; invoiceDate: string; subtotal: number }[];
}

interface Schedule {
  id: string;
  source: string;
  invoiceId: string | null;
  invoiceNumber: string | null;
  arrangementId: string | null;
  arrangementNumber: string | null;
  customerName: string;
  description: string;
  incomeAccountCode: string;
  amount: number;
  startDate: string;
  endDate: string;
  recognised: number;
  remaining: number;
}

interface RunResult {
  journals: { journalNumber: string; date: string; lines: number; amount: number }[];
  recognised: number;
}

const STATUS_TAG: Record<string, string> = { DRAFT: 'DRAFT', ACTIVE: 'ACTIVE', CANCELLED: 'CANCELLED' };

function monthName(iso: string) {
  return new Date(`${iso}T00:00:00`).toLocaleDateString('en-KE', { month: 'short', year: 'numeric' });
}

/** IFRS 15: deferred revenue, arrangements with several promises, and the monthly recognition run. */
export function Revenue() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openId = route[2] === 'new' ? null : route[2];
  const adding = route[2] === 'new';
  const position = useLoad(() => api.get<Position>(`/api/v1/revenue/position?entityId=${entity!.id}`), [entity!.id]);
  const arrangements = useLoad(() => api.get<Arrangement[]>(`/api/v1/revenue/arrangements?entityId=${entity!.id}`), [entity!.id]);
  const schedules = useLoad(() => api.get<Schedule[]>(`/api/v1/revenue/schedules?entityId=${entity!.id}`), [entity!.id]);
  const reload = () => { position.reload(); arrangements.reload(); schedules.reload(); };
  const cur = entity!.baseCurrency;
  const p = position.data;
  return (
    <>
      <PageHeader title={`Revenue (IFRS 15) · ${entity!.name}`}>
        {can('sales.manage') && !adding && <button onClick={() => (window.location.hash = '#/accounting/revenue/new')}>New arrangement</button>}
      </PageHeader>
      <p className="muted small">
        Income is recognised as the customer gets what was promised. Invoice lines with a service period, and invoices for a
        revenue arrangement, go to deferred revenue first; the recognition run moves what is due into income.
      </p>
      <ErrorText error={position.error} />
      {p && (
        <div className="stat-row">
          <div title="The deferred revenue account: contract liabilities less contract assets"><span>Deferred revenue account, net</span><strong>{cur} {money(p.deferredRevenueBalance)}</strong>{Number(p.deferredRevenueBalance) < 0 && <span>more delivered than invoiced</span>}</div>
          <div><span>Still to recognise on invoices</span><strong>{cur} {money(p.unrecognisedOnInvoices)}</strong></div>
          <div><span>Due to recognise now</span><strong>{cur} {money(p.dueNow)}</strong></div>
          <div><span>Contract liabilities</span><strong>{cur} {money(p.contractLiabilities)}</strong></div>
          <div><span>Contract assets</span><strong>{cur} {money(p.contractAssets)}</strong></div>
        </div>
      )}
      {can('accounting.post') && <RecogniseForm onDone={reload} dueNow={p?.dueNow ?? 0} />}
      {p && p.toCome.length > 0 && (
        <details>
          <summary>Still to recognise, month by month ({cur} {money(p.toCome.reduce((s, m) => s + Number(m.amount), 0))})</summary>
          <table className="compact">
            <tbody>{p.toCome.map((m) => <tr key={m.month}><td>{monthName(m.month)}</td><td className="num">{money(m.amount)}</td></tr>)}</tbody>
          </table>
        </details>
      )}

      {adding && <ArrangementForm onClose={() => (window.location.hash = '#/accounting/revenue')} onSaved={(d) => { reload(); window.location.hash = `#/accounting/revenue/${d.arrangement.id}`; }} />}
      {openId && <ArrangementView key={openId} id={openId} onChanged={reload} />}

      <h3>Revenue arrangements</h3>
      <p className="muted small">
        Several promises sold for one price, such as a weighbridge, its installation and a year of support. The price is
        shared out by standalone selling price, and each part is recognised when or as it is delivered.
      </p>
      <ErrorText error={arrangements.error} />
      {!arrangements.data ? <Loading /> : arrangements.data.length === 0 ? <Empty>No arrangements yet.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Customer</th><th>Title</th><th>Status</th><th className="num">Price</th><th className="num">Invoiced</th><th className="num">Recognised</th><th className="num">Contract asset</th><th className="num">Contract liability</th></tr></thead>
            <tbody>
              {arrangements.data.map((a) => (
                <tr key={a.id} onClick={() => (window.location.hash = `#/accounting/revenue/${a.id}`)} className={a.id === openId ? 'selected' : ''}>
                  <td className="nowrap">{a.number}</td><td>{a.customerName}</td><td>{a.title}</td>
                  <td><StatusTag status={STATUS_TAG[a.status] ?? a.status} /></td>
                  <td className="num">{money(a.transactionPrice)}</td><td className="num">{money(a.billed)}</td>
                  <td className="num">{money(a.recognised)}</td>
                  <td className="num">{Number(a.contractAsset) ? money(a.contractAsset) : ''}</td>
                  <td className="num">{Number(a.contractLiability) ? money(a.contractLiability) : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <h3>Open schedules</h3>
      <ErrorText error={schedules.error} />
      {!schedules.data ? <Loading /> : schedules.data.length === 0 ? <Empty>Nothing is waiting to be recognised.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead><tr><th>From</th><th>Customer</th><th>What</th><th>Period</th><th>Income</th><th className="num">Amount</th><th className="num">Recognised</th><th className="num">Remaining</th></tr></thead>
            <tbody>
              {schedules.data.map((s) => (
                <tr key={s.id}>
                  <td className="nowrap">{s.arrangementId ? <a href={`#/accounting/revenue/${s.arrangementId}`}>{s.arrangementNumber}</a> : <a href="#/sales/invoices">{s.invoiceNumber}</a>}</td>
                  <td>{s.customerName}</td><td>{s.description}</td>
                  <td className="nowrap">{s.startDate === s.endDate ? s.startDate : `${s.startDate} to ${s.endDate}`}</td>
                  <td>{s.incomeAccountCode}</td>
                  <td className="num">{money(s.amount)}</td><td className="num">{money(s.recognised)}</td><td className="num">{money(s.remaining)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function RecogniseForm({ onDone, dueNow }: { onDone: () => void; dueNow: number }) {
  const { api, entity } = useSession();
  const [upTo, setUpTo] = useState(today());
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  async function run(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const res = await api.post<RunResult>('/api/v1/revenue/recognise', { entityId: entity!.id, upTo });
      setNotice(res.journals.length === 0 ? 'Nothing was due.'
        : `${entity!.baseCurrency} ${money(res.recognised)} recognised in ${res.journals.length === 1 ? 'one journal' : `${res.journals.length} journals`}: ${res.journals.map((j) => `${j.journalNumber} (${j.date})`).join(', ')}.`);
      onDone();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <form onSubmit={run} className="inline-form">
      <label>Recognise revenue due up to <input type="date" value={upTo} max={today()} onChange={(e) => setUpTo(e.target.value)} required /></label>
      <button type="submit" disabled={busy}>{busy ? 'Posting…' : 'Run recognition'}</button>
      {Number(dueNow) > 0 && <span className="muted small">{money(dueNow)} is due today.</span>}
      {notice && <p className="success">{notice}</p>}
      <ErrorText error={error} />
    </form>
  );
}

function ArrangementView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, entity, can } = useSession();
  const d = useLoad(() => api.get<ArrangementDetail>(`/api/v1/revenue/arrangements/${id}`), [id]);
  const [editing, setEditing] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [delivering, setDelivering] = useState<{ id: string; date: string } | null>(null);
  const close = () => (window.location.hash = '#/accounting/revenue');
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const a = d.data.arrangement;
  const manage = can('sales.manage');
  const cur = entity!.baseCurrency;
  async function act(fn: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await fn();
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (editing) {
    return <ArrangementForm arrangement={d.data} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />;
  }
  const ssp = d.data.obligations.reduce((s, o) => s + Number(o.standalonePrice), 0);
  return (
    <Panel title={`${a.number} · ${a.title}`} onClose={close}>
      <div className="detail-grid">
        <div><span>Customer</span>{a.customerName}</div>
        <div><span>Status</span><StatusTag status={STATUS_TAG[a.status] ?? a.status} /></div>
        <div><span>Contract date</span>{a.contractDate}</div>
        <div><span>Price before VAT</span>{cur} {money(a.transactionPrice)}</div>
        <div><span>Invoiced</span>{cur} {money(a.billed)}</div>
        <div><span>Recognised</span>{cur} {money(a.recognised)}</div>
        {Number(a.contractAsset) > 0 && <div><span>Contract asset</span>{cur} {money(a.contractAsset)} <span className="inline-note">delivered, not yet invoiced</span></div>}
        {Number(a.contractLiability) > 0 && <div><span>Contract liability</span>{cur} {money(a.contractLiability)} <span className="inline-note">invoiced, not yet delivered</span></div>}
      </div>
      {a.notes && <p className="pre">{a.notes}</p>}
      <h4 className="group-title">What was promised</h4>
      <div className="scroll-x">
        <table>
          <thead><tr><th>Obligation</th><th>Recognised</th><th className="num">Standalone price</th><th className="num">Allocated</th><th className="num">Recognised so far</th><th>Income account</th>{manage && a.status === 'ACTIVE' && <th />}</tr></thead>
          <tbody>
            {d.data.obligations.map((o) => (
              <tr key={o.id}>
                <td>{o.description}{o.businessLineName && <div className="inline-note">{o.businessLineName}</div>}</td>
                <td className="nowrap">{o.pattern === 'OVER_TIME' ? `Over ${o.startDate} to ${o.endDate}` : o.satisfiedOn ? `Delivered ${o.satisfiedOn}` : 'When delivered'}</td>
                <td className="num">{money(o.standalonePrice)}{a.status === 'DRAFT' && ssp > 0 && <div className="inline-note">≈ {money((Number(a.transactionPrice) * Number(o.standalonePrice)) / ssp)}</div>}</td>
                <td className="num">{o.allocatedPrice == null ? '' : money(o.allocatedPrice)}</td>
                <td className="num">{money(o.recognised)}</td>
                <td>{o.incomeAccountCode ? `${o.incomeAccountCode} ${o.incomeAccountName}` : 'Sales'}</td>
                {manage && a.status === 'ACTIVE' && (
                  <td className="nowrap">
                    {o.pattern === 'POINT_IN_TIME' && !o.satisfiedOn && (delivering?.id === o.id ? (
                      <>
                        <input type="date" value={delivering.date} max={today()} onChange={(e) => setDelivering({ id: o.id, date: e.target.value })} aria-label="Delivered on" />{' '}
                        <button disabled={busy} onClick={() => act(async () => {
                          await api.post(`/api/v1/revenue/arrangements/${id}/obligations/${o.id}/satisfy`, { date: delivering.date });
                          setDelivering(null);
                        })}>Save</button>
                      </>
                    ) : <button className="link" onClick={() => setDelivering({ id: o.id, date: today() })}>Mark delivered</button>)}
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <h4 className="group-title">Invoices</h4>
      {d.data.invoices.length === 0 ? <p className="inline-note">None yet. Choose this arrangement on a sales invoice for {a.customerName}.</p> : (
        <table className="compact">
          <tbody>
            {d.data.invoices.map((i) => (
              <tr key={i.id}><td><a href="#/sales/invoices">{i.number}</a></td><td>{i.kind === 'CREDIT_NOTE' ? 'Credit note' : 'Invoice'}</td><td>{i.invoiceDate}</td><td><StatusTag status={i.status} /></td><td className="num">{money(i.kind === 'CREDIT_NOTE' ? -i.subtotal : i.subtotal)}</td></tr>
            ))}
          </tbody>
        </table>
      )}
      <ErrorText error={error} />
      {manage && a.status !== 'CANCELLED' && (
        <div className="form-actions">
          <button className="secondary" disabled={busy} onClick={() => confirm(`Cancel ${a.number}?`) && act(() => api.post(`/api/v1/revenue/arrangements/${id}/cancel`, {}))}>Cancel arrangement</button>
          {a.status === 'DRAFT' && <button className="secondary" onClick={() => setEditing(true)}>Edit</button>}
          {a.status === 'DRAFT' && (
            <button disabled={busy} onClick={() => confirm('Share out the price and start recognising? The arrangement cannot be edited after this.') && act(() => api.post(`/api/v1/revenue/arrangements/${id}/activate`, {}))}>Activate</button>
          )}
        </div>
      )}
    </Panel>
  );
}

interface ObligationDraft {
  description: string;
  standalonePrice: string;
  pattern: 'OVER_TIME' | 'POINT_IN_TIME';
  startDate: string;
  endDate: string;
  incomeAccountId: string;
  businessLineId: string;
}

const blankObligation = (): ObligationDraft => ({ description: '', standalonePrice: '', pattern: 'POINT_IN_TIME', startDate: '', endDate: '', incomeAccountId: '', businessLineId: '' });

function ArrangementForm({ arrangement, onClose, onSaved }: { arrangement?: ArrangementDetail; onClose: () => void; onSaved: (d: ArrangementDetail) => void }) {
  const { api, entity } = useSession();
  const customers = useCustomers();
  const { accounts, businessLines } = useAccountingLookups();
  const a = arrangement?.arrangement;
  const [f, setF] = useState({
    customerId: a?.customerId ?? '', title: a?.title ?? '', transactionPrice: a ? String(a.transactionPrice) : '',
    contractDate: a?.contractDate ?? today(), notes: a?.notes ?? '',
  });
  const [obligations, setObligations] = useState<ObligationDraft[]>(arrangement
    ? arrangement.obligations.map((o) => ({
      description: o.description, standalonePrice: String(o.standalonePrice), pattern: o.pattern, startDate: o.startDate ?? '',
      endDate: o.endDate ?? '', incomeAccountId: o.incomeAccountId ?? '', businessLineId: o.businessLineId ?? '',
    }))
    : [blankObligation()]);
  const [error, setError] = useState<string | null>(null);
  const update = (i: number, patch: Partial<ObligationDraft>) => setObligations(obligations.map((o, j) => (j === i ? { ...o, ...patch } : o)));
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      ...f, entityId: a?.legalEntityId ?? entity!.id, transactionPrice: f.transactionPrice.replace(/,/g, ''),
      obligations: obligations.filter((o) => o.description.trim()).map((o) => ({
        description: o.description, standalonePrice: o.standalonePrice.replace(/,/g, '') || '0', pattern: o.pattern,
        startDate: o.pattern === 'OVER_TIME' ? o.startDate || null : null, endDate: o.pattern === 'OVER_TIME' ? o.endDate || null : null,
        incomeAccountId: o.incomeAccountId || null, businessLineId: o.businessLineId || null,
      })),
    };
    try {
      onSaved(a ? await api.put<ArrangementDetail>(`/api/v1/revenue/arrangements/${a.id}`, body)
        : await api.post<ArrangementDetail>('/api/v1/revenue/arrangements', body));
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={a ? `Edit ${a.number}` : 'New revenue arrangement'} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">Customer
            <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => setF({ ...f, customerId: id })} emptyLabel="Choose customer…" required />
          </label>
          <label className="wide">Title<input value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} required placeholder="e.g. Mombasa weighbridge supply, install and support" /></label>
          <label>Price before VAT ({entity!.baseCurrency})<AmountInput value={f.transactionPrice} onChange={(e) => setF({ ...f, transactionPrice: e.target.value })} required /></label>
          <label>Contract date<input type="date" value={f.contractDate} onChange={(e) => setF({ ...f, contractDate: e.target.value })} required /></label>
        </div>
        <h4 className="group-title">What is promised</h4>
        <p className="muted small">List each distinct thing the customer gets, with what it would sell for on its own. The price is shared out in proportion.</p>
        <div className="scroll-x">
          <table className="lines">
            <thead><tr><th style={{ minWidth: '14rem' }}>Description</th><th className="num">Standalone price</th><th>Recognised</th><th>Period</th><th>Income account</th><th>Business line</th><th /></tr></thead>
            <tbody>
              {obligations.map((o, i) => (
                <tr key={i}>
                  <td><input value={o.description} onChange={(e) => update(i, { description: e.target.value })} placeholder="e.g. Weighbridge WB-80" /></td>
                  <td><AmountInput className="num" value={o.standalonePrice} onChange={(e) => update(i, { standalonePrice: e.target.value })} /></td>
                  <td>
                    <select value={o.pattern} onChange={(e) => update(i, { pattern: e.target.value as ObligationDraft['pattern'] })}>
                      <option value="POINT_IN_TIME">When delivered</option>
                      <option value="OVER_TIME">Over a period</option>
                    </select>
                  </td>
                  <td className="nowrap">{o.pattern === 'OVER_TIME' && (
                    <>
                      <input type="date" value={o.startDate} onChange={(e) => update(i, { startDate: e.target.value })} aria-label="From" required />{' '}to{' '}
                      <input type="date" value={o.endDate} onChange={(e) => update(i, { endDate: e.target.value })} aria-label="To" required />
                    </>
                  )}</td>
                  <td><AccountSelect accounts={accounts.data ?? []} filter={(x) => x.type === 'INCOME'} value={o.incomeAccountId} onChange={(v) => update(i, { incomeAccountId: v })} /></td>
                  <td><BusinessLineSelect lines={businessLines.data ?? []} value={o.businessLineId} onChange={(v) => update(i, { businessLineId: v })} emptyLabel="None" /></td>
                  <td>{obligations.length > 1 && <button type="button" className="link" onClick={() => setObligations(obligations.filter((_, j) => j !== i))}>Remove</button>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p><button type="button" className="link" onClick={() => setObligations([...obligations, blankObligation()])}>Add obligation</button></p>
        <label>Notes<textarea rows={2} value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save draft</button></div>
      </form>
    </Panel>
  );
}
