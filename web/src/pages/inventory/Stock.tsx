import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { qs } from '../../api';
import { Empty, ErrorText, Loading, PageHeader } from '../../components/ui';
import { qty, type MoveRow, type StockRow, type Warehouse } from './types';
import { Movements } from './Movements';

export function Stock() {
  const { api, entity } = useSession();
  const [warehouseId, setWarehouseId] = useState('');
  const [itemId, setItemId] = useState<string | null>(null);
  const warehouses = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const rows = useLoad(
    () => api.get<StockRow[]>(`/api/v1/inventory/stock${qs({ entityId: entity!.id, warehouseId })}`),
    [entity!.id, warehouseId],
  );
  const total = (rows.data ?? []).reduce((s, r) => s + Number(r.value), 0);
  const low = (r: StockRow) => r.reorderLevel != null && Number(r.quantity) <= Number(r.reorderLevel);

  return (
    <>
      <PageHeader title={`Stock on hand · ${entity!.name} (${entity!.baseCurrency})`}>
        <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} aria-label="Warehouse">
          <option value="">All warehouses</option>
          {(warehouses.data ?? []).map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
        </select>
      </PageHeader>
      <p className="inline-note">Valued at moving average cost per warehouse. Click a row to see its movements.</p>
      <ErrorText error={rows.error} />
      {!rows.data ? <Loading what="stock" /> : rows.data.length === 0 ? <Empty>No stock held yet. Receive goods against a purchase order, or enter opening stock as an adjustment.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Item</th><th>Description</th><th>Warehouse</th><th className="num">Quantity</th><th className="num">Average cost</th><th className="num">Value</th></tr></thead>
          <tbody>
            {rows.data.map((r) => (
              <tr key={`${r.itemId}-${r.warehouseId}`} onClick={() => setItemId(itemId === r.itemId ? null : r.itemId)}>
                <td>{r.itemCode}{r.tracking !== 'NONE' && <span className="tag tone-neutral">{r.tracking === 'SERIAL' ? 'serials' : 'reels'}</span>}</td>
                <td>{r.itemName}</td>
                <td>{r.warehouseCode}</td>
                <td className="num">{qty(r.quantity)} {r.unit}{low(r) && <span className="tag tone-warn">reorder</span>}</td>
                <td className="num">{money(r.averageCost)}</td>
                <td className="num">{money(r.value)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot><tr><td colSpan={5}><strong>Total</strong></td><td className="num"><strong>{money(total)}</strong></td></tr></tfoot>
        </table>
      )}
      {itemId && <Movements query={{ itemId }} title="Movements of this item" />}
    </>
  );
}

export type { MoveRow };
