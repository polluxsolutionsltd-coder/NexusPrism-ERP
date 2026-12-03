import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { qs } from '../../api';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { MovesTable } from './Movements';
import { qty, type MoveRow, type ReelView, type SerialView, type Warehouse } from './types';

export function Serials() {
  const { api, entity } = useSession();
  const [q, setQ] = useState('');
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('IN_STOCK');
  const list = useLoad(() => api.get<SerialView[]>(`/api/v1/inventory/serials${qs({ entityId: entity!.id, q: search, status })}`), [entity!.id, search, status]);
  const [open, setOpen] = useState<SerialView | null>(null);

  return (
    <>
      <PageHeader title={`Serial numbers · ${entity!.name}`}>
        <form onSubmit={(e) => { e.preventDefault(); setSearch(q.trim()); }} className="actions">
          <input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Serial, MAC or IMEI" aria-label="Search" />
          <button type="submit" className="secondary">Find</button>
        </form>
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
          <option value="">Any status</option>
          <option value="IN_STOCK">In stock</option>
          <option value="ISSUED">Issued</option>
          <option value="WRITTEN_OFF">Written off</option>
        </select>
      </PageHeader>
      {open && <SerialHistory serial={open} onClose={() => setOpen(null)} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No serial numbers match.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Serial</th><th>MAC</th><th>IMEI</th><th>Item</th><th>Status</th><th>Where</th><th>Received</th><th className="num">Cost</th></tr></thead>
            <tbody>
              {list.data.map((s) => (
                <tr key={s.id} onClick={() => setOpen(s)}>
                  <td>{s.serial}</td><td>{s.macAddress ?? ''}</td><td>{s.imei ?? ''}</td><td>{s.itemCode} · {s.itemName}</td>
                  <td><StatusTag status={s.status} /></td>
                  <td>{s.warehouseCode ?? (s.projectNumber ? `Project ${s.projectNumber}` : '')}</td>
                  <td>{s.receivedAt?.slice(0, 10)}</td><td className="num">{money(s.unitCost)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function SerialHistory({ serial, onClose }: { serial: SerialView; onClose: () => void }) {
  const { api, entity } = useSession();
  const moves = useLoad(() => api.get<MoveRow[]>(`/api/v1/inventory/moves${qs({ entityId: entity!.id, serialId: serial.id })}`), [serial.id]);
  return (
    <Panel title={`${serial.itemCode} serial ${serial.serial}`} onClose={onClose}>
      <ErrorText error={moves.error} />
      {moves.data ? <MovesTable moves={moves.data} /> : <Loading />}
    </Panel>
  );
}

export function Reels() {
  const { api, entity } = useSession();
  const [warehouseId, setWarehouseId] = useState('');
  const [includeEmpty, setIncludeEmpty] = useState(false);
  const warehouses = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const list = useLoad(
    () => api.get<ReelView[]>(`/api/v1/inventory/reels${qs({ entityId: entity!.id, warehouseId, includeEmpty: includeEmpty ? 'true' : undefined })}`),
    [entity!.id, warehouseId, includeEmpty],
  );
  const [open, setOpen] = useState<ReelView | null>(null);
  const moves = useLoad(() => (open ? api.get<MoveRow[]>(`/api/v1/inventory/moves${qs({ entityId: entity!.id, itemId: open.itemId })}`) : undefined), [open?.id]);

  return (
    <>
      <PageHeader title={`Cable reels · ${entity!.name}`}>
        <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} aria-label="Warehouse">
          <option value="">All warehouses</option>
          {(warehouses.data ?? []).map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
        </select>
        <label className="check"><input type="checkbox" checked={includeEmpty} onChange={(e) => setIncludeEmpty(e.target.checked)} />Show empty reels</label>
      </PageHeader>
      {open && (
        <Panel title={`Reel ${open.reelNumber} · ${open.itemCode}`} onClose={() => setOpen(null)}>
          <ErrorText error={moves.error} />
          {moves.data ? <MovesTable moves={moves.data.filter((m) => m.reelNumber === open.reelNumber)} /> : <Loading />}
        </Panel>
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No cable reels.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Reel</th><th>Item</th><th>Warehouse</th><th>Received</th><th className="num">Length</th><th className="num">Remaining</th><th className="num">Used</th></tr></thead>
          <tbody>
            {list.data.map((r) => {
              const used = Number(r.initialLength) - Number(r.remaining);
              return (
                <tr key={r.id} onClick={() => setOpen(r)}>
                  <td>{r.reelNumber}</td><td>{r.itemCode} · {r.itemName}</td><td>{r.warehouseCode}</td><td>{r.receivedAt?.slice(0, 10)}</td>
                  <td className="num">{qty(r.initialLength)}</td><td className="num">{qty(r.remaining)}</td>
                  <td className="num">{Number(r.initialLength) ? `${Math.round((used / Number(r.initialLength)) * 100)}%` : ''}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </>
  );
}
