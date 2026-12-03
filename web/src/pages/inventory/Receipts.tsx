import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { money, today } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import type { OrderHeader } from '../purchasing/types';
import type { Supplier } from '../purchasing/types';
import { MovesTable } from './Movements';
import { parseReels, parseSerials, qty, type Item, type MoveRow, type OrderLine, type ReceiptHeader, type Warehouse } from './types';

interface ReceiptLine { lineNo: number; itemCode: string; itemName: string; unit: string; quantity: number; unitCost: number; value: number }

export function Receipts() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const list = useLoad(() => api.get<ReceiptHeader[]>(`/api/v1/inventory/receipts?entityId=${entity!.id}`), [entity!.id]);
  const [creating, setCreating] = useState<string | null>(route[2] === 'new' ? (route[3] ?? '') : null);
  const [openId, setOpenId] = useState<string | null>(null);

  useEffect(() => {
    if (route[2] === 'new') setCreating(route[3] ?? '');
  }, [route]);

  return (
    <>
      <PageHeader title={`Goods received · ${entity!.name}`}>
        {can('inventory.manage') && creating === null && <button onClick={() => setCreating('')}>Receive goods</button>}
      </PageHeader>
      {creating !== null && (
        <ReceiveForm initialPo={creating} onClose={() => { setCreating(null); window.location.hash = '#/inventory/receipts'; }}
          onSaved={(id) => { setCreating(null); window.location.hash = '#/inventory/receipts'; list.reload(); setOpenId(id); }} />
      )}
      {openId && <ReceiptDetail id={openId} onClose={() => setOpenId(null)} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>Nothing received yet.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Supplier</th><th>Purchase order</th><th>Delivery note</th><th>Warehouse</th><th className="num">Value</th></tr></thead>
          <tbody>
            {list.data.map((r) => (
              <tr key={r.id} onClick={() => setOpenId(r.id)}>
                <td>{r.number}</td><td>{r.receiptDate}</td><td>{r.supplierName}</td><td>{r.purchaseOrderNumber ?? ''}</td>
                <td>{r.deliveryNote ?? ''}</td><td>{r.warehouseCode}</td><td className="num">{money(r.totalValue)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function ReceiptDetail({ id, onClose }: { id: string; onClose: () => void }) {
  const { api } = useSession();
  const r = useLoad(() => api.get<{ header: ReceiptHeader; lines: ReceiptLine[]; moves: MoveRow[] }>(`/api/v1/inventory/receipts/${id}`), [id]);
  if (!r.data) return <ErrorText error={r.error} />;
  const h = r.data.header;
  return (
    <Panel title={`Goods received ${h.number}`} onClose={onClose}>
      <div className="detail-grid">
        <div><span>Supplier</span>{h.supplierName}</div>
        <div><span>Date</span>{h.receiptDate}</div>
        {h.purchaseOrderNumber && <div><span>Purchase order</span>{h.purchaseOrderNumber}</div>}
        {h.deliveryNote && <div><span>Delivery note</span>{h.deliveryNote}</div>}
        <div><span>Warehouse</span>{h.warehouseCode}</div>
        <div><span>Value</span><strong>{money(h.totalValue)}</strong></div>
      </div>
      <table>
        <thead><tr><th>Item</th><th>Description</th><th className="num">Quantity</th><th className="num">Unit cost</th><th className="num">Value</th></tr></thead>
        <tbody>
          {r.data.lines.map((l) => (
            <tr key={l.lineNo}><td>{l.itemCode}</td><td>{l.itemName}</td><td className="num">{qty(l.quantity)} {l.unit}</td><td className="num">{money(l.unitCost)}</td><td className="num">{money(l.value)}</td></tr>
          ))}
        </tbody>
      </table>
      {r.data.moves.some((m) => m.serial || m.reelNumber) && <MovesTable moves={r.data.moves} showDocument={false} />}
      {h.notes && <p className="inline-note">{h.notes}</p>}
    </Panel>
  );
}

interface Draft { key: number; poLineId: number | null; itemId: string; quantity: string; unitCost: string; serials: string; reels: string }

function ReceiveForm({ initialPo, onClose, onSaved }: { initialPo: string; onClose: () => void; onSaved: (id: string) => void }) {
  const { api, entity } = useSession();
  const [poId, setPoId] = useState(initialPo);
  const [supplierId, setSupplierId] = useState('');
  const [warehouseId, setWarehouseId] = useState('');
  const [date, setDate] = useState(today());
  const [deliveryNote, setDeliveryNote] = useState('');
  const [lines, setLines] = useState<Draft[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const orders = useLoad(() => api.get<OrderHeader[]>(`/api/v1/purchasing/orders?entityId=${entity!.id}`), [entity!.id]);
  const warehouses = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const items = useLoad(() => api.get<Item[]>('/api/v1/inventory/items'), []);
  const suppliers = useLoad(() => (poId ? undefined : api.get<{ supplier: Supplier }[]>(`/api/v1/purchasing/suppliers?entityId=${entity!.id}`)), [poId]);
  const orderLines = useLoad(() => (poId ? api.get<OrderLine[]>(`/api/v1/inventory/orders/${poId}/lines`) : undefined), [poId]);

  const stockItems = (items.data ?? []).filter((i) => i.kind === 'STOCK' && i.isActive);
  const itemOf = (id: string) => stockItems.find((i) => i.id === id);
  const openWarehouses = (warehouses.data ?? []).filter((w) => w.isActive);

  useEffect(() => {
    if (!warehouseId && openWarehouses.length) setWarehouseId(openWarehouses[0].id);
  }, [openWarehouses.length]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    if (!poId) {
      setLines([{ key: 1, poLineId: null, itemId: '', quantity: '', unitCost: '', serials: '', reels: '' }]);
    } else if (orderLines.data) {
      setLines(orderLines.data
        .filter((l) => Number(l.ordered) > Number(l.received))
        .map((l, n) => ({
          key: n + 1, poLineId: l.id, itemId: l.itemId ?? '', quantity: String(Number(l.ordered) - Number(l.received)),
          unitCost: String(l.unitCost), serials: '', reels: '',
        })));
    }
  }, [poId, orderLines.data]);

  const set = (key: number, patch: Partial<Draft>) => setLines(lines.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const chosen = lines.filter((l) => Number(l.quantity.replace(/,/g, '')) > 0);
    if (!chosen.length) return setError('Enter a quantity on at least one line');
    setBusy(true);
    try {
      const res = await api.post<{ header: { id: string } }>('/api/v1/inventory/receipts', {
        entityId: entity!.id, purchaseOrderId: poId || null, supplierId: poId ? null : supplierId || null, warehouseId,
        receiptDate: date, deliveryNote: deliveryNote || null,
        lines: chosen.map((l) => {
          const item = itemOf(l.itemId);
          return {
            purchaseOrderLineId: l.poLineId, itemId: l.itemId || null, quantity: l.quantity, unitCost: poId ? null : l.unitCost,
            serials: item?.tracking === 'SERIAL' ? parseSerials(l.serials) : null,
            reels: item?.tracking === 'REEL' ? parseReels(l.reels) : null,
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

  const receivable = (orders.data ?? []).filter((o) => o.status === 'APPROVED' || o.status === 'CLOSED' || o.id === poId);
  const poLine = (id: number | null) => orderLines.data?.find((l) => l.id === id);

  return (
    <Panel title="Receive goods" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Purchase order
          <select value={poId} onChange={(e) => setPoId(e.target.value)}>
            <option value="">No order: enter the supplier and costs</option>
            {receivable.map((o) => <option key={o.id} value={o.id}>{o.number} · {o.supplierName}</option>)}
          </select>
        </label>
        {!poId && (
          <label className="wide">Supplier
            <select value={supplierId} onChange={(e) => setSupplierId(e.target.value)} required>
              <option value="">Choose supplier…</option>
              {(suppliers.data ?? []).map(({ supplier: s }) => <option key={s.id} value={s.id}>{s.name}</option>)}
            </select>
          </label>
        )}
        <label>Into warehouse
          <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} required>
            <option value="">Choose…</option>
            {openWarehouses.map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
          </select>
        </label>
        <label>Date<input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></label>
        <label>Delivery note no.<input value={deliveryNote} onChange={(e) => setDeliveryNote(e.target.value)} /></label>

        <div className="full">
          {poId && orderLines.data && lines.length === 0 && <p className="inline-note">Everything on this order has been received.</p>}
          <table className="lines">
            <thead><tr><th>Item</th><th>{poId ? 'Order line' : 'Description'}</th><th className="num">Quantity</th><th className="num">Unit cost ({entity!.baseCurrency})</th><th>Serials or reels</th>{!poId && <th />}</tr></thead>
            <tbody>
              {lines.map((l) => {
                const item = itemOf(l.itemId);
                const ol = poLine(l.poLineId);
                return (
                  <tr key={l.key}>
                    <td>
                      <select value={l.itemId} onChange={(e) => set(l.key, { itemId: e.target.value })} required={!poId || Number(l.quantity) > 0}>
                        <option value="">Choose item…</option>
                        {stockItems.map((i) => <option key={i.id} value={i.id}>{i.code} · {i.name}</option>)}
                      </select>
                    </td>
                    <td>{ol ? `${ol.lineNo}. ${ol.description} (${qty(Number(ol.ordered) - Number(ol.received))} to come)` : item?.name ?? ''}</td>
                    <td className="num"><AmountInput value={l.quantity} onChange={(e) => set(l.key, { quantity: e.target.value })} /> {item?.unit}</td>
                    <td className="num">{poId ? money(l.unitCost) : <AmountInput value={l.unitCost} onChange={(e) => set(l.key, { unitCost: e.target.value })} required />}</td>
                    <td>
                      {item?.tracking === 'SERIAL' && (
                        <textarea rows={2} value={l.serials} onChange={(e) => set(l.key, { serials: e.target.value })}
                          placeholder="One per line: serial, MAC, IMEI" />
                      )}
                      {item?.tracking === 'REEL' && (
                        <textarea rows={2} value={l.reels} onChange={(e) => set(l.key, { reels: e.target.value })}
                          placeholder={`One reel per line: number and length, e.g. R-001 ${item.reelLength ?? 305}`} />
                      )}
                    </td>
                    {!poId && <td><button type="button" className="link" onClick={() => setLines(lines.filter((x) => x.key !== l.key))}>Remove</button></td>}
                  </tr>
                );
              })}
            </tbody>
          </table>
          {!poId && (
            <button type="button" className="secondary" onClick={() => setLines([...lines, { key: Date.now(), poLineId: null, itemId: '', quantity: '', unitCost: '', serials: '', reels: '' }])}>Add line</button>
          )}
        </div>
        <p className="inline-note full">
          Receiving debits inventory and credits "goods received not invoiced"{poId ? ' at the order price' : ''}. The supplier's bill clears it.
        </p>
        <ErrorText error={error ?? orderLines.error} />
        <div className="form-actions"><button type="submit" disabled={busy}>{busy ? 'Saving…' : 'Receive into stock'}</button></div>
      </form>
    </Panel>
  );
}
