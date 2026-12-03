import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader } from '../../components/ui';

interface GrniRow { supplierId: string; supplierName: string; purchaseOrderId: string | null; purchaseOrderNumber: string | null; received: number; billed: number; balance: number }

export function ReceivedNotBilled() {
  const { api, entity } = useSession();
  const list = useLoad(() => api.get<GrniRow[]>(`/api/v1/inventory/reports/received-not-billed?entityId=${entity!.id}`), [entity!.id]);
  const total = (list.data ?? []).reduce((s, r) => s + Number(r.balance), 0);
  return (
    <>
      <PageHeader title={`Received not billed · ${entity!.name}`} />
      <p className="inline-note">
        Stock received but not yet billed by the supplier, at the order price. A small balance on a billed order is a price difference between the order and the bill.
      </p>
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>Every receipt has been billed.</Empty> : (
        <table>
          <thead><tr><th>Supplier</th><th>Purchase order</th><th className="num">Received</th><th className="num">Billed</th><th className="num">Awaiting bill</th></tr></thead>
          <tbody>
            {list.data.map((r) => (
              <tr key={`${r.supplierId}-${r.purchaseOrderId}`}>
                <td>{r.supplierName}</td><td>{r.purchaseOrderNumber ?? 'No order'}</td>
                <td className="num">{money(r.received)}</td><td className="num">{money(r.billed)}</td><td className="num">{money(r.balance)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot><tr><th colSpan={4}>Total ({entity!.baseCurrency})</th><th className="num">{money(total)}</th></tr></tfoot>
        </table>
      )}
    </>
  );
}
