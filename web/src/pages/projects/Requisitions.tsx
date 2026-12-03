import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { qs } from '../../api';
import { money, today } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { parseSerials, qty, type Item, type ReelView, type Warehouse } from '../inventory/types';
import { REQUISITION_STATUSES, type BoqLine, type Requisition, type RequisitionHeader } from './deliveryTypes';
import { label, type Project } from './types';

/** Material requisitions: for one project, or every project in the company. */
export function Requisitions({ projectId }: { projectId?: string }) {
  const { api, entity, can } = useSession();
  const [status, setStatus] = useState(projectId ? '' : 'OPEN');
  const list = useLoad(
    () => api.get<RequisitionHeader[]>(`/api/v1/projects/requisitions${qs({ entityId: entity!.id, projectId, status })}`),
    [entity!.id, projectId, status],
  );
  const [creating, setCreating] = useState(false);
  const [openId, setOpenId] = useState<string | null>(null);

  const body = (
    <>
      {creating && <RequisitionForm projectId={projectId} onClose={() => setCreating(false)} onSaved={(id) => { setCreating(false); list.reload(); setOpenId(id); }} />}
      {openId && <RequisitionView id={openId} onClose={() => setOpenId(null)} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No requisitions{status === 'OPEN' ? ' waiting' : ''}.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Requested</th>{!projectId && <th>Project</th>}<th>From</th><th>Needed by</th><th>By</th><th>Status</th><th className="num">Issued</th></tr></thead>
            <tbody>
              {list.data.map((r) => (
                <tr key={r.id} onClick={() => setOpenId(r.id)}>
                  <td>{r.number}</td><td>{r.requestedAt.slice(0, 10)}</td>
                  {!projectId && <td>{r.projectNumber} · {r.projectName}</td>}
                  <td>{r.warehouseCode}</td><td>{r.neededBy ?? ''}</td><td>{r.requestedByName ?? ''}</td>
                  <td><StatusTag status={r.status} /></td>
                  <td className="num">{Number(r.requested) ? `${Math.round((Number(r.issued) / Number(r.requested)) * 100)}%` : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );

  const filter = (
    <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
      <option value="OPEN">Open</option>
      <option value="">All</option>
      {REQUISITION_STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
    </select>
  );
  const newButton = can('projects.manage') && !creating && <button onClick={() => setCreating(true)}>New requisition</button>;

  if (projectId) {
    return (
      <>
        <div className="doc-toolbar"><div className="actions">{filter}{newButton}</div></div>
        {body}
      </>
    );
  }
  return (
    <>
      <PageHeader title={`Material requisitions · ${entity!.name}`}>{filter}{newButton}</PageHeader>
      <p className="inline-note">Sites ask the store for materials; a manager approves; the store issues against the requisition and the stock is charged to the project.</p>
      {body}
    </>
  );
}

interface Draft { key: number; itemId: string; boqLineId: string; quantity: string }

function RequisitionForm({ projectId, onClose, onSaved }: { projectId?: string; onClose: () => void; onSaved: (id: string) => void }) {
  const { api, entity } = useSession();
  const [project, setProject] = useState(projectId ?? '');
  const [warehouseId, setWarehouseId] = useState('');
  const [neededBy, setNeededBy] = useState('');
  const [notes, setNotes] = useState('');
  const [lines, setLines] = useState<Draft[]>([{ key: 1, itemId: '', boqLineId: '', quantity: '' }]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const projects = useLoad(() => (projectId ? undefined : api.get<Project[]>(`/api/v1/projects${qs({ entityId: entity!.id, status: 'ACTIVE' })}`)), [entity!.id]);
  const warehouses = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const items = useLoad(() => api.get<Item[]>(`/api/v1/inventory/items?entityId=${entity!.id}`), [entity!.id]);
  const boq = useLoad(() => (project ? api.get<BoqLine[]>(`/api/v1/projects/${project}/boq`) : undefined), [project]);
  const stockItems = (items.data ?? []).filter((i) => i.kind === 'STOCK' && i.isActive);
  const boqMaterials = (boq.data ?? []).filter((b) => b.kind === 'MATERIAL' && b.itemId);
  const set = (key: number, patch: Partial<Draft>) => setLines(lines.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  function fromBoq() {
    const open = boqMaterials.filter((b) => Number(b.quantity) > Number(b.requested));
    if (!open.length) return setError('Every material on the BOQ has already been requested');
    setLines(open.map((b, n) => ({ key: n + 1, itemId: b.itemId!, boqLineId: String(b.id), quantity: String(Number(b.quantity) - Number(b.requested)) })));
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      const res = await api.post<Requisition>('/api/v1/projects/requisitions', {
        projectId: project, warehouseId, neededBy: neededBy || null, notes: notes || null,
        lines: lines.filter((l) => l.itemId).map((l) => ({ itemId: l.itemId, boqLineId: l.boqLineId ? Number(l.boqLineId) : null, quantity: l.quantity.replace(/,/g, '') })),
      });
      onSaved(res.header.id);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title="New material requisition" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        {!projectId && (
          <label className="wide">Project
            <select value={project} onChange={(e) => setProject(e.target.value)} required>
              <option value="">Choose project…</option>
              {(projects.data ?? []).map((p) => <option key={p.id} value={p.id}>{p.number} · {p.name}</option>)}
            </select>
          </label>
        )}
        <label>From store or van
          <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} required>
            <option value="">Choose…</option>
            {(warehouses.data ?? []).filter((w) => w.isActive).map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
          </select>
        </label>
        <label>Needed by<input type="date" value={neededBy} onChange={(e) => setNeededBy(e.target.value)} /></label>
        <div className="full">
          <table className="lines">
            <thead><tr><th>Item</th><th>BOQ line</th><th className="num">Quantity</th><th /></tr></thead>
            <tbody>
              {lines.map((l) => {
                const item = stockItems.find((i) => i.id === l.itemId);
                return (
                  <tr key={l.key}>
                    <td>
                      <select value={l.itemId} onChange={(e) => set(l.key, { itemId: e.target.value, boqLineId: boqMaterials.find((b) => b.itemId === e.target.value)?.id.toString() ?? '' })}>
                        <option value="">Choose item…</option>
                        {stockItems.map((i) => <option key={i.id} value={i.id}>{i.code} · {i.name} ({qty(i.onHand)} {i.unit} in stock)</option>)}
                      </select>
                    </td>
                    <td>
                      <select value={l.boqLineId} onChange={(e) => set(l.key, { boqLineId: e.target.value })}>
                        <option value="">Not on the BOQ</option>
                        {boqMaterials.filter((b) => !l.itemId || b.itemId === l.itemId).map((b) => (
                          <option key={b.id} value={b.id}>{b.lineNo}. {b.description} ({qty(b.requested)} of {qty(b.quantity)} requested)</option>
                        ))}
                      </select>
                    </td>
                    <td className="num"><input value={l.quantity} inputMode="decimal" onChange={(e) => set(l.key, { quantity: e.target.value })} required={!!l.itemId} /> {item?.unit}</td>
                    <td><button type="button" className="link" onClick={() => setLines(lines.filter((x) => x.key !== l.key))}>Remove</button></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <div className="actions">
            <button type="button" className="secondary" onClick={() => setLines([...lines, { key: Date.now(), itemId: '', boqLineId: '', quantity: '' }])}>Add line</button>
            {boqMaterials.length > 0 && <button type="button" className="secondary" onClick={fromBoq}>Fill from BOQ</button>}
          </div>
        </div>
        <label className="full">Notes<input value={notes} onChange={(e) => setNotes(e.target.value)} placeholder="e.g. For level 2 risers, deliver to site gate B" /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : 'Submit for approval'}</button></div>
      </form>
    </Panel>
  );
}

interface IssueDraft { quantity: string; serials: string; reelId: string }

function RequisitionView({ id, onClose, onChanged }: { id: string; onClose: () => void; onChanged: () => void }) {
  const { api, entity, can } = useSession();
  const r = useLoad(() => api.get<Requisition>(`/api/v1/projects/requisitions/${id}`), [id]);
  const [issuing, setIssuing] = useState(false);
  const [drafts, setDrafts] = useState<Record<number, IssueDraft>>({});
  const [date, setDate] = useState(today());
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const warehouseId = r.data?.header.warehouseId;
  const reels = useLoad(() => (issuing && warehouseId ? api.get<ReelView[]>(`/api/v1/inventory/reels${qs({ entityId: entity!.id, warehouseId })}`) : undefined), [issuing, warehouseId]);

  if (!r.data) return <ErrorText error={r.error} />;
  const { header: h, lines, issues } = r.data;
  const open = ['SUBMITTED', 'APPROVED', 'PARTLY_ISSUED'].includes(h.status);
  const issuable = (h.status === 'APPROVED' || h.status === 'PARTLY_ISSUED') && can('inventory.manage');

  async function act(path: string, body?: unknown) {
    setError(null);
    setBusy(true);
    try {
      await api.post(`/api/v1/projects/requisitions/${id}/${path}`, body);
      setIssuing(false);
      r.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  function startIssue() {
    const d: Record<number, IssueDraft> = {};
    for (const l of lines) d[l.id] = { quantity: String(Math.max(0, Math.min(Number(l.quantity) - Number(l.issued), Number(l.inStock)))), serials: '', reelId: '' };
    setDrafts(d);
    setIssuing(true);
  }

  const setDraft = (lineId: number, patch: Partial<IssueDraft>) => setDrafts({ ...drafts, [lineId]: { ...drafts[lineId], ...patch } });

  return (
    <Panel title={`Requisition ${h.number}`} onClose={onClose}>
      <div className="detail-grid">
        <div><span>Project</span><a href={`#/projects/projects/${h.projectId}/requisitions`}>{h.projectNumber} · {h.projectName}</a></div>
        <div><span>From</span>{h.warehouseCode} · {h.warehouseName}</div>
        <div><span>Status</span><StatusTag status={h.status} /> {label(REQUISITION_STATUSES, h.status)}</div>
        <div><span>Requested</span>{h.requestedByName ?? ''} {h.requestedAt.slice(0, 10)}</div>
        {h.neededBy && <div><span>Needed by</span>{h.neededBy}</div>}
        {h.decidedByName && <div><span>{h.status === 'REJECTED' ? 'Rejected' : 'Approved'} by</span>{h.decidedByName} {h.decidedAt?.slice(0, 10)}</div>}
      </div>
      {h.notes && <p>{h.notes}</p>}
      {h.decisionNote && <p className="inline-note">{h.decisionNote}</p>}
      <table className={issuing ? 'lines' : ''}>
        <thead><tr><th>Item</th><th>BOQ line</th><th className="num">Requested</th><th className="num">Issued</th><th className="num">In {h.warehouseCode}</th>{issuing && <><th className="num">Issue now</th><th>Serials or reel</th></>}</tr></thead>
        <tbody>
          {lines.map((l) => (
            <tr key={l.id}>
              <td>{l.itemCode} · {l.itemName}</td><td>{l.boqDescription ?? ''}</td>
              <td className="num">{qty(l.quantity)} {l.unit}</td><td className="num">{qty(l.issued)}</td>
              <td className={`num${Number(l.inStock) < Number(l.quantity) - Number(l.issued) ? ' negative' : ''}`}>{qty(l.inStock)}</td>
              {issuing && (
                <>
                  <td className="num"><input value={drafts[l.id]?.quantity ?? ''} inputMode="decimal" onChange={(e) => setDraft(l.id, { quantity: e.target.value })} disabled={Number(l.issued) >= Number(l.quantity)} /></td>
                  <td>
                    {l.tracking === 'SERIAL' && <textarea rows={2} value={drafts[l.id]?.serials ?? ''} onChange={(e) => setDraft(l.id, { serials: e.target.value })} placeholder="Serial numbers, one per line" />}
                    {l.tracking === 'REEL' && (
                      <select value={drafts[l.id]?.reelId ?? ''} onChange={(e) => setDraft(l.id, { reelId: e.target.value })}>
                        <option value="">Choose reel…</option>
                        {(reels.data ?? []).filter((x) => x.itemId === l.itemId).map((x) => <option key={x.id} value={x.id}>{x.reelNumber} · {qty(x.remaining)} {l.unit} left</option>)}
                      </select>
                    )}
                  </td>
                </>
              )}
            </tr>
          ))}
        </tbody>
      </table>
      {issues.length > 0 && (
        <p className="inline-note">
          Issued on {issues.map((i, n) => <span key={i.id}>{n ? ', ' : ''}<a href={`#/inventory/movements`}>{i.number}</a> ({i.docDate}, {money(i.totalValue)})</span>)}
        </p>
      )}
      {issuing && (
        <div className="grid-form">
          <label>Issue date<input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></label>
        </div>
      )}
      <ErrorText error={error} />
      <div className="form-actions">
        {open && can('projects.manage') && !issuing && (
          <button className="secondary" disabled={busy} onClick={() => {
            const note = prompt(Number(h.issued) > 0 ? 'Close this requisition short? Note (optional):' : 'Cancel this requisition? Note (optional):');
            if (note !== null) act('cancel', { note });
          }}>{Number(h.issued) > 0 ? 'Close short' : 'Cancel'}</button>
        )}
        {h.status === 'SUBMITTED' && can('projects.approve') && (
          <>
            <button className="secondary" disabled={busy} onClick={() => { const note = prompt('Why is it rejected?'); if (note) act('reject', { note }); }}>Reject</button>
            <button disabled={busy} onClick={() => act('approve')}>Approve</button>
          </>
        )}
        {issuable && !issuing && <button onClick={startIssue}>Issue stock</button>}
        {issuing && (
          <>
            <button className="secondary" onClick={() => setIssuing(false)}>Back</button>
            <button disabled={busy} onClick={() => act('issue', {
              date,
              lines: lines.filter((l) => Number((drafts[l.id]?.quantity ?? '0').replace(/,/g, '')) > 0).map((l) => ({
                lineId: l.id, quantity: drafts[l.id].quantity.replace(/,/g, ''),
                serials: l.tracking === 'SERIAL' ? parseSerials(drafts[l.id].serials).map((s) => s.serial) : null,
                reelId: l.tracking === 'REEL' ? drafts[l.id].reelId || null : null,
              })),
            })}>{busy ? 'Issuing…' : 'Post issue'}</button>
          </>
        )}
      </div>
    </Panel>
  );
}
