import { useEffect, useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money, num, round2 } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { Empty, ErrorText, Loading } from '../../components/ui';
import type { Item } from '../inventory/types';
import { qty } from '../inventory/types';
import { BOQ_KINDS, type BoqLine } from './deliveryTypes';
import { label } from './types';

interface Draft { key: string; id: number | null; section: string; kind: string; itemId: string; description: string; unit: string; quantity: string; unitCost: string; unitPrice: string; inUse: boolean }

const toDraft = (l: BoqLine): Draft => ({
  key: String(l.id), id: l.id, section: l.section ?? '', kind: l.kind, itemId: l.itemId ?? '', description: l.description, unit: l.unit,
  quantity: String(Number(l.quantity)), unitCost: String(Number(l.unitCost)), unitPrice: String(Number(l.unitPrice)), inUse: l.inUse,
});
const blank = (section = ''): Draft => ({ key: `n${Math.random()}`, id: null, section, kind: 'MATERIAL', itemId: '', description: '', unit: '', quantity: '', unitCost: '', unitPrice: '', inUse: false });

/** The project's bill of quantities, with progress against each line. */
export function Boq({ projectId, editable }: { projectId: string; editable: boolean }) {
  const { api, can } = useSession();
  const boq = useLoad(() => api.get<BoqLine[]>(`/api/v1/projects/${projectId}/boq`), [projectId]);
  const items = useLoad(() => (can('inventory.read') || can('sales.read') || can('purchasing.read') ? api.get<Item[]>('/api/v1/inventory/items') : undefined), []);
  const [editing, setEditing] = useState(false);
  const [rows, setRows] = useState<Draft[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (editing && boq.data) setRows(boq.data.length ? boq.data.map(toDraft) : [blank()]);
  }, [editing]); // eslint-disable-line react-hooks/exhaustive-deps

  if (boq.error) return <ErrorText error={boq.error} />;
  if (!boq.data) return <Loading />;
  const lines = boq.data;
  const itemList = (items.data ?? []).filter((i) => i.isActive);
  const set = (key: string, patch: Partial<Draft>) => setRows(rows.map((r) => (r.key === key ? { ...r, ...patch } : r)));
  const move = (i: number, d: number) => {
    const next = [...rows];
    [next[i], next[i + d]] = [next[i + d], next[i]];
    setRows(next);
  };

  async function save() {
    setError(null);
    setBusy(true);
    try {
      await api.put(`/api/v1/projects/${projectId}/boq`, {
        lines: rows.filter((r) => r.description || r.itemId || r.quantity).map((r) => ({
          id: r.id, section: r.section || null, kind: r.kind, itemId: r.itemId || null, description: r.description || null,
          unit: r.unit || null, quantity: r.quantity, unitCost: r.unitCost || '0', unitPrice: r.unitPrice || '0',
        })),
      });
      setEditing(false);
      boq.reload();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  if (editing) {
    const costTotal = rows.reduce((s, r) => s + num(r.quantity || 0) * num(r.unitCost || 0), 0);
    const priceTotal = rows.reduce((s, r) => s + num(r.quantity || 0) * num(r.unitPrice || 0), 0);
    return (
      <>
        <p className="inline-note">Lines keep their order. Pick a stock item for materials so requisitions and job costing can follow them. Prices are before VAT.</p>
        <div className="scroll-x">
          <table className="lines">
            <thead><tr><th>Section</th><th>Kind</th><th>Item</th><th>Description</th><th>Unit</th><th className="num">Qty</th><th className="num">Unit cost</th><th className="num">Unit price</th><th className="num">Cost</th><th /></tr></thead>
            <tbody>
              {rows.map((r, i) => (
                <tr key={r.key}>
                  <td><input value={r.section} onChange={(e) => set(r.key, { section: e.target.value })} placeholder="e.g. Level 2" /></td>
                  <td>
                    <select value={r.kind} onChange={(e) => set(r.key, { kind: e.target.value })}>
                      {BOQ_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
                    </select>
                  </td>
                  <td>
                    <select value={r.itemId} onChange={(e) => {
                      const it = itemList.find((x) => x.id === e.target.value);
                      set(r.key, { itemId: e.target.value, description: it && !r.description ? it.name : r.description, unit: it && !r.unit ? it.unit : r.unit });
                    }}>
                      <option value="">None</option>
                      {itemList.map((it) => <option key={it.id} value={it.id}>{it.code}</option>)}
                    </select>
                  </td>
                  <td><input value={r.description} onChange={(e) => set(r.key, { description: e.target.value })} /></td>
                  <td style={{ width: '4.5rem' }}><input value={r.unit} onChange={(e) => set(r.key, { unit: e.target.value })} placeholder="pcs" /></td>
                  <td className="num"><AmountInput value={r.quantity} onChange={(e) => set(r.key, { quantity: e.target.value })} /></td>
                  <td className="num"><AmountInput value={r.unitCost} onChange={(e) => set(r.key, { unitCost: e.target.value })} /></td>
                  <td className="num"><AmountInput value={r.unitPrice} onChange={(e) => set(r.key, { unitPrice: e.target.value })} /></td>
                  <td className="num">{money(round2(num(r.quantity || 0) * num(r.unitCost || 0)))}</td>
                  <td className="nowrap">
                    <button type="button" className="link" disabled={i === 0} onClick={() => move(i, -1)} aria-label="Move up">↑</button>
                    <button type="button" className="link" disabled={i === rows.length - 1} onClick={() => move(i, 1)} aria-label="Move down">↓</button>
                    {!r.inUse && <button type="button" className="link" onClick={() => setRows(rows.filter((x) => x.key !== r.key))}>Remove</button>}
                  </td>
                </tr>
              ))}
            </tbody>
            <tfoot><tr><th colSpan={8}>Total cost · price {money(round2(priceTotal))}</th><th className="num">{money(round2(costTotal))}</th><th /></tr></tfoot>
          </table>
        </div>
        <ErrorText error={error} />
        <div className="form-actions">
          <button type="button" className="secondary" onClick={() => setRows([...rows, blank(rows[rows.length - 1]?.section)])}>Add line</button>
          <button type="button" className="secondary" onClick={() => setEditing(false)}>Cancel</button>
          <button type="button" onClick={save} disabled={busy}>{busy ? 'Saving…' : 'Save BOQ'}</button>
        </div>
      </>
    );
  }

  const byKind = BOQ_KINDS.map(([k, l]) => {
    const ls = lines.filter((x) => x.kind === k);
    return { k, l, cost: ls.reduce((s, x) => s + Number(x.costTotal), 0), price: ls.reduce((s, x) => s + Number(x.priceTotal), 0), n: ls.length };
  }).filter((x) => x.n);
  const totalCost = byKind.reduce((s, x) => s + x.cost, 0);
  const totalPrice = byKind.reduce((s, x) => s + x.price, 0);
  let lastSection: string | null | undefined;

  return (
    <>
      {editable && <div className="doc-toolbar"><button onClick={() => setEditing(true)}>{lines.length ? 'Edit BOQ' : 'Start the BOQ'}</button></div>}
      {lines.length === 0 ? <Empty>No bill of quantities yet.</Empty> : (
        <>
          <div className="stat-row">
            {byKind.map((x) => <div key={x.k}><span>{x.l}</span><strong>{money(x.cost)}</strong></div>)}
            <div><span>Total cost</span><strong>{money(totalCost)}</strong></div>
            <div><span>Total price</span><strong>{money(totalPrice)}</strong></div>
            <div><span>Margin</span><strong className={totalPrice < totalCost ? 'negative' : ''}>{money(totalPrice - totalCost)}{totalPrice ? ` (${Math.round(((totalPrice - totalCost) / totalPrice) * 100)}%)` : ''}</strong></div>
          </div>
          <div className="scroll-x">
            <table>
              <thead><tr><th>#</th><th>Description</th><th>Kind</th><th className="num">Qty</th><th className="num">Unit cost</th><th className="num">Cost</th><th className="num">Price</th><th className="num">Progress</th></tr></thead>
              <tbody>
                {lines.flatMap((x) => {
                  const out = [];
                  if (x.section !== lastSection && x.section) out.push(<tr key={`s${x.id}`} className="group-row"><th colSpan={8}>{x.section}</th></tr>);
                  lastSection = x.section;
                  const progress = x.kind === 'MATERIAL' && x.itemId
                    ? `${qty(x.issued)} of ${qty(x.quantity)} ${x.unit} issued`
                    : x.kind === 'LABOUR' && Number(x.hours) ? `${qty(x.hours)} h booked` : '';
                  out.push(
                    <tr key={x.id}>
                      <td>{x.lineNo}</td><td>{x.itemCode && <span className="muted">{x.itemCode} · </span>}{x.description}</td><td>{label(BOQ_KINDS, x.kind)}</td>
                      <td className="num">{qty(x.quantity)} {x.unit}</td><td className="num">{money(x.unitCost)}</td>
                      <td className="num">{money(x.costTotal)}</td><td className="num">{money(x.priceTotal)}</td><td className="num">{progress}</td>
                    </tr>,
                  );
                  return out;
                })}
              </tbody>
            </table>
          </div>
        </>
      )}
    </>
  );
}
