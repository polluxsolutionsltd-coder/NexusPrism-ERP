import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { money, num, today } from '../../format';
import { qs } from '../../api';
import { AmountInput } from '../../components/AmountInput';
import { AccountSelect } from '../../components/pickers';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import type { Account } from '../accounting/types';
import { MovesTable } from './Movements';
import {
  KIND_LABELS, parseReels, parseSerials, qty,
  type DocumentHeader, type DocumentLine, type Item, type MoveRow, type ProjectOption, type ReelView, type Warehouse,
} from './types';

type Kind = DocumentHeader['kind'];

const FORM_KINDS: [Kind, string, string][] = [
  ['ISSUE', 'Issue to a project or job', 'Takes stock out at average cost and charges it to cost of sales, or to the account you choose.'],
  ['RETURN', 'Return from a project', 'Brings unused stock back from a project at the cost it was issued at.'],
  ['TRANSFER', 'Transfer between stores and vans', 'Moves stock between warehouses at cost. No journal is posted.'],
  ['ADJUSTMENT', 'Stock count adjustment', 'Adds or writes off stock against stock adjustments, or the account you choose (e.g. opening balances).'],
];

export function StockDocuments() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const [kind, setKind] = useState('');
  const list = useLoad(() => api.get<DocumentHeader[]>(`/api/v1/inventory/documents${qs({ entityId: entity!.id, kind })}`), [entity!.id, kind]);
  const [creating, setCreating] = useState<Kind | null>(null);
  const [openId, setOpenId] = useState<string | null>(null);

  useEffect(() => {
    const k = route[2]?.toUpperCase();
    if (route[2] && FORM_KINDS.some(([x]) => x === k)) setCreating(k as Kind);
  }, [route]);

  const allowed = FORM_KINDS.filter(([k]) => (k === 'ADJUSTMENT' ? can('inventory.adjust') : can('inventory.manage')));

  return (
    <>
      <PageHeader title={`Issues, returns and transfers · ${entity!.name}`}>
        <select value={kind} onChange={(e) => setKind(e.target.value)} aria-label="Kind">
          <option value="">All movements</option>
          {FORM_KINDS.map(([k]) => <option key={k} value={k}>{KIND_LABELS[k]}s</option>)}
        </select>
        {creating === null && allowed.map(([k]) => (
          <button key={k} className={k === 'ISSUE' ? '' : 'secondary'} onClick={() => setCreating(k)}>New {KIND_LABELS[k].toLowerCase()}</button>
        ))}
      </PageHeader>
      {creating && (
        <DocumentForm kind={creating} onClose={() => setCreating(null)}
          onSaved={(id) => { setCreating(null); list.reload(); setOpenId(id); }} />
      )}
      {openId && <DocumentDetail id={openId} onClose={() => setOpenId(null)} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No stock movements yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Kind</th><th>From</th><th>To / project</th><th>Reference</th><th className="num">Value</th></tr></thead>
          <tbody>
            {list.data.map((d) => (
              <tr key={d.id} onClick={() => setOpenId(d.id)}>
                <td>{d.number}</td><td>{d.docDate}</td><td>{KIND_LABELS[d.kind]}</td><td>{d.warehouseCode}</td>
                <td>{d.toWarehouseCode ?? d.projectNumber ?? d.accountCode ?? ''}</td><td>{d.reference ?? ''}</td>
                <td className="num">{money(d.totalValue)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function DocumentDetail({ id, onClose }: { id: string; onClose: () => void }) {
  const { api } = useSession();
  const d = useLoad(() => api.get<{ header: DocumentHeader; lines: DocumentLine[]; moves: MoveRow[] }>(`/api/v1/inventory/documents/${id}`), [id]);
  if (!d.data) return <ErrorText error={d.error} />;
  const h = d.data.header;
  return (
    <Panel title={`${KIND_LABELS[h.kind]} ${h.number}`} onClose={onClose}>
      <div className="detail-grid">
        <div><span>Date</span>{h.docDate}</div>
        <div><span>{h.kind === 'RETURN' ? 'Into' : 'From'}</span>{h.warehouseCode}</div>
        {h.toWarehouseCode && <div><span>To</span>{h.toWarehouseCode}</div>}
        {h.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${h.projectId}`}>{h.projectNumber}</a></div>}
        {h.accountCode && <div><span>Account</span>{h.accountCode}</div>}
        {h.reference && <div><span>Reference</span>{h.reference}</div>}
        <div><span>Value</span><strong>{money(h.totalValue)}</strong></div>
      </div>
      <table>
        <thead><tr><th>Item</th><th>Description</th><th>Reel</th><th className="num">Quantity</th><th className="num">Unit cost</th><th className="num">Value</th></tr></thead>
        <tbody>
          {d.data.lines.map((l) => (
            <tr key={l.lineNo}><td>{l.itemCode}</td><td>{l.itemName}</td><td>{l.reelNumber ?? ''}</td>
              <td className="num">{qty(l.quantity)} {l.unit}</td><td className="num">{money(l.unitCost)}</td><td className="num">{money(l.value)}</td></tr>
          ))}
        </tbody>
      </table>
      {d.data.moves.some((m) => m.serial) && <MovesTable moves={d.data.moves.filter((m) => m.serial)} showDocument={false} />}
      {h.notes && <p className="inline-note">{h.notes}</p>}
    </Panel>
  );
}

interface Draft { key: number; itemId: string; quantity: string; unitCost: string; serials: string; reelId: string; reels: string }
const blankLine = (): Draft => ({ key: Date.now() + Math.random(), itemId: '', quantity: '', unitCost: '', serials: '', reelId: '', reels: '' });

function DocumentForm({ kind, onClose, onSaved }: { kind: Kind; onClose: () => void; onSaved: (id: string) => void }) {
  const { api, entity, can } = useSession();
  const [warehouseId, setWarehouseId] = useState('');
  const [toWarehouseId, setToWarehouseId] = useState('');
  const [projectId, setProjectId] = useState('');
  const [accountId, setAccountId] = useState('');
  const [date, setDate] = useState(today());
  const [reference, setReference] = useState('');
  const [notes, setNotes] = useState('');
  const [lines, setLines] = useState<Draft[]>([blankLine()]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const warehouses = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const items = useLoad(() => api.get<Item[]>(`/api/v1/inventory/items?entityId=${entity!.id}`), [entity!.id]);
  const projects = useLoad(() => (can('projects.read') ? api.get<ProjectOption[]>(`/api/v1/projects?entityId=${entity!.id}`) : undefined), [entity!.id]);
  const accounts = useLoad(() => (can('accounting.read') ? api.get<Account[]>(`/api/v1/accounting/accounts?entityId=${entity!.id}`) : undefined), [entity!.id]);
  const reels = useLoad(
    () => (warehouseId || kind === 'RETURN'
      ? api.get<ReelView[]>(`/api/v1/inventory/reels${qs({ entityId: entity!.id, warehouseId: kind === 'RETURN' ? undefined : warehouseId, includeEmpty: kind === 'RETURN' ? 'true' : undefined })}`)
      : undefined),
    [entity!.id, warehouseId, kind],
  );

  const active = (warehouses.data ?? []).filter((w) => w.isActive);
  const stockItems = (items.data ?? []).filter((i) => i.kind === 'STOCK');
  const itemOf = (id: string) => stockItems.find((i) => i.id === id);
  const set = (key: number, patch: Partial<Draft>) => setLines(lines.map((l) => (l.key === key ? { ...l, ...patch } : l)));
  const [, title, help] = FORM_KINDS.find(([k]) => k === kind)!;
  const openProjects = (projects.data ?? []).filter((p) => p.status !== 'CLOSED' && p.status !== 'CANCELLED');

  useEffect(() => {
    if (!warehouseId && active.length) setWarehouseId(active[0].id);
  }, [active.length]); // eslint-disable-line react-hooks/exhaustive-deps

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const chosen = lines.filter((l) => l.itemId);
    if (!chosen.length) return setError('Add at least one item');
    setBusy(true);
    try {
      const res = await api.post<{ header: { id: string } }>('/api/v1/inventory/documents', {
        entityId: entity!.id, kind, date, warehouseId, toWarehouseId: kind === 'TRANSFER' ? toWarehouseId : null,
        projectId: projectId || null, accountId: accountId || null, reference: reference || null, notes: notes || null,
        lines: chosen.map((l) => {
          const item = itemOf(l.itemId)!;
          const q = num(l.quantity);
          const incoming = kind === 'ADJUSTMENT' && q > 0;
          return {
            itemId: l.itemId, quantity: l.quantity, unitCost: incoming ? l.unitCost : null,
            serials: item.tracking === 'SERIAL' && !incoming ? parseSerials(l.serials).map((s) => s.serial) : null,
            newSerials: item.tracking === 'SERIAL' && incoming ? parseSerials(l.serials) : null,
            reelId: item.tracking === 'REEL' && !incoming ? l.reelId || null : null,
            reels: item.tracking === 'REEL' && incoming ? parseReels(l.reels) : null,
          };
        }),
      });
      onSaved(res.header.id);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title={title} onClose={onClose}>
      <p className="inline-note">{help}</p>
      <form onSubmit={submit} className="grid-form">
        <label>{kind === 'RETURN' ? 'Back into' : 'From'}
          <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} required>
            <option value="">Choose…</option>
            {active.map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
          </select>
        </label>
        {kind === 'TRANSFER' && (
          <label>To
            <select value={toWarehouseId} onChange={(e) => setToWarehouseId(e.target.value)} required>
              <option value="">Choose…</option>
              {active.filter((w) => w.id !== warehouseId).map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
            </select>
          </label>
        )}
        {(kind === 'ISSUE' || kind === 'RETURN') && (
          <label className="wide">Project
            <select value={projectId} onChange={(e) => setProjectId(e.target.value)} required={kind === 'RETURN'}>
              <option value="">{kind === 'ISSUE' ? 'No project (general use or sale)' : 'Choose project…'}</option>
              {openProjects.map((p) => <option key={p.id} value={p.id}>{p.number} · {p.name}</option>)}
            </select>
          </label>
        )}
        {(kind === 'ISSUE' || kind === 'ADJUSTMENT') && accounts.data && (
          <label className="wide">{kind === 'ISSUE' ? 'Charge to' : 'Against'}
            <AccountSelect accounts={accounts.data} value={accountId} onChange={setAccountId}
              filter={(a) => !a.isBank && a.systemKey !== 'INVENTORY' && a.type !== 'INCOME'} />
            <small className="muted">{kind === 'ISSUE' ? 'Blank charges cost of sales.' : 'Blank uses stock adjustments and write-offs.'}</small>
          </label>
        )}
        <label>Date<input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></label>
        <label>Reference<input value={reference} onChange={(e) => setReference(e.target.value)} placeholder={kind === 'ADJUSTMENT' ? 'Count sheet' : 'Requisition or job card'} /></label>

        <div className="full">
          <table className="lines">
            <thead><tr><th>Item</th><th className="num">Quantity</th>{kind === 'ADJUSTMENT' && <th className="num">Unit cost (if adding)</th>}<th>Serials or reel</th><th /></tr></thead>
            <tbody>
              {lines.map((l) => {
                const item = itemOf(l.itemId);
                const incoming = kind === 'ADJUSTMENT' && num(l.quantity) > 0;
                const itemReels = (reels.data ?? []).filter((r) => r.itemId === l.itemId);
                return (
                  <tr key={l.key}>
                    <td>
                      <select value={l.itemId} onChange={(e) => set(l.key, { itemId: e.target.value, reelId: '' })}>
                        <option value="">Choose item…</option>
                        {stockItems.map((i) => <option key={i.id} value={i.id}>{i.code} · {i.name} ({qty(i.onHand)} {i.unit})</option>)}
                      </select>
                    </td>
                    <td className="num">
                      <input value={l.quantity} inputMode="decimal" onChange={(e) => set(l.key, { quantity: e.target.value })} required={!!l.itemId}
                        placeholder={kind === 'ADJUSTMENT' ? '+ add, − remove' : ''} /> {item?.unit}
                    </td>
                    {kind === 'ADJUSTMENT' && (
                      <td className="num">{incoming ? <AmountInput value={l.unitCost} onChange={(e) => set(l.key, { unitCost: e.target.value })} required /> : ''}</td>
                    )}
                    <td>
                      {item?.tracking === 'SERIAL' && (
                        <textarea rows={2} value={l.serials} onChange={(e) => set(l.key, { serials: e.target.value })}
                          placeholder={incoming ? 'One per line: serial, MAC, IMEI' : 'Serial numbers, one per line'} />
                      )}
                      {item?.tracking === 'REEL' && !incoming && (
                        <select value={l.reelId} onChange={(e) => set(l.key, { reelId: e.target.value })} required>
                          <option value="">Choose reel…</option>
                          {itemReels.map((r) => <option key={r.id} value={r.id}>{r.reelNumber} · {qty(r.remaining)} {item.unit} left{kind === 'RETURN' ? ` (${r.warehouseCode})` : ''}</option>)}
                        </select>
                      )}
                      {item?.tracking === 'REEL' && incoming && (
                        <textarea rows={2} value={l.reels} onChange={(e) => set(l.key, { reels: e.target.value })} placeholder="One reel per line: number and length" />
                      )}
                    </td>
                    <td><button type="button" className="link" onClick={() => setLines(lines.filter((x) => x.key !== l.key))}>Remove</button></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <button type="button" className="secondary" onClick={() => setLines([...lines, blankLine()])}>Add line</button>
        </div>
        <label className="full">Notes<input value={notes} onChange={(e) => setNotes(e.target.value)} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : `Post ${KIND_LABELS[kind].toLowerCase()}`}</button></div>
      </form>
    </Panel>
  );
}
