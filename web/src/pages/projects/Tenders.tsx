import { AmountInput } from '../../components/AmountInput';
import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { qs } from '../../api';
import { money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { BusinessLineFilter, BusinessLineSelect } from '../../components/pickers';
import { useAccountingLookups } from '../accounting/lookups';
import type { QuotationHeader } from '../sales/types';
import { Attachments, PendingFiles, pendingTooBig, uploadPending, type PendingFile } from '../../components/Attachments';
import { NewCustomerPanel } from '../../components/NewCustomer';
import { CustomerSelect, History, StageSteps, nulls, useCustomers } from './shared';
import {
  TENDER_REASONS, TENDER_RESULTS, TENDER_STAGES, label,
  type Tender, type TenderDetail, type TenderSummary,
} from './types';

const OPEN_STATUSES: [string, string][] = [['OPEN', 'Open'], ...TENDER_RESULTS];

export function Tenders({ id }: { id?: string }) {
  if (id) return <TenderView id={id} />;
  return <TenderList />;
}

function TenderList() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [line, setLine] = useState('');
  const [adding, setAdding] = useState(false);
  const list = useLoad(
    () => api.get<Tender[]>(`/api/v1/tenders${qs({ entityId: entity!.id, status, businessLineId: line })}`),
    [entity!.id, status, line],
  );
  const summary = useLoad(() => api.get<TenderSummary>(`/api/v1/tenders/summary?entityId=${entity!.id}`), [entity!.id, list.data]);
  const count = (k: string) => summary.data?.byStatus.find((c) => c.key === k)?.count ?? 0;

  return (
    <>
      <PageHeader title={`Tenders · ${entity!.name}`}>
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
          <option value="">All tenders</option>
          {OPEN_STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        {can('projects.manage') && !adding && <button onClick={() => setAdding(true)}>New tender</button>}
      </PageHeader>
      {summary.data && (
        <div className="stat-row">
          <div><span>Open bids</span><strong>{count('OPEN')}</strong></div>
          <div><span>Won</span><strong>{count('WON')}</strong></div>
          <div><span>Lost</span><strong>{count('LOST')}</strong></div>
          <div><span>Not bid or cancelled</span><strong>{count('NOT_BID') + count('CANCELLED')}</strong></div>
          <div><span>Win rate</span><strong>{summary.data.winRate === null ? '–' : `${Number(summary.data.winRate)}%`}</strong></div>
          {summary.data.lostByStage.length > 0 && (
            <div className="wide"><span>Lost at stage</span>{summary.data.lostByStage.map((c) => `${label(TENDER_STAGES, c.key)} ${c.count}`).join(' · ')}</div>
          )}
          {summary.data.lostByReason.length > 0 && (
            <div className="wide"><span>Why we lost</span>{summary.data.lostByReason.map((c) => `${label(TENDER_REASONS, c.key)} ${c.count}`).join(' · ')}</div>
          )}
        </div>
      )}
      {adding && <TenderForm onClose={() => setAdding(false)} onSaved={(t) => { setAdding(false); window.location.hash = `#/projects/tenders/${t.tender.id}`; }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No tenders yet. Record one as soon as you spot the opportunity.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Title</th><th>Buyer</th><th>Buyer's ref.</th><th>Closes</th><th>Stage</th><th className="num">Our bid</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((t) => (
                <tr key={t.id} onClick={() => (window.location.hash = `#/projects/tenders/${t.id}`)}>
                  <td>{t.number}</td><td>{t.title}</td><td>{t.buyer}</td><td>{t.tenderRef ?? ''}</td><td>{t.closingDate ?? ''}</td>
                  <td>{label(TENDER_STAGES, t.stage)}</td>
                  <td className="num">{t.bidAmount ? `${t.currency} ${money(t.bidAmount)}` : ''}</td>
                  <td><StatusTag status={t.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function TenderView({ id }: { id: string }) {
  const { api, can } = useSession();
  const detail = useLoad(() => api.get<TenderDetail>(`/api/v1/tenders/${id}`), [id]);
  const [mode, setMode] = useState<'edit' | 'result' | null>(null);
  const [stage, setStage] = useState('');
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const manage = can('projects.manage');

  if (detail.error) return <ErrorText error={detail.error} />;
  if (!detail.data) return <Loading />;
  const t = detail.data.tender;
  const open = t.status === 'OPEN';
  const next = TENDER_STAGES[TENDER_STAGES.findIndex(([k]) => k === t.stage) + 1]?.[0];

  async function act(path: string, body: unknown) {
    setError(null);
    try {
      await api.post(`/api/v1/tenders/${id}/${path}`, body);
      setStage('');
      setNote('');
      detail.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`${t.number} · ${t.title}`}>
        <button className="secondary" onClick={() => (window.location.hash = '#/projects/tenders')}>All tenders</button>
        {manage && !mode && <button className="secondary" onClick={() => setMode('edit')}>Edit details</button>}
        {manage && open && !mode && <button onClick={() => setMode('result')}>Record result</button>}
        {manage && !open && t.status !== 'WON' && <button className="secondary" onClick={() => act('reopen', { note: prompt('Why reopen this tender?') ?? '' })}>Reopen</button>}
      </PageHeader>
      <StageSteps stages={TENDER_STAGES} path={TENDER_STAGES.map(([k]) => k)} current={t.stage} closed={!open}
        onPick={manage && open ? (to) => confirm(`Move ${t.number} to ${label(TENDER_STAGES, to)}?`) && act('stage', { stage: to }) : undefined} />
      {mode === 'edit' && <TenderForm tender={t} onClose={() => setMode(null)} onSaved={() => { setMode(null); detail.reload(); }} />}
      {mode === 'result' && <ResultForm tender={t} onClose={() => setMode(null)} onSaved={() => { setMode(null); detail.reload(); }} />}
      <ErrorText error={error} />
      <div className="detail-grid">
        <div><span>Status</span><StatusTag status={t.status} /></div>
        <div><span>Stage reached</span>{label(TENDER_STAGES, t.stage)}</div>
        <div><span>Buyer</span>{t.buyer}</div>
        {t.tenderRef && <div><span>Buyer's tender no.</span>{t.tenderRef}</div>}
        <div><span>Business line</span>{t.businessLineName ?? 'Not set'}</div>
        {t.closingDate && <div><span>Closing date</span>{t.closingDate}</div>}
        {t.siteVisitDate && <div><span>Site visit / pre-bid</span>{t.siteVisitDate}</div>}
        {t.estimatedValue && <div><span>Estimated value</span>{t.currency} {money(t.estimatedValue)}</div>}
        {t.bidAmount && <div><span>Our bid</span>{t.currency} {money(t.bidAmount)}</div>}
        {t.bidSecurityAmount && <div><span>Bid security</span>{t.currency} {money(t.bidSecurityAmount)}{t.bidSecurityExpiry ? `, expires ${t.bidSecurityExpiry}` : ''}</div>}
        {t.quotationNumber && <div><span>Priced on quotation</span>{t.quotationNumber}</div>}
        {t.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${t.projectId}`}>{t.projectNumber}</a></div>}
        {t.outcomeReason && <div><span>Why not secured</span>{label(TENDER_REASONS, t.outcomeReason)}</div>}
        {t.outcomeDate && <div><span>Result date</span>{t.outcomeDate}</div>}
        {t.winningBidder && <div><span>Winning bidder</span>{t.winningBidder}{t.winningAmount ? ` · ${t.currency} ${money(t.winningAmount)}` : ''}</div>}
      </div>
      {t.description && <p>{t.description}</p>}
      {t.outcomeNotes && <p><strong>Result notes:</strong> {t.outcomeNotes}</p>}

      {manage && open && (
        <Panel title="Move the bid on">
          <div className="grid-form">
            <label>Stage
              <select value={stage || next || ''} onChange={(e) => setStage(e.target.value)}>
                {TENDER_STAGES.filter(([k]) => k !== t.stage).map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
            <label className="wide">Note<input value={note} onChange={(e) => setNote(e.target.value)} placeholder="e.g. Bid security from Equity Bank received" /></label>
            <div className="form-actions"><button type="button" onClick={() => act('stage', { stage: stage || next, note })} disabled={!(stage || next)}>Move</button></div>
          </div>
        </Panel>
      )}
      <h3>Files</h3>
      <Attachments recordType="TENDER" recordId={t.id} manage={manage} stages={TENDER_STAGES}
        path={TENDER_STAGES.slice(0, TENDER_STAGES.findIndex(([k]) => k === t.stage) + 1).map(([k]) => k)} currentStage={t.stage}
        intro="The tender document, clarifications, our technical and financial bid, bid security and other files." />
      {manage && <NoteBox onAdd={(n) => act('notes', { note: n })} />}
      <h3>History</h3>
      <History events={detail.data.events} stages={TENDER_STAGES} statuses={OPEN_STATUSES} />
    </>
  );
}

export function NoteBox({ onAdd }: { onAdd: (note: string) => Promise<void> }) {
  const [note, setNote] = useState('');
  return (
    <form className="note-box" onSubmit={async (e) => { e.preventDefault(); if (note.trim()) { await onAdd(note); setNote(''); } }}>
      <input value={note} onChange={(e) => setNote(e.target.value)} placeholder="Add a note to the history" />
      <button type="submit" className="secondary" disabled={!note.trim()}>Add note</button>
    </form>
  );
}

function TenderForm({ tender, onClose, onSaved }: { tender?: Tender; onClose: () => void; onSaved: (t: TenderDetail) => void }) {
  const { api, entity, can } = useSession();
  const [files, setFiles] = useState<PendingFile[]>([]);
  const [addingCustomer, setAddingCustomer] = useState(false);
  const { businessLines } = useAccountingLookups();
  const customers = useCustomers();
  const quotations = useLoad(() => api.get<QuotationHeader[]>(`/api/v1/sales/quotations?entityId=${entity!.id}`), [entity!.id]);
  const [f, setF] = useState({
    title: tender?.title ?? '',
    tenderRef: tender?.tenderRef ?? '',
    customerId: tender?.customerId ?? '',
    buyerName: tender?.buyerName ?? '',
    businessLineId: tender?.businessLineId ?? '',
    description: tender?.description ?? '',
    closingDate: tender?.closingDate ?? '',
    siteVisitDate: tender?.siteVisitDate ?? '',
    currency: tender?.currency ?? entity!.baseCurrency,
    estimatedValue: tender?.estimatedValue ?? '',
    bidAmount: tender?.bidAmount ?? '',
    bidSecurityAmount: tender?.bidSecurityAmount ?? '',
    bidSecurityExpiry: tender?.bidSecurityExpiry ?? '',
    quotationId: tender?.quotationId ?? '',
    stage: 'OPPORTUNITY',
    notes: '',
  });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = nulls({ ...f, entityId: entity!.id });
      const saved = tender
        ? await api.put<TenderDetail>(`/api/v1/tenders/${tender.id}`, body)
        : await api.post<TenderDetail>('/api/v1/tenders', body);
      if (!tender && files.length) {
        const problem = await uploadPending(api, 'TENDER', saved.tender.id, files, saved.tender.stage);
        if (problem) alert(problem);
      }
      onSaved(saved);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={tender ? `Edit ${tender.number}` : 'New tender'} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="full">Title<input value={f.title} onChange={(e) => set({ title: e.target.value })} placeholder="e.g. Supply and installation of structured cabling at Mombasa port" required /></label>
          <label>Buyer (customer)
            <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id })} emptyLabel="Not a customer yet"
              onAddNew={can('sales.manage') ? () => setAddingCustomer(true) : undefined} />
          </label>
          {!f.customerId && <label className="wide">Procuring entity<input value={f.buyerName} onChange={(e) => set({ buyerName: e.target.value })} placeholder="e.g. Kenya Ports Authority" required /></label>}
          <label>Buyer's tender no.<input value={f.tenderRef} onChange={(e) => set({ tenderRef: e.target.value })} /></label>
          <label>Business line
            <BusinessLineSelect lines={businessLines.data ?? []} value={f.businessLineId} onChange={(id) => set({ businessLineId: id })} emptyLabel="Choose…" />
          </label>
          {!tender && (
            <label>Starting stage
              <select value={f.stage} onChange={(e) => set({ stage: e.target.value })}>
                {TENDER_STAGES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
          )}
          <label>Closing date<input type="date" value={f.closingDate} onChange={(e) => set({ closingDate: e.target.value })} /></label>
          <label>Site visit / pre-bid<input type="date" value={f.siteVisitDate} onChange={(e) => set({ siteVisitDate: e.target.value })} /></label>
          <label>Currency<input value={f.currency} maxLength={3} onChange={(e) => set({ currency: e.target.value.toUpperCase() })} required /></label>
          <label>Estimated value<AmountInput value={f.estimatedValue} onChange={(e) => set({ estimatedValue: e.target.value })} /></label>
          <label>Our bid amount<AmountInput value={f.bidAmount} onChange={(e) => set({ bidAmount: e.target.value })} /></label>
          <label>Bid security<AmountInput value={f.bidSecurityAmount} onChange={(e) => set({ bidSecurityAmount: e.target.value })} /></label>
          <label>Bid security expires<input type="date" value={f.bidSecurityExpiry} onChange={(e) => set({ bidSecurityExpiry: e.target.value })} /></label>
          <label className="wide">Priced on quotation
            <select value={f.quotationId} onChange={(e) => set({ quotationId: e.target.value })}>
              <option value="">None</option>
              {(quotations.data ?? []).map((q) => <option key={q.id} value={q.id}>{q.number} · {q.customerName} · {q.currency} {money(q.total)}</option>)}
            </select>
          </label>
          <label className="full">Scope<textarea rows={2} value={f.description} onChange={(e) => set({ description: e.target.value })} /></label>
          {!tender && <label className="full">Note<input value={f.notes} onChange={(e) => set({ notes: e.target.value })} placeholder="Where you saw it, who is following it up" /></label>}
          {!tender && (
            <PendingFiles files={files} onChange={setFiles} defaultKind="SPECIFICATION" label="Tender documents (optional)"
              hint="The tender document, addenda, bid security and other files you already have." />
          )}
        </div>
        {addingCustomer && (
          <NewCustomerPanel initialName={f.buyerName} onClose={() => setAddingCustomer(false)}
            onCreated={(c) => { setAddingCustomer(false); customers.reload(); set({ customerId: c.id }); }} />
        )}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy || addingCustomer || pendingTooBig(files)}>{busy ? 'Saving…' : 'Save tender'}</button></div>
      </form>
    </Panel>
  );
}

function ResultForm({ tender, onClose, onSaved }: { tender: Tender; onClose: () => void; onSaved: () => void }) {
  const { api, can } = useSession();
  const [files, setFiles] = useState<PendingFile[]>([]);
  const [addingCustomer, setAddingCustomer] = useState(false);
  const customers = useCustomers();
  const [f, setF] = useState({
    status: 'WON', reason: '', notes: '', date: today(), winningBidder: '', winningAmount: '',
    customerId: tender.customerId ?? '', projectName: tender.title, manager: '', targetDate: '', supportUntil: '', budget: '',
  });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  const won = f.status === 'WON';

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.post(`/api/v1/tenders/${tender.id}/result`, nulls({
        status: f.status, reason: won ? '' : f.reason, notes: f.notes, date: f.date,
        winningBidder: f.winningBidder, winningAmount: f.winningAmount, customerId: won ? f.customerId : '',
        project: won ? nulls({ name: f.projectName, manager: f.manager, targetDate: f.targetDate, supportUntil: f.supportUntil, budget: f.budget }) : null,
      }));
      if (files.length) {
        // Kept on the tender, under the stage it reached; its project shows them too.
        const problem = await uploadPending(api, 'TENDER', tender.id, files, tender.stage);
        if (problem) alert(problem);
      }
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={`Result of ${tender.number}`} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label>Result
            <select value={f.status} onChange={(e) => set({ status: e.target.value })}>
              {TENDER_RESULTS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
          <label>Date<input type="date" value={f.date} onChange={(e) => set({ date: e.target.value })} required /></label>
          {!won && (
            <label className="wide">Why it was not secured
              <select value={f.reason} onChange={(e) => set({ reason: e.target.value })} required>
                <option value="">Choose…</option>
                {TENDER_REASONS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
          )}
          {f.status === 'LOST' && <label>Winning bidder<input value={f.winningBidder} onChange={(e) => set({ winningBidder: e.target.value })} /></label>}
          {f.status !== 'NOT_BID' && f.status !== 'CANCELLED' && (
            <label>{won ? 'Contract amount' : 'Winning price'}<AmountInput value={f.winningAmount} onChange={(e) => set({ winningAmount: e.target.value })} placeholder={won ? `${tender.currency}, defaults to our bid` : tender.currency} /></label>
          )}
          {won && (
            <>
              {!tender.customerId && (
                <label className="wide">Customer record for {tender.buyer}
                  <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id })} emptyLabel="Choose…" required
                    onAddNew={can('sales.manage') ? () => setAddingCustomer(true) : undefined} />
                </label>
              )}
              <label className="wide">Project name<input value={f.projectName} onChange={(e) => set({ projectName: e.target.value })} required /></label>
              <label>Project manager<input value={f.manager} onChange={(e) => set({ manager: e.target.value })} /></label>
              <label>Target completion<input type="date" value={f.targetDate} onChange={(e) => set({ targetDate: e.target.value })} /></label>
              <label>Support until<input type="date" value={f.supportUntil} onChange={(e) => set({ supportUntil: e.target.value })} /></label>
              <label>Cost budget<AmountInput value={f.budget} onChange={(e) => set({ budget: e.target.value })} /></label>
            </>
          )}
          <label className="full">{won ? 'Notes' : 'What led to the tender not being secured'}<textarea rows={3} value={f.notes} onChange={(e) => set({ notes: e.target.value })} /></label>
          <PendingFiles files={files} onChange={setFiles} defaultKind={won ? 'AWARD_LETTER' : 'CORRESPONDENCE'}
            label={won ? 'Award documents (optional)' : 'Documents (optional)'}
            hint={won ? 'Award letter, your acceptance of award, the contract, performance guarantee, LPO.' : 'Regret letter or evaluation report, if you have one.'} />
        </div>
        {addingCustomer && (
          <NewCustomerPanel initialName={tender.buyer} onClose={() => setAddingCustomer(false)}
            onCreated={(c) => { setAddingCustomer(false); customers.reload(); set({ customerId: c.id }); }} />
        )}
        {won ? <p className="muted">Marking the tender won creates its project at the design stage, and moves the tender's quotation onto it.</p>
          : <p className="muted">The tender keeps the stage it reached: {label(TENDER_STAGES, tender.stage)}.</p>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy || addingCustomer || pendingTooBig(files)}>{busy ? 'Saving…' : 'Save result'}</button></div>
      </form>
    </Panel>
  );
}
