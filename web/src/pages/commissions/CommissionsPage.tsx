import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { qs } from '../../api';
import { money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag, Tabs } from '../../components/ui';
import { BusinessLineFilter } from '../../components/pickers';
import { useTaxCodes } from '../../components/LineEditor';
import { DocumentActions } from '../../components/DocumentActions';
import { useAccountingLookups } from '../accounting/lookups';
import { AgreementForm } from './AgreementForm';
import { describeRate, describeTerm, type Agent, type AgentSummary, type Agreement, type Commission } from './types';

const TABS: [string, string][] = [
  ['due', 'Commission'],
  ['agreements', 'Agreements'],
  ['agents', 'Agents'],
];

const STATUSES: [string, string][] = [
  ['DUE', 'Due'],
  ['AWAITING_PAYMENT', 'Awaiting customer payment'],
  ['BILLED', 'Billed'],
  ['PAID', 'Paid'],
  ['CREDITED', 'Credited'],
];

export function CommissionsPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'due';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/commissions/${k}`)} />
      {active === 'due' && <CommissionList />}
      {active === 'agreements' && <Agreements />}
      {active === 'agents' && <Agents />}
    </>
  );
}

// ---- commission earned ---------------------------------------------------------------

function CommissionList() {
  const { api, entity, can } = useSession();
  const { businessLines } = useAccountingLookups();
  const [line, setLine] = useState('');
  const [agentId, setAgentId] = useState('');
  const [status, setStatus] = useState('');
  const [paying, setPaying] = useState<AgentSummary | null>(null);
  const summary = useLoad(() => api.get<AgentSummary[]>(`/api/v1/commissions/summary${qs({ entityId: entity!.id, businessLineId: line })}`), [entity!.id, line]);
  const rows = useLoad(
    () => api.get<Commission[]>(`/api/v1/commissions${qs({ entityId: entity!.id, businessLineId: line, agentId, status })}`),
    [entity!.id, line, agentId, status],
  );
  const canPay = can('commissions.manage') && can('purchasing.manage');
  const cur = entity!.baseCurrency;

  return (
    <>
      <PageHeader title={`Commission by agent · ${entity!.name} (${cur})`}>
        <BusinessLineFilter lines={businessLines.data ?? []} value={line} onChange={setLine} />
      </PageHeader>
      <p className="muted">Statements are private: they show an agent what was earned, paid and still owed, with a projection for ongoing agreements, and only admins can print them.</p>
      {paying && <PayoutForm agent={paying} onClose={() => setPaying(null)} onDone={() => { setPaying(null); summary.reload(); rows.reload(); }} />}
      <ErrorText error={summary.error} />
      {!summary.data ? <Loading /> : summary.data.length === 0 ? <Empty>No commission has been earned yet. Add an agent and an agreement to start.</Empty> : (
        <table>
          <thead><tr><th>Agent</th><th className="num">Earned</th><th className="num">Billed</th><th className="num">Paid</th><th className="num">Due now</th><th className="num">Awaiting customer payment</th><th>Private statement</th><th /></tr></thead>
          <tbody>
            {summary.data.map((s) => (
              <tr key={s.agentId}>
                <td>{s.agentName}</td>
                <td className="num">{money(s.earned)}</td>
                <td className="num">{money(s.billed)}</td>
                <td className="num">{money(s.paid)}</td>
                <td className="num"><strong>{money(s.payableNow)}</strong></td>
                <td className="num">{money(s.awaitingPayment)}</td>
                <td><DocumentActions compact path={`/api/v1/documents/commission-statements/${s.agentId}.pdf?entityId=${entity!.id}`} number={`Commission statement ${s.agentName}`} /></td>
                <td>{canPay && Number(s.payableNow) > 0 && <button type="button" className="link" onClick={() => setPaying(s)}>Bill commission due</button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <PageHeader title="Commission per invoice">
        <select value={agentId} onChange={(e) => setAgentId(e.target.value)} aria-label="Agent">
          <option value="">All agents</option>
          {(summary.data ?? []).map((s) => <option key={s.agentId} value={s.agentId}>{s.agentName}</option>)}
        </select>
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
          <option value="">All statuses</option>
          {STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
      </PageHeader>
      <ErrorText error={rows.error} />
      {!rows.data ? <Loading /> : rows.data.length === 0 ? <Empty>Nothing to show.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead><tr><th>Invoice</th><th>Date</th><th>Customer</th><th>Business line</th><th>Agent</th><th>Terms</th><th className="num">Invoice before VAT</th><th className="num">Commission</th><th className="num">Earned</th><th className="num">Billed</th><th className="num">Due now</th><th>Status</th></tr></thead>
            <tbody>
              {rows.data.map((c) => (
                <tr key={c.id}>
                  <td>{c.invoiceNumber}</td><td>{c.invoiceDate}</td><td>{c.customerName}</td><td>{c.businessLineName ?? ''}</td><td>{c.agentName}</td>
                  <td>{c.basis === 'PERCENT' ? `${Number(c.rate)}%` : 'Fixed'}, {c.payableOn === 'PAYMENT' ? 'on payment' : 'on invoice'}</td>
                  <td className="num">{money(c.baseAmount)}</td>
                  <td className="num">{money(c.amountAfterCredits)}</td>
                  <td className="num">{money(c.earned)}</td>
                  <td className="num">{money(c.billed)}</td>
                  <td className="num">{money(c.payableNow)}</td>
                  <td><StatusTag status={c.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function PayoutForm({ agent, onClose, onDone }: { agent: AgentSummary; onClose: () => void; onDone: () => void }) {
  const taxCodes = useTaxCodes();
  const { api, entity } = useSession();
  const [f, setF] = useState({ billDate: today(), supplierInvoiceNumber: '', taxCode: 'D' });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.post('/api/v1/commissions/payouts', {
        entityId: entity!.id, agentId: agent.agentId, billDate: f.billDate,
        supplierInvoiceNumber: f.supplierInvoiceNumber || null, taxCode: f.taxCode,
      });
      onDone();
      window.location.hash = '#/purchasing/bills';
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={`Bill commission due to ${agent.agentName}`} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <p className="muted">
          This makes a draft bill from {agent.agentName} for {entity!.baseCurrency} {money(agent.payableNow)}, one line per invoice, charged to
          Commissions paid under each invoice's business line. Post it and pay it under Purchasing; deduct withholding tax on the payment.
        </p>
        <div className="grid-form">
          <label>Bill date<input type="date" value={f.billDate} onChange={(e) => setF({ ...f, billDate: e.target.value })} required /></label>
          <label>Agent's invoice no.<input value={f.supplierInvoiceNumber} onChange={(e) => setF({ ...f, supplierInvoiceNumber: e.target.value })} placeholder="Leave blank to number it" /></label>
          <label>Tax
            <select value={f.taxCode} onChange={(e) => setF({ ...f, taxCode: e.target.value })}>
              {taxCodes.map(([code, label]) => <option key={code} value={code}>{code} · {label}{code === 'D' ? ' (agent not VAT registered)' : ''}</option>)}
            </select>
          </label>
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Creating…' : 'Create draft bill'}</button></div>
      </form>
    </Panel>
  );
}

// ---- agreements ----------------------------------------------------------------------

function Agreements() {
  const { api, entity, can } = useSession();
  const [adding, setAdding] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const list = useLoad(() => api.get<Agreement[]>(`/api/v1/commissions/agreements?entityId=${entity!.id}`), [entity!.id]);

  async function end(a: Agreement) {
    const date = prompt(`End ${a.agentName}'s commission on ${a.customerName}? Invoices dated after this date earn nothing.`, today());
    if (!date) return;
    setError(null);
    try {
      await api.post(`/api/v1/commissions/agreements/${a.id}/end`, { endDate: date });
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`Commission agreements · ${entity!.name}`}>
        {can('commissions.manage') && !adding && <button onClick={() => setAdding(true)}>New agreement</button>}
      </PageHeader>
      <p className="muted">An agreement says what an agent earns on a customer they introduced: on every invoice for as long as the business continues, or once.</p>
      {adding && <AgreementForm onClose={() => setAdding(false)} onSaved={() => { setAdding(false); list.reload(); }} />}
      <ErrorText error={error ?? list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No agreements yet.</Empty> : (
        <table>
          <thead><tr><th>Agent</th><th>Customer</th><th>Business line</th><th>Commission</th><th>Terms</th><th>From</th><th>Status</th><th /></tr></thead>
          <tbody>
            {list.data.map((a) => (
              <tr key={a.id}>
                <td>{a.agentName}</td><td>{a.customerName}</td><td>{a.businessLineName ?? 'All'}</td>
                <td>{describeRate(a, entity!.baseCurrency, money)}</td>
                <td>{describeTerm(a)}</td>
                <td>{a.startDate}</td>
                <td><StatusTag status={a.status} /></td>
                <td>{can('commissions.manage') && a.status === 'ACTIVE' && <button type="button" className="link" onClick={() => end(a)}>End</button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

// ---- agents --------------------------------------------------------------------------

function Agents() {
  const { api, can, entity } = useSession();
  const [adding, setAdding] = useState(false);
  const [editing, setEditing] = useState<Agent | null>(null);
  const [error, setError] = useState<string | null>(null);
  const list = useLoad(() => api.get<Agent[]>('/api/v1/commissions/agents'), []);
  const canEdit = can('commissions.manage') && can('purchasing.manage');

  async function toggle(a: Agent) {
    setError(null);
    try {
      await api.put(`/api/v1/commissions/agents/${a.id}`, { notes: a.notes, isActive: !a.isActive });
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title="Commission agents">
        {can('commissions.manage') && can('purchasing.manage') && !adding && <button onClick={() => setAdding(true)}>New agent</button>}
      </PageHeader>
      <p className="muted">People or firms who bring business to the group. Each is paid through a supplier record, so payments carry withholding tax and a payment voucher.</p>
      {adding && <AgentForm onClose={() => setAdding(false)} onSaved={() => { setAdding(false); list.reload(); }} />}
      {editing && <AgentEditForm key={editing.id} agent={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); list.reload(); }} />}
      <ErrorText error={error ?? list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No agents yet.</Empty> : (
        <table>
          <thead><tr><th>Code</th><th>Name</th><th>KRA PIN</th><th>Phone</th><th>Paid to</th><th>Notes</th><th>Status</th><th>Private statement</th><th /></tr></thead>
          <tbody>
            {list.data.map((a) => (
              <tr key={a.id}>
                <td>{a.code}</td><td>{a.name}</td><td>{a.kraPin ?? ''}</td><td>{a.phone ?? ''}</td><td>{a.bankDetails ?? ''}</td><td>{a.notes ?? ''}</td>
                <td><StatusTag status={a.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
                <td><DocumentActions compact path={`/api/v1/documents/commission-statements/${a.id}.pdf?entityId=${entity!.id}`} number={`Commission statement ${a.name}`} /></td>
                <td className="row-actions">
                  {canEdit && <button type="button" className="link" onClick={() => setEditing(a)}>Edit</button>}{' '}
                  {can('commissions.manage') && <button type="button" className="link" onClick={() => toggle(a)}>{a.isActive ? 'Deactivate' : 'Reactivate'}</button>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function AgentForm({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const suppliers = useLoad(() => api.get<{ supplier: { id: string; name: string; code: string; internalEntityId: string | null } }[]>('/api/v1/purchasing/suppliers'), []);
  const [existing, setExisting] = useState('');
  const [f, setF] = useState({ code: '', name: '', kraPin: '', phone: '', email: '', bankDetails: '', notes: '' });
  const [error, setError] = useState<string | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/commissions/agents', existing ? { supplierId: existing, notes: f.notes || null } : {
        notes: f.notes || null,
        supplier: {
          code: f.code.toUpperCase(), name: f.name, kraPin: f.kraPin || null, phone: f.phone || null, email: f.email || null,
          bankDetails: f.bankDetails || null, currency: 'KES', paymentTermsDays: 0,
        },
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title="New commission agent" onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">Already a supplier?
            <select value={existing} onChange={(e) => setExisting(e.target.value)}>
              <option value="">No, enter their details</option>
              {(suppliers.data ?? []).filter((s) => !s.supplier.internalEntityId).map(({ supplier: s }) => <option key={s.id} value={s.id}>{s.name} ({s.code})</option>)}
            </select>
          </label>
          {!existing && (
            <>
              <label>Code<input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} placeholder="e.g. AG-KAMAU" required /></label>
              <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></label>
              <label>KRA PIN<input value={f.kraPin} onChange={(e) => setF({ ...f, kraPin: e.target.value })} placeholder="A012345678Z" /></label>
              <label>Phone<input value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></label>
              <label>Email<input type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></label>
              <label className="wide">Bank or M-PESA details<input value={f.bankDetails} onChange={(e) => setF({ ...f, bankDetails: e.target.value })} /></label>
            </>
          )}
          <label className="wide">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} placeholder="e.g. introduced Kenya Railways" /></label>
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save agent</button></div>
      </form>
    </Panel>
  );
}

function AgentEditForm({ agent, onClose, onSaved }: { agent: Agent; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({
    name: agent.name, kraPin: agent.kraPin ?? '', phone: agent.phone ?? '', email: agent.email ?? '',
    bankDetails: agent.bankDetails ?? '', notes: agent.notes ?? '', isActive: agent.isActive,
  });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.put(`/api/v1/commissions/agents/${agent.id}`, {
        ...f, kraPin: f.kraPin || null, phone: f.phone || null, email: f.email || null,
        bankDetails: f.bankDetails || null, notes: f.notes || null,
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={`Edit ${agent.name} (${agent.code})`} onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} required /></label>
          <label>KRA PIN<input value={f.kraPin} onChange={(e) => setF({ ...f, kraPin: e.target.value })} placeholder="A012345678Z" /></label>
          <label>Phone<input value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></label>
          <label>Email<input type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></label>
          <label className="wide">Bank or M-PESA details<input value={f.bankDetails} onChange={(e) => setF({ ...f, bankDetails: e.target.value })} /></label>
          <label className="wide">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
          <label>Status
            <select value={f.isActive ? 'yes' : 'no'} onChange={(e) => setF({ ...f, isActive: e.target.value === 'yes' })}>
              <option value="yes">Active</option>
              <option value="no">Inactive</option>
            </select>
          </label>
        </div>
        <p className="muted">These details are on the agent's supplier record ({agent.code}), so bills and payment vouchers use them too.</p>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : 'Save changes'}</button></div>
      </form>
    </Panel>
  );
}
