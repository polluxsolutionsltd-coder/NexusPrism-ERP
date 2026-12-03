import { AmountInput } from '../../components/AmountInput';
import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag, Tabs } from '../../components/ui';
import { Billing } from './Billing';
import { Boq } from './Boq';
import { Sprints } from './Sprints';
import { Costing } from './Costing';
import { Build } from './Build';
import { PortSchedule } from './PortSchedule';
import { Certificates } from './Certificates';
import { Handover } from './Handover';
import { Requisitions } from './Requisitions';
import { Timesheets } from './Timesheets';
import { BusinessLineFilter, BusinessLineSelect } from '../../components/pickers';
import { DocumentActions } from '../../components/DocumentActions';
import { Attachments, PendingFiles, pendingTooBig, uploadPending, type PendingFile } from '../../components/Attachments';
import { NewCustomerPanel } from '../../components/NewCustomer';
import { useAccountingLookups } from '../accounting/lookups';
import { CustomerSelect, History, StageSteps, nulls, useCustomers } from './shared';
import { NoteBox } from './Tenders';
import {
  PROJECT_ORIGINS, PROJECT_PATHS, PROJECT_STAGES, PROJECT_STATUSES, STOP_REASONS, label,
  type LinkedDocument, type Project, type ProjectDetail,
} from './types';

const DOC_TYPES: [string, string, string][] = [
  // type, label, list endpoint
  ['QUOTATION', 'Quotation', '/api/v1/sales/quotations'],
  ['INVOICE', 'Invoice or credit note', '/api/v1/sales/invoices'],
  ['PURCHASE_ORDER', 'Purchase order', '/api/v1/purchasing/orders'],
  ['BILL', 'Supplier bill', '/api/v1/purchasing/bills'],
];

const DOC_LABELS: Record<string, string> = {
  QUOTATION: 'Quotation', INVOICE: 'Invoice', CREDIT_NOTE: 'Credit note', PURCHASE_ORDER: 'Purchase order', BILL: 'Bill',
};

const PDF_PATHS: Record<string, string> = {
  QUOTATION: 'quotations', INVOICE: 'invoices', CREDIT_NOTE: 'invoices', PURCHASE_ORDER: 'purchase-orders', BILL: 'bills',
};

export function Projects({ id }: { id?: string }) {
  if (id) return <ProjectView id={id} />;
  return <ProjectList />;
}

function ProjectList() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [status, setStatus] = useState('');
  const [origin, setOrigin] = useState('');
  const [line, setLine] = useState('');
  const [adding, setAdding] = useState(false);
  const list = useLoad(
    () => api.get<Project[]>(`/api/v1/projects${qs({ entityId: entity!.id, status, origin, businessLineId: line })}`),
    [entity!.id, status, origin, line],
  );
  const cur = entity!.baseCurrency;

  return (
    <>
      <PageHeader title={`Projects · ${entity!.name}`}>
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
          <option value="">All statuses</option>
          {PROJECT_STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <select value={origin} onChange={(e) => setOrigin(e.target.value)} aria-label="Kind">
          <option value="">All kinds</option>
          {PROJECT_ORIGINS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
        {can('projects.manage') && !adding && <button onClick={() => setAdding(true)}>New project</button>}
      </PageHeader>
      <p className="muted">Company ideas start at the idea or proof-of-concept stage; customer jobs at scoping; won tenders become projects from the Tenders tab.</p>
      {adding && <ProjectForm onClose={() => setAdding(false)} onSaved={(p) => { setAdding(false); window.location.hash = `#/projects/projects/${p.project.id}`; }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No projects yet.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Name</th><th>Kind</th><th>Customer</th><th>Business line</th><th>Stage</th><th>Status</th><th className="num">Invoiced ({cur})</th><th className="num">Costs ({cur})</th></tr></thead>
            <tbody>
              {list.data.map((p) => (
                <tr key={p.id} onClick={() => (window.location.hash = `#/projects/projects/${p.id}`)}>
                  <td>{p.number}</td><td>{p.name}</td><td>{label(PROJECT_ORIGINS, p.origin)}</td><td>{p.customerName ?? ''}</td>
                  <td>{p.businessLineName ?? ''}</td><td>{label(PROJECT_STAGES, p.stage)}</td><td><StatusTag status={p.status} /></td>
                  <td className="num">{money(p.invoiced)}</td><td className="num">{money(p.costs)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

const PROJECT_TABS: [string, string][] = [
  ['overview', 'Overview'],
  ['files', 'Files'],
  ['boq', 'Bill of quantities'],
  ['requisitions', 'Requisitions'],
  ['timesheets', 'Timesheets'],
  ['sprints', 'Sprints'],
  ['billing', 'Billing'],
  ['costing', 'Job costing'],
  ['build', 'Build'],
  ['ports', 'Port schedule'],
  ['certificates', 'Certificates'],
  ['handover', 'Handover'],
];

function ProjectView({ id }: { id: string }) {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const tab = PROJECT_TABS.some(([k]) => k === route[3]) ? route[3] : 'overview';
  const detail = useLoad(() => api.get<ProjectDetail>(`/api/v1/projects/${id}`), [id]);
  const [mode, setMode] = useState<'edit' | 'status' | 'link' | null>(null);
  const [stage, setStage] = useState('');
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  const manage = can('projects.manage');

  if (detail.error) return <ErrorText error={detail.error} />;
  if (!detail.data) return <Loading />;
  const { project: p, financials: f, documents } = detail.data;
  const cur = entity!.baseCurrency;
  const running = p.status === 'ACTIVE' || p.status === 'ON_HOLD';
  const path = PROJECT_PATHS[p.origin] ?? PROJECT_PATHS.CUSTOMER;
  const next = path[path.indexOf(p.stage) + 1];

  async function act(method: 'post' | 'del', path: string, body?: unknown) {
    setError(null);
    try {
      if (method === 'post') await api.post(`/api/v1/projects/${id}/${path}`, body);
      else await api.del(`/api/v1/projects/${id}/${path}`);
      setStage('');
      setNote('');
      detail.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`${p.number} · ${p.name}`}>
        <button className="secondary" onClick={() => (window.location.hash = '#/projects/projects')}>All projects</button>
        {manage && !mode && <button className="secondary" onClick={() => setMode('edit')}>Edit details</button>}
        {manage && !mode && <button className="secondary" onClick={() => setMode('status')}>{running ? 'Hold, complete or stop' : 'Reopen'}</button>}
        {manage && running && !mode && <button onClick={() => setMode('link')}>Add a document</button>}
      </PageHeader>
      <StageSteps stages={PROJECT_STAGES} path={path} current={p.stage} closed={!running}
        onPick={manage && running ? (to) => confirm(`Move ${p.number} to ${label(PROJECT_STAGES, to)}?`) && act('post', 'stage', { stage: to }) : undefined} />
      {mode === 'edit' && <ProjectForm project={p} onClose={() => setMode(null)} onSaved={() => { setMode(null); detail.reload(); }} />}
      {mode === 'status' && <StatusForm project={p} onClose={() => setMode(null)} onSaved={() => { setMode(null); detail.reload(); }} />}
      {mode === 'link' && <LinkForm project={p} onClose={() => setMode(null)} onLink={async (type, docId) => { await act('post', 'documents', { type, documentId: docId }); setMode(null); }} />}
      <ErrorText error={error} />

      <Tabs tabs={PROJECT_TABS} active={tab} onSelect={(k) => (window.location.hash = `#/projects/projects/${id}${k === 'overview' ? '' : `/${k}`}`)} />
      {tab === 'files' && (
        <Attachments recordType="PROJECT" recordId={id} manage={manage} stages={PROJECT_STAGES} path={path} currentStage={p.stage}
          intro="Files prepared elsewhere, such as the architecture design under Design or the proposal under Scoping and proposal." />
      )}
      {tab === 'files' && p.tenderId && (
        <>
          <h3>From tender {p.tenderNumber}</h3>
          <Attachments recordType="TENDER" recordId={p.tenderId} manage={false}
            intro={`The award letter, contract, guarantees and bid documents kept on tender ${p.tenderNumber}. Add or change them on the tender.`} />
        </>
      )}
      {tab === 'boq' && <Boq projectId={id} editable={manage} />}
      {tab === 'requisitions' && <Requisitions projectId={id} />}
      {tab === 'timesheets' && <Timesheets projectId={id} />}
      {tab === 'sprints' && <Sprints projectId={id} />}
      {tab === 'billing' && <Billing projectId={id} />}
      {tab === 'costing' && <Costing projectId={id} />}
      {tab === 'build' && <Build projectId={id} />}
      {tab === 'ports' && <PortSchedule projectId={id} />}
      {tab === 'certificates' && <Certificates projectId={id} />}
      {tab === 'handover' && <Handover projectId={id} />}
      {tab === 'overview' && (
        <>
        <div className="detail-grid">
          <div><span>Status</span><StatusTag status={p.status} /></div>
          <div><span>Stage{running ? '' : ' reached'}</span>{label(PROJECT_STAGES, p.stage)}</div>
          <div><span>Kind</span>{label(PROJECT_ORIGINS, p.origin)}{p.tenderNumber && <> · <a href={`#/projects/tenders/${p.tenderId}`}>{p.tenderNumber}</a></>}</div>
          {p.customerName && <div><span>Customer</span>{p.customerName}</div>}
          <div><span>Business line</span>{p.businessLineName ?? 'Not set'}</div>
          {p.manager && <div><span>Project manager</span>{p.manager}</div>}
          {p.startDate && <div><span>Start</span>{p.startDate}</div>}
          {p.targetDate && <div><span>Target completion</span>{p.targetDate}</div>}
          {p.closedDate && <div><span>{p.status === 'STOPPED' ? 'Stopped on' : 'Completed on'}</span>{p.closedDate}</div>}
          {p.supportUntil && <div><span>Support until</span>{p.supportUntil}</div>}
          {p.stopReason && <div><span>Why it stopped</span>{label(STOP_REASONS, p.stopReason)}</div>}
        </div>
        {p.description && <p>{p.description}</p>}
        {p.outcomeNotes && <p><strong>Closing notes:</strong> {p.outcomeNotes}</p>}

        <h3>Money ({cur}, before VAT)</h3>
        <div className="stat-row">
          {p.contractValue && <div><span>Contract value</span><strong>{money(p.contractValue)}</strong></div>}
          {p.quotedValue && <div><span>Quoted</span><strong>{money(p.quotedValue)}</strong></div>}
          {(!p.quotedValue || Number(f.quoted) > 0) && <div><span>{p.quotedValue ? 'On linked quotations' : 'Quoted (linked quotations)'}</span><strong>{money(f.quoted)}</strong></div>}
          <div><span>Invoiced</span><strong>{money(f.invoiced)}</strong></div>
          <div><span>Costs (stock, bills, labour)</span><strong>{money(f.costs)}</strong></div>
          <div><span>On order</span><strong>{money(f.onOrder)}</strong></div>
          {f.commissionIncluded && <div><span>Commission</span><strong>{money(f.commission)}</strong></div>}
          <div><span>Margin{f.commissionIncluded ? '' : ' before commission'}</span><strong className={Number(f.margin) < 0 ? 'negative' : ''}>{money(f.margin)}</strong></div>
          {p.budget && <div><span>Budget left of {money(p.budget)}</span><strong className={Number(f.budgetLeft) < 0 ? 'negative' : ''}>{money(f.budgetLeft)}</strong></div>}
        </div>

        {manage && running && (
          <Panel title="Move the project on">
            <div className="grid-form">
              <label>Stage
                <select value={stage || next || ''} onChange={(e) => setStage(e.target.value)}>
                  {!next && !stage && <option value="">Choose…</option>}
                  {PROJECT_STAGES.filter(([k]) => k !== p.stage).map(([k, l]) => <option key={k} value={k}>{l}</option>)}
                </select>
              </label>
              <label className="wide">Note<input value={note} onChange={(e) => setNote(e.target.value)} placeholder="e.g. Prototype board rev B passed bench test" /></label>
              <div className="form-actions"><button type="button" onClick={() => act('post', 'stage', { stage: stage || next, note })} disabled={!(stage || next)}>Move</button></div>
            </div>
          </Panel>
        )}

        <h3>Documents</h3>
        {documents.length === 0 ? <Empty>No documents yet. Choose this project on a quotation, invoice, purchase order or bill, or add an existing one.</Empty> : (
          <div className="scroll-x">
            <table>
              <thead><tr><th>Document</th><th>Number</th><th>Date</th><th>Customer or supplier</th><th>Status</th><th className="num">Total</th><th className="num">Before VAT ({cur})</th><th>PDF</th><th /></tr></thead>
              <tbody>
                {documents.map((d: LinkedDocument) => (
                  <tr key={`${d.type}-${d.id}`}>
                    <td>{DOC_LABELS[d.type] ?? d.type}</td><td>{d.number}</td><td>{d.date}</td><td>{d.partyName}</td><td><StatusTag status={d.status} /></td>
                    <td className="num">{d.currency} {money(d.total)}</td><td className="num">{money(d.baseNet)}</td>
                    <td><DocumentActions compact path={`/api/v1/documents/${PDF_PATHS[d.type]}/${d.id}.pdf`} number={d.number} /></td>
                    <td>{manage && <button type="button" className="link" onClick={() => confirm(`Take ${d.number} off this project?`) && act('del', `documents/${d.type === 'CREDIT_NOTE' ? 'INVOICE' : d.type}/${d.id}`)}>Remove</button>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}

        {manage && <NoteBox onAdd={(n) => act('post', 'notes', { note: n })} />}
        <h3>History</h3>
        <History events={detail.data.events} stages={PROJECT_STAGES} statuses={PROJECT_STATUSES} />
        </>
      )}
    </>
  );
}

function ProjectForm({ project, onClose, onSaved }: { project?: Project; onClose: () => void; onSaved: (p: ProjectDetail) => void }) {
  const { api, entity, can } = useSession();
  const [files, setFiles] = useState<PendingFile[]>([]);
  const [addingCustomer, setAddingCustomer] = useState(false);
  const { businessLines } = useAccountingLookups();
  const customers = useCustomers();
  const [f, setF] = useState({
    name: project?.name ?? '',
    origin: project?.origin ?? 'CUSTOMER',
    customerId: project?.customerId ?? '',
    businessLineId: project?.businessLineId ?? '',
    description: project?.description ?? '',
    manager: project?.manager ?? '',
    startDate: project?.startDate ?? today(),
    targetDate: project?.targetDate ?? '',
    supportUntil: project?.supportUntil ?? '',
    contractValue: project?.contractValue ?? '',
    quotedValue: project?.quotedValue ?? '',
    budget: project?.budget ?? '',
    stage: '',
    notes: '',
  });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  const internal = f.origin === 'INTERNAL';
  const startStages = PROJECT_PATHS[f.origin] ?? PROJECT_PATHS.CUSTOMER;

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = nulls({ ...f, entityId: entity!.id });
      const saved = project
        ? await api.put<ProjectDetail>(`/api/v1/projects/${project.id}`, body)
        : await api.post<ProjectDetail>('/api/v1/projects', body);
      if (!project && files.length) {
        const problem = await uploadPending(api, 'PROJECT', saved.project.id, files, saved.project.stage);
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
    <Panel title={project ? `Edit ${project.number}` : 'New project'} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="full">Name<input value={f.name} onChange={(e) => set({ name: e.target.value })} placeholder="e.g. Electronic cargo seal prototype" required /></label>
          {(!project || project.origin !== 'TENDER') && (
            <label>Kind
              <select value={f.origin} onChange={(e) => set({ origin: e.target.value, stage: '' })}>
                {PROJECT_ORIGINS.filter(([k]) => k !== 'TENDER').map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
          )}
          {!project && (
            <label>Starting stage
              <select value={f.stage || startStages[0]} onChange={(e) => set({ stage: e.target.value })}>
                {PROJECT_STAGES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
          )}
          <label className="wide">Customer
            <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id })}
              emptyLabel={internal ? 'None (company idea)' : 'Choose…'} required={!internal}
              onAddNew={can('sales.manage') ? () => setAddingCustomer(true) : undefined} />
          </label>
          <label>Business line
            <BusinessLineSelect lines={businessLines.data ?? []} value={f.businessLineId} onChange={(id) => set({ businessLineId: id })} emptyLabel="Choose…" />
          </label>
          <label>Project manager<input value={f.manager} onChange={(e) => set({ manager: e.target.value })} /></label>
          <label>Start<input type="date" value={f.startDate} onChange={(e) => set({ startDate: e.target.value })} /></label>
          <label>Target completion<input type="date" value={f.targetDate} onChange={(e) => set({ targetDate: e.target.value })} /></label>
          <label>Support until<input type="date" value={f.supportUntil} onChange={(e) => set({ supportUntil: e.target.value })} /></label>
          <label>Quoted amount ({entity!.baseCurrency})<AmountInput value={f.quotedValue} onChange={(e) => set({ quotedValue: e.target.value })} /></label>
          <label>Contract value ({entity!.baseCurrency})<AmountInput value={f.contractValue} onChange={(e) => set({ contractValue: e.target.value })} /></label>
          <label>Cost budget ({entity!.baseCurrency})<AmountInput value={f.budget} onChange={(e) => set({ budget: e.target.value })} /></label>
          <label className="full">Description<textarea rows={2} value={f.description} onChange={(e) => set({ description: e.target.value })} /></label>
          {!project && <label className="full">Note<input value={f.notes} onChange={(e) => set({ notes: e.target.value })} /></label>}
          {!project && (
            <PendingFiles files={files} onChange={setFiles} defaultKind={internal ? 'PROPOSAL' : 'CONTRACT'} label="Documents (optional)"
              hint="Proposal, scoping document, award letter, contract, LPO or performance guarantee. They go under the starting stage; you can move them later." />
          )}
        </div>
        {addingCustomer && (
          <NewCustomerPanel onClose={() => setAddingCustomer(false)}
            onCreated={(c) => { setAddingCustomer(false); customers.reload(); set({ customerId: c.id }); }} />
        )}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy || addingCustomer || pendingTooBig(files)}>{busy ? 'Saving…' : 'Save project'}</button></div>
      </form>
    </Panel>
  );
}

function StatusForm({ project, onClose, onSaved }: { project: Project; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const running = project.status === 'ACTIVE' || project.status === 'ON_HOLD';
  const choices = PROJECT_STATUSES.filter(([k]) => k !== project.status && (running || k === 'ACTIVE'));
  const [f, setF] = useState({ status: choices[0][0], reason: '', notes: '', date: today() });
  const [error, setError] = useState<string | null>(null);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  const stopping = f.status === 'STOPPED';

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post(`/api/v1/projects/${project.id}/status`, nulls({ ...f, reason: stopping ? f.reason : '' }));
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title={running ? `Hold, complete or stop ${project.number}` : `Reopen ${project.number}`} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label>New status
            <select value={f.status} onChange={(e) => set({ status: e.target.value })}>
              {choices.map(([k, l]) => <option key={k} value={k}>{k === 'ACTIVE' ? (running ? 'Resume' : 'Reopen') : l}</option>)}
            </select>
          </label>
          {(stopping || f.status === 'COMPLETED') && <label>Date<input type="date" value={f.date} onChange={(e) => set({ date: e.target.value })} /></label>}
          {stopping && (
            <label className="wide">Why it stopped
              <select value={f.reason} onChange={(e) => set({ reason: e.target.value })} required>
                <option value="">Choose…</option>
                {STOP_REASONS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
          )}
          <label className="full">{stopping ? 'What led to it stopping' : 'Notes'}<textarea rows={3} value={f.notes} onChange={(e) => set({ notes: e.target.value })} /></label>
        </div>
        {stopping && <p className="muted">The project keeps the stage it reached: {label(PROJECT_STAGES, project.stage)}.</p>}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save</button></div>
      </form>
    </Panel>
  );
}

interface DocRow {
  id: string;
  number: string;
  kind?: string;
  status: string;
  currency: string;
  total: string;
  customerName?: string;
  supplierName?: string;
  projectId?: string | null;
}

function LinkForm({ project, onClose, onLink }: { project: Project; onClose: () => void; onLink: (type: string, id: string) => Promise<void> }) {
  const { api, entity } = useSession();
  const [type, setType] = useState('INVOICE');
  const [docId, setDocId] = useState('');
  const endpoint = DOC_TYPES.find(([k]) => k === type)![2];
  const docs = useLoad(() => api.get<DocRow[]>(`${endpoint}?entityId=${entity!.id}`), [endpoint, entity!.id]);
  const free = (docs.data ?? []).filter((d) => !d.projectId && d.status !== 'CANCELLED');

  return (
    <Panel title={`Add a document to ${project.number}`} onClose={onClose}>
      <div className="grid-form">
        <label>Type
          <select value={type} onChange={(e) => { setType(e.target.value); setDocId(''); }}>
            {DOC_TYPES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label className="wide">Document
          <select value={docId} onChange={(e) => setDocId(e.target.value)}>
            <option value="">{docs.data ? (free.length ? 'Choose…' : 'None without a project') : 'Loading…'}</option>
            {free.map((d) => (
              <option key={d.id} value={d.id}>
                {d.number}{d.kind === 'CREDIT_NOTE' ? ' (credit note)' : ''} · {d.customerName ?? d.supplierName} · {d.currency} {money(d.total)}
              </option>
            ))}
          </select>
        </label>
        <div className="form-actions"><button type="button" disabled={!docId} onClick={() => onLink(type, docId)}>Add to project</button></div>
      </div>
      <ErrorText error={docs.error} />
    </Panel>
  );
}
