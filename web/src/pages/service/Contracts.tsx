import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { useTaxCodes } from '../../components/LineEditor';
import { BusinessLineSelect } from '../../components/pickers';
import { Attachments } from '../../components/Attachments';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { useAccountingLookups } from '../accounting/lookups';
import { CustomerSelect, useCustomers } from '../projects/shared';
import {
  ASSET_CATEGORIES, CONTRACT_FREQUENCIES, CONTRACT_KINDS, CONTRACT_STATES, COVERAGE, PRIORITIES, label,
  type Asset, type Contract, type ContractDetail, type Invoiced, type Sla,
} from './types';

const STATE_TAG: Record<string, string> = { ACTIVE: 'ACTIVE', NOT_STARTED: 'PLANNED', SUSPENDED: 'ON_HOLD', ENDED: 'ENDED', CANCELLED: 'CANCELLED' };

/** AMC, support, SaaS and warranty contracts, and their recurring billing. */
export function Contracts() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openId = route[2];
  const customers = useCustomers();
  const [customerId, setCustomerId] = useState('');
  const [state, setState] = useState('');
  const [adding, setAdding] = useState(false);
  const [billing, setBilling] = useState(false);
  const list = useLoad(
    () => api.get<Contract[]>(`/api/v1/service/contracts${qs({ entityId: entity!.id, customerId, state })}`),
    [entity!.id, customerId, state],
  );
  const cur = entity!.baseCurrency;
  const live = (list.data ?? []).filter((c) => c.state === 'ACTIVE');
  const annual = live.reduce((s, c) => s + Number(c.annualValue), 0);
  const endingSoon = (list.data ?? []).filter((c) => c.endsSoon && !c.renewedToNumber).length;

  return (
    <>
      <PageHeader title={`Service contracts · ${entity!.name}`}>
        <CustomerSelect customers={customers.data ?? []} value={customerId} onChange={setCustomerId} emptyLabel="All customers" />
        <select value={state} onChange={(e) => setState(e.target.value)} aria-label="Status">
          <option value="">All statuses</option>
          {CONTRACT_STATES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        {can('sales.manage') && <button className="secondary" onClick={() => setBilling(!billing)}>Bill contracts due</button>}
        {can('service.manage') && !adding && <button onClick={() => setAdding(true)}>New contract</button>}
      </PageHeader>
      {list.data && (
        <div className="stat-row">
          <div><span>Active contracts</span><strong>{live.length}</strong></div>
          <div><span>Annual value ({cur}, before VAT)</span><strong>{money(annual)}</strong></div>
          <div><span>Ending in the next 60 days, not renewed</span><strong className={endingSoon ? 'negative' : ''}>{endingSoon}</strong></div>
        </div>
      )}
      {billing && <BillingRun onClose={() => setBilling(false)} onDone={list.reload} />}
      {adding && <ContractForm onClose={() => setAdding(false)} onSaved={(c) => { setAdding(false); list.reload(); window.location.hash = `#/service/contracts/${c.contract.id}`; }} />}
      {openId && <ContractView id={openId} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No service contracts yet.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Contract</th><th>Customer</th><th>Runs</th><th className="num">Fee ({cur})</th><th>Assets</th><th>Next to invoice</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((c) => (
                <tr key={c.id} onClick={() => (window.location.hash = `#/service/contracts/${c.id}`)} className={c.id === openId ? 'selected' : ''}>
                  <td className="nowrap">{c.number}</td>
                  <td>{c.title}<div className="inline-note">{label(CONTRACT_KINDS, c.kind)}</div></td>
                  <td>{c.customerName}</td>
                  <td>{c.startDate} to {c.endDate ?? 'ongoing'}{c.endsSoon && !c.renewedToNumber && <span className="tag tone-bad">ends soon</span>}{c.renewedToNumber && <div className="inline-note">Renewed as {c.renewedToNumber}</div>}</td>
                  <td className="num">{money(c.amount)} <span className="muted">{label(CONTRACT_FREQUENCIES, c.frequency).toLowerCase()}</span></td>
                  <td>{c.assetCount}</td>
                  <td>{c.nextPeriodStart && c.state !== 'CANCELLED' ? `${c.nextPeriodStart} to ${c.nextPeriodEnd}` : <span className="muted">All invoiced</span>}</td>
                  <td><StatusTag status={STATE_TAG[c.state] ?? c.state} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

/** Invoices every contract with a period that has started, one draft invoice per contract. */
function BillingRun({ onClose, onDone }: { onClose: () => void; onDone: () => void }) {
  const { api, entity } = useSession();
  const [asOf, setAsOf] = useState(today());
  const [invoiceDate, setInvoiceDate] = useState(today());
  const due = useLoad(() => api.get<Contract[]>(`/api/v1/service/contracts/billing/due${qs({ entityId: entity!.id, asOf })}`), [entity!.id, asOf]);
  const [result, setResult] = useState<{ invoiced: Invoiced[]; skipped: string[] } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  async function run() {
    setBusy(true);
    setError(null);
    try {
      setResult(await api.post('/api/v1/service/contracts/billing/run', { entityId: entity!.id, asOf, invoiceDate }));
      due.reload();
      onDone();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Panel title="Bill contracts due" onClose={onClose}>
      <p className="inline-note">Contracts are billed in advance: a period is due once it has started. Each contract gets one draft invoice covering every period due, for Sales to check and post.</p>
      <div className="grid-form">
        <label>Periods started by<input type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} /></label>
        <label>Invoice date<input type="date" value={invoiceDate} onChange={(e) => setInvoiceDate(e.target.value)} /></label>
      </div>
      <ErrorText error={error ?? due.error} />
      {!due.data ? <Loading /> : due.data.length === 0 ? <Empty>No contract has a period due.</Empty> : (
        <>
          <table>
            <thead><tr><th>Contract</th><th>Customer</th><th>Next period</th><th className="num">Fee</th></tr></thead>
            <tbody>
              {due.data.map((c) => (
                <tr key={c.id}><td>{c.number} · {c.title}</td><td>{c.customerName}</td><td>{c.nextPeriodStart} to {c.nextPeriodEnd}</td><td className="num">{money(c.nextPeriodAmount)}</td></tr>
              ))}
            </tbody>
          </table>
          <div className="form-actions"><button disabled={busy} onClick={run}>{busy ? 'Billing…' : `Make draft invoices for ${due.data.length} contracts`}</button></div>
        </>
      )}
      {result && (
        <>
          {result.invoiced.length > 0 && (
            <p className="success">
              {result.invoiced.length} draft invoices are ready in <a href="#/sales/invoices">Sales</a>: {result.invoiced.map((i) => `${i.invoiceNumber} (${i.contractNumber}, ${money(i.amount)})`).join(', ')}.
            </p>
          )}
          {result.skipped.length > 0 && <p className="inline-note">Not billed: {result.skipped.join('; ')}.</p>}
        </>
      )}
    </Panel>
  );
}

function ContractView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const taxCodes = useTaxCodes();
  const { api, can, entity } = useSession();
  const d = useLoad(() => api.get<ContractDetail>(`/api/v1/service/contracts/${id}`), [id]);
  const [editing, setEditing] = useState(false);
  const [choosing, setChoosing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const close = () => (window.location.hash = '#/service/contracts');
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const c = d.data.contract;
  const manage = can('service.manage');
  const cur = entity!.baseCurrency;

  async function act(fn: () => Promise<unknown>) {
    setError(null);
    setNotice(null);
    setBusy(true);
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
    return <ContractForm contract={d.data} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />;
  }
  return (
    <Panel title={`${c.number} · ${c.title}`} onClose={close}>
      <div className="detail-grid">
        <div><span>Customer</span>{c.customerName}</div>
        <div><span>Type</span>{label(CONTRACT_KINDS, c.kind)}</div>
        <div><span>Status</span><StatusTag status={STATE_TAG[c.state] ?? c.state} /></div>
        <div><span>Runs</span>{c.startDate} to {c.endDate ?? 'ongoing'}</div>
        <div><span>Fee before VAT</span>{cur} {money(c.amount)} {label(CONTRACT_FREQUENCIES, c.frequency).toLowerCase()}</div>
        <div><span>A year</span>{cur} {money(c.annualValue)}</div>
        <div><span>VAT</span>{taxCodes.find(([k]) => k === c.taxCode)?.[1] ?? c.taxCode}</div>
        {c.businessLineName && <div><span>Business line</span>{c.businessLineName}</div>}
        {c.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${c.projectId}`}>{c.projectNumber}</a></div>}
        <div><span>Support hours</span>{label(COVERAGE, c.coverage)}</div>
        <div><span>Maintenance visits a year</span>{c.pmVisitsPerYear}</div>
        {c.usageMetric && <div><span>Metered usage</span>{Number(c.usageIncluded).toLocaleString('en-KE')} {c.usageMetric} included a period, then {cur} {money(c.usageRate)} each</div>}
        {c.renewedFromNumber && <div><span>Renews</span><a href={`#/service/contracts/${c.renewedFromId}`}>{c.renewedFromNumber}</a></div>}
        {c.renewedToNumber && <div><span>Renewed as</span>{c.renewedToNumber}</div>}
        <div><span>Invoiced so far</span>{cur} {money(c.invoicedToDate)}</div>
      </div>
      {c.notes && <p className="pre">{c.notes}</p>}

      <h4 className="group-title">Response and resolution times (hours)</h4>
      <SlaTable sla={c.sla} />

      <div className="page-header">
        <h4 className="group-title">Assets covered ({d.data.assets.length})</h4>
        {manage && c.status !== 'CANCELLED' && !choosing && <button className="secondary" onClick={() => setChoosing(true)}>Choose assets</button>}
      </div>
      {choosing && (
        <AssetChooser contract={c} chosen={d.data.assets.map((a) => a.id)} onClose={() => setChoosing(false)}
          onSave={(ids) => act(async () => { await api.put(`/api/v1/service/contracts/${id}/assets`, { assetIds: ids }); setChoosing(false); })} />
      )}
      {d.data.assets.length === 0 ? <p className="inline-note">No assets on this contract yet.</p> : (
        <table>
          <thead><tr><th>Asset</th><th>Category</th><th>Site and location</th><th>Serial</th></tr></thead>
          <tbody>
            {d.data.assets.map((a) => (
              <tr key={a.id}>
                <td><a href={`#/service/assets/${a.id}`}>{a.number}</a> · {a.name}</td><td>{label(ASSET_CATEGORIES, a.category)}</td>
                <td>{a.site ?? ''}{a.location ? ` · ${a.location}` : ''}</td><td>{a.serial ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {manage && c.pmVisitsPerYear > 0 && c.status !== 'CANCELLED' && d.data.assets.length > 0 && (
        <p>
          {c.pmVisitsPerYear} maintenance visits a year are included.{' '}
          <button className="link" disabled={busy} onClick={() => act(async () => {
            const res = await api.post<{ added: number; alreadyPlanned: number }>('/api/v1/service/maintenance/plans/from-contract', { contractId: id });
            setNotice(res.added === 0 ? 'Every asset on this contract already has a maintenance plan.' : `${res.added} maintenance plans added, every ${Math.max(1, Math.floor(12 / c.pmVisitsPerYear))} months. See Maintenance and calibration.`);
          })}>Plan maintenance visits for these assets</button>
        </p>
      )}
      <h4 className="group-title">Invoices</h4>
      {c.nextPeriodStart && c.status === 'ACTIVE' && (
        <p>
          Next period: {c.nextPeriodStart} to {c.nextPeriodEnd}, {cur} {money(c.nextPeriodAmount)} before VAT.{' '}
          {can('sales.manage') && (
            <button className="link" disabled={busy} onClick={() => act(async () => {
              const res = await api.post<Invoiced>(`/api/v1/service/contracts/${id}/invoice`, {});
              setNotice(`Draft invoice ${res.invoiceNumber} for ${money(res.amount)} before VAT is ready in Sales to check and post.`);
            })}>Invoice this period now</button>
          )}
        </p>
      )}
      {notice && <p className="success">{notice}</p>}
      {d.data.billings.length === 0 ? <p className="inline-note">Nothing invoiced yet.</p> : (
        <table>
          <thead><tr><th>Invoice</th><th>Date</th><th>Period</th><th>Status</th><th className="num">Before VAT</th></tr></thead>
          <tbody>
            {d.data.billings.map((b) => (
              <tr key={b.id} className={b.invoiceStatus === 'CANCELLED' ? 'muted' : ''}>
                <td><a href="#/sales/invoices">{b.invoiceNumber}</a></td><td>{b.invoiceDate}</td><td>{b.periodStart} to {b.periodEnd}</td>
                <td><StatusTag status={b.invoiceStatus} /></td><td className="num">{money(b.amount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      {(c.usageMetric || d.data.usageBillings.length > 0) && (
        <>
          <h4 className="group-title">Usage billed</h4>
          {d.data.usageBillings.length === 0 ? <p className="inline-note">No period has been billed for usage yet. Usage is billed after each period ends, from Service, Device health.</p> : (
            <table>
              <thead><tr><th>Period</th><th className="num">Used</th><th className="num">Included</th><th className="num">Rate</th><th className="num">Before VAT</th><th>Invoice</th></tr></thead>
              <tbody>
                {d.data.usageBillings.map((b) => (
                  <tr key={b.id} className={b.invoiceStatus === 'CANCELLED' ? 'muted' : ''}>
                    <td>{b.periodStart} to {b.periodEnd}</td><td className="num">{Number(b.quantity).toLocaleString('en-KE')} {b.metric}</td>
                    <td className="num">{Number(b.included).toLocaleString('en-KE')}</td><td className="num">{money(b.rate)}</td><td className="num">{money(b.amount)}</td>
                    <td>{b.invoiceNumber ? <><a href="#/sales/invoices">{b.invoiceNumber}</a> <StatusTag status={b.invoiceStatus ?? ''} /></> : <span className="muted">Within allowance</span>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}

      <Attachments recordType="SERVICE_CONTRACT" recordId={c.id} manage={manage} intro="The signed contract, the customer's LPO and renewal letters." />
      <ErrorText error={error} />
      {manage && (
        <div className="form-actions">
          {Number(c.invoicedToDate) === 0 && d.data.billings.every((b) => b.invoiceStatus === 'CANCELLED') && !c.renewedToNumber && (
            <button className="secondary" disabled={busy} onClick={() => confirm(`Delete ${c.number}?`) && act(async () => { await api.del(`/api/v1/service/contracts/${id}`); close(); })}>Delete</button>
          )}
          {c.status === 'ACTIVE' && <button className="secondary" disabled={busy} onClick={() => act(() => api.post(`/api/v1/service/contracts/${id}/status`, { status: 'SUSPENDED' }))}>Suspend</button>}
          {c.status === 'SUSPENDED' && <button className="secondary" disabled={busy} onClick={() => act(() => api.post(`/api/v1/service/contracts/${id}/status`, { status: 'ACTIVE' }))}>Reactivate</button>}
          {c.status !== 'CANCELLED' && (
            <button className="secondary" disabled={busy} onClick={() => confirm(`Cancel ${c.number}? It will not be billed again and cannot be reactivated.`) && act(() => api.post(`/api/v1/service/contracts/${id}/status`, { status: 'CANCELLED' }))}>Cancel contract</button>
          )}
          {!c.renewedToNumber && (
            <button className="secondary" disabled={busy} onClick={() => {
              const start = c.endDate ? null : prompt('This contract has no end date. Start date of the new contract (YYYY-MM-DD):', today());
              if (!c.endDate && !start) return;
              act(async () => {
                const res = await api.post<ContractDetail>(`/api/v1/service/contracts/${id}/renew`, start ? { startDate: start } : {});
                window.location.hash = `#/service/contracts/${res.contract.id}`;
              });
            }}>Renew</button>
          )}
          <button onClick={() => setEditing(true)}>Edit</button>
        </div>
      )}
    </Panel>
  );
}

function SlaTable({ sla }: { sla: Sla }) {
  const rows: [string, number, number][] = [
    ['CRITICAL', sla.responseCritical, sla.resolveCritical],
    ['HIGH', sla.responseHigh, sla.resolveHigh],
    ['NORMAL', sla.responseNormal, sla.resolveNormal],
    ['LOW', sla.responseLow, sla.resolveLow],
  ];
  return (
    <table className="compact">
      <thead><tr><th>Priority</th><th className="num">Respond within</th><th className="num">Resolve within</th></tr></thead>
      <tbody>{rows.map(([p, r, x]) => <tr key={p}><td>{label(PRIORITIES, p)}</td><td className="num">{r}</td><td className="num">{x}</td></tr>)}</tbody>
    </table>
  );
}

function AssetChooser({ contract, chosen, onSave, onClose }: { contract: Contract; chosen: string[]; onSave: (ids: string[]) => void; onClose: () => void }) {
  const { api } = useSession();
  const assets = useLoad(() => api.get<Asset[]>(`/api/v1/service/assets${qs({ entityId: contract.legalEntityId, customerId: contract.customerId })}`), [contract.id]);
  const [ids, setIds] = useState<string[]>(chosen);
  const toggle = (id: string) => setIds(ids.includes(id) ? ids.filter((x) => x !== id) : [...ids, id]);
  const usable = (assets.data ?? []).filter((a) => a.status !== 'RETIRED' || ids.includes(a.id));
  return (
    <Panel title={`Assets of ${contract.customerName}`} onClose={onClose}>
      <ErrorText error={assets.error} />
      {!assets.data ? <Loading /> : usable.length === 0 ? <Empty>This customer has no assets yet. Add them under Installed base.</Empty> : (
        <>
          <p><button type="button" className="link" onClick={() => setIds(usable.map((a) => a.id))}>Select all</button> <button type="button" className="link" onClick={() => setIds([])}>Clear</button></p>
          <table>
            <tbody>
              {usable.map((a) => (
                <tr key={a.id}>
                  <td><input type="checkbox" checked={ids.includes(a.id)} onChange={() => toggle(a.id)} aria-label={a.number} /></td>
                  <td>{a.number} · {a.name}</td><td>{label(ASSET_CATEGORIES, a.category)}</td><td>{a.site ?? ''}</td>
                  <td className="muted">{a.contractNumbers && a.contractNumbers !== contract.number ? `Also on ${a.contractNumbers}` : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
      <div className="form-actions"><button onClick={() => onSave(ids)}>Save {ids.length} assets</button></div>
    </Panel>
  );
}

const DEFAULT_SLA: Sla = { responseCritical: 2, resolveCritical: 8, responseHigh: 4, resolveHigh: 24, responseNormal: 8, resolveNormal: 72, responseLow: 24, resolveLow: 168 };

function ContractForm({ contract, onClose, onSaved }: { contract?: ContractDetail; onClose: () => void; onSaved: (c: ContractDetail) => void }) {
  const taxCodes = useTaxCodes();
  const { api, entity } = useSession();
  const customers = useCustomers();
  const { businessLines } = useAccountingLookups();
  const c = contract?.contract;
  const [f, setF] = useState({
    customerId: c?.customerId ?? '', title: c?.title ?? '', kind: c?.kind ?? 'AMC', businessLineId: c?.businessLineId ?? '',
    startDate: c?.startDate ?? today(), endDate: c?.endDate ?? '', amount: c ? String(c.amount) : '', taxCode: c?.taxCode ?? 'B',
    frequency: c?.frequency ?? 'MONTHLY', coverage: c?.coverage ?? 'BUSINESS', pmVisitsPerYear: String(c?.pmVisitsPerYear ?? 0), notes: c?.notes ?? '',
    usageMetric: c?.usageMetric ?? '', usageIncluded: c?.usageMetric ? String(c.usageIncluded) : '', usageRate: c?.usageRate != null ? String(c.usageRate) : '',
  });
  const [sla, setSla] = useState<Sla>(c?.sla ?? DEFAULT_SLA);
  const [error, setError] = useState<string | null>(null);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      ...f, entityId: c?.legalEntityId ?? entity!.id, projectId: c?.projectId ?? null, amount: f.amount.replace(/,/g, ''),
      endDate: f.endDate || null, businessLineId: f.businessLineId || null, pmVisitsPerYear: Number(f.pmVisitsPerYear || 0), sla,
      usageMetric: f.usageMetric.trim() || null, usageIncluded: f.usageMetric.trim() ? f.usageIncluded.replace(/,/g, '') || '0' : null,
      usageRate: f.usageMetric.trim() ? f.usageRate.replace(/,/g, '') || null : null,
    };
    try {
      const res = c ? await api.put<ContractDetail>(`/api/v1/service/contracts/${c.id}`, body) : await api.post<ContractDetail>('/api/v1/service/contracts', body);
      onSaved(res);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const slaInput = (k: keyof Sla) => (
    <input inputMode="numeric" value={String(sla[k])} onChange={(e) => setSla({ ...sla, [k]: Number(e.target.value.replace(/\D/g, '')) })} aria-label={k} />
  );
  return (
    <Panel title={c ? `Edit ${c.number}` : 'New service contract'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Customer
          <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id })} emptyLabel="Choose customer…" required />
        </label>
        <label className="wide">Title<input value={f.title} onChange={(e) => set({ title: e.target.value })} required placeholder="e.g. Data centre AMC 2027" /></label>
        <label>Type
          <select value={f.kind} onChange={(e) => set({ kind: e.target.value })}>
            {CONTRACT_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Business line
          <BusinessLineSelect lines={businessLines.data ?? []} value={f.businessLineId} onChange={(id) => set({ businessLineId: id })} />
        </label>
        <label>Starts<input type="date" value={f.startDate} onChange={(e) => set({ startDate: e.target.value })} required /></label>
        <label>Ends<input type="date" value={f.endDate} onChange={(e) => set({ endDate: e.target.value })} /></label>
        <label>Fee before VAT<AmountInput value={f.amount} onChange={(e) => set({ amount: e.target.value })} required /></label>
        <label>Billed
          <select value={f.frequency} onChange={(e) => set({ frequency: e.target.value })}>
            {CONTRACT_FREQUENCIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>VAT
          <select value={f.taxCode} onChange={(e) => set({ taxCode: e.target.value })}>
            {taxCodes.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Support hours
          <select value={f.coverage} onChange={(e) => set({ coverage: e.target.value })}>
            {COVERAGE.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Maintenance visits a year<input inputMode="numeric" value={f.pmVisitsPerYear} onChange={(e) => set({ pmVisitsPerYear: e.target.value.replace(/\D/g, '') })} /></label>
        <label>Metered usage (optional)<input value={f.usageMetric} onChange={(e) => set({ usageMetric: e.target.value.toLowerCase().replace(/[^a-z0-9_.-]/g, '') })} placeholder="e.g. weighings" title="What the devices count, as the platform sends it" /></label>
        {f.usageMetric && <label>Included each period<AmountInput value={f.usageIncluded} onChange={(e) => set({ usageIncluded: e.target.value })} placeholder="0" /></label>}
        {f.usageMetric && <label>Price per {f.usageMetric.replace(/s$/, '')} above that<AmountInput value={f.usageRate} onChange={(e) => set({ usageRate: e.target.value })} required /></label>}
        <div className="full">
          <table className="compact">
            <thead><tr><th>Priority</th><th>Respond within (hours)</th><th>Resolve within (hours)</th></tr></thead>
            <tbody>
              <tr><td>Critical</td><td>{slaInput('responseCritical')}</td><td>{slaInput('resolveCritical')}</td></tr>
              <tr><td>High</td><td>{slaInput('responseHigh')}</td><td>{slaInput('resolveHigh')}</td></tr>
              <tr><td>Normal</td><td>{slaInput('responseNormal')}</td><td>{slaInput('resolveNormal')}</td></tr>
              <tr><td>Low</td><td>{slaInput('responseLow')}</td><td>{slaInput('resolveLow')}</td></tr>
            </tbody>
          </table>
        </div>
        <label className="full">Notes<textarea value={f.notes} onChange={(e) => set({ notes: e.target.value })} rows={2} /></label>
        {!c && <p className="inline-note full">Choose the assets it covers after saving.</p>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save contract</button></div>
      </form>
    </Panel>
  );
}
