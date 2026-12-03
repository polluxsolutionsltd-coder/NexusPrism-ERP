import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { qs } from '../../api';
import { Empty, ErrorText, Loading } from '../../components/ui';
import { KIND_LABELS, qty, type MoveRow } from './types';

/** The stock movement history for an item, warehouse, project or serial. */
export function Movements({ query, title }: { query: Record<string, string>; title: string }) {
  const { api, entity } = useSession();
  const key = JSON.stringify(query);
  const moves = useLoad(() => api.get<MoveRow[]>(`/api/v1/inventory/moves${qs({ entityId: entity!.id, ...query })}`), [entity!.id, key]);
  return (
    <>
      <h3 className="group-title">{title}</h3>
      <ErrorText error={moves.error} />
      {!moves.data ? <Loading /> : moves.data.length === 0 ? <Empty>No movements.</Empty> : <MovesTable moves={moves.data} />}
    </>
  );
}

export function MovesTable({ moves, showDocument = true }: { moves: MoveRow[]; showDocument?: boolean }) {
  return (
    <table>
      <thead><tr><th>Date</th><th>Movement</th>{showDocument && <th>Document</th>}<th>Item</th><th>Warehouse</th><th>Serial / reel</th><th>Project</th><th className="num">Quantity</th><th className="num">Value</th></tr></thead>
      <tbody>
        {moves.map((m) => (
          <tr key={m.id}>
            <td>{m.moveDate}</td>
            <td>{KIND_LABELS[m.kind] ?? m.kind}</td>
            {showDocument && <td>{m.documentNumber}</td>}
            <td>{m.itemCode}</td>
            <td>{m.warehouseCode}</td>
            <td>{m.serial ?? m.reelNumber ?? ''}</td>
            <td>{m.projectNumber ?? ''}</td>
            <td className="num">{Number(m.quantity) > 0 ? '+' : ''}{qty(m.quantity)} {m.unit}</td>
            <td className="num">{money(m.value)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
