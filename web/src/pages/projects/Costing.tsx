import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading } from '../../components/ui';
import { qty } from '../inventory/types';
import { BOQ_KINDS, type Costing as CostingData } from './deliveryTypes';
import { label } from './types';

/** BOQ budget against actual cost, and where the cost came from. */
export function Costing({ projectId }: { projectId: string }) {
  const { api, entity } = useSession();
  const c = useLoad(() => api.get<CostingData>(`/api/v1/projects/${projectId}/costing`), [projectId]);
  if (c.error) return <ErrorText error={c.error} />;
  if (!c.data) return <Loading />;
  const { budget, actuals: a, materials, labour } = c.data;
  const budgetOf = (k: string) => budget.find((b) => b.kind === k);
  const budgetCost = budget.reduce((s, b) => s + Number(b.cost), 0);
  const budgetPrice = budget.reduce((s, b) => s + Number(b.price), 0);
  const other = ['SUBCONTRACT', 'EQUIPMENT', 'OTHER'].reduce((s, k) => s + Number(budgetOf(k)?.cost ?? 0), 0);
  const rows: [string, number | null, number, string?][] = [
    ['Materials from stock', budgetOf('MATERIAL') ? Number(budgetOf('MATERIAL')!.cost) : null, Number(a.materials), 'Issued less returned, at average cost'],
    ['Labour', budgetOf('LABOUR') ? Number(budgetOf('LABOUR')!.cost) : null, Number(a.labour), `${qty(a.labourHours)} approved hours`],
    ['Purchases and subcontracts', other || null, Number(a.purchases), 'Posted supplier bills, leaving out stock items'],
  ];
  const cur = entity!.baseCurrency;

  return (
    <>
      <div className="stat-row">
        <div><span>Budget cost (BOQ)</span><strong>{budget.length ? money(budgetCost) : 'No BOQ'}</strong></div>
        <div><span>Actual cost</span><strong>{money(a.total)}</strong></div>
        {budget.length > 0 && <div><span>Budget left</span><strong className={budgetCost - Number(a.total) < 0 ? 'negative' : ''}>{money(budgetCost - Number(a.total))}</strong></div>}
        <div><span>Invoiced</span><strong>{money(a.invoiced)}</strong></div>
        <div><span>Gross margin so far</span><strong className={Number(a.invoiced) - Number(a.total) < 0 ? 'negative' : ''}>{money(Number(a.invoiced) - Number(a.total))}</strong></div>
        {budgetPrice > 0 && <div><span>Still to invoice (BOQ price)</span><strong>{money(budgetPrice - Number(a.invoiced))}</strong></div>}
        {Number(a.pendingHours) > 0 && <div><span>Hours awaiting approval</span><strong>{qty(a.pendingHours)} h · {money(a.pendingLabour)}</strong></div>}
      </div>
      <h3>Budget against actual ({cur}, before VAT)</h3>
      <table>
        <thead><tr><th>Cost</th><th className="num">Budget</th><th className="num">Actual</th><th className="num">Left</th><th className="num">Used</th><th>From</th></tr></thead>
        <tbody>
          {rows.map(([name, b, act, note]) => (
            <tr key={name}>
              <td>{name}</td><td className="num">{b === null ? '' : money(b)}</td><td className="num">{money(act)}</td>
              <td className={`num${b !== null && b - act < 0 ? ' negative' : ''}`}>{b === null ? '' : money(b - act)}</td>
              <td className="num">{b ? `${Math.round((act / b) * 100)}%` : ''}</td><td className="muted">{note}</td>
            </tr>
          ))}
        </tbody>
        <tfoot><tr><th>Total</th><th className="num">{money(budgetCost)}</th><th className="num">{money(a.total)}</th><th className="num">{money(budgetCost - Number(a.total))}</th><th className="num">{budgetCost ? `${Math.round((Number(a.total) / budgetCost) * 100)}%` : ''}</th><th /></tr></tfoot>
      </table>
      {budget.length > 0 && (
        <p className="inline-note">BOQ budget by kind: {budget.map((b) => `${label(BOQ_KINDS, b.kind)} ${money(b.cost)}`).join(' · ')}.</p>
      )}

      <h3>Materials</h3>
      {materials.length === 0 ? <Empty>No materials budgeted or issued.</Empty> : (
        <table>
          <thead><tr><th>Item</th><th className="num">BOQ quantity</th><th className="num">Issued</th><th className="num">Returned</th><th className="num">Net used</th><th className="num">BOQ cost</th><th className="num">Actual cost</th></tr></thead>
          <tbody>
            {materials.map((m) => {
              const net = Number(m.issued) - Number(m.returned);
              return (
                <tr key={m.itemId}>
                  <td>{m.itemCode} · {m.itemName}</td><td className="num">{m.budgetQuantity == null ? '' : `${qty(m.budgetQuantity)} ${m.unit}`}</td>
                  <td className="num">{qty(m.issued)}</td><td className="num">{qty(m.returned)}</td>
                  <td className={`num${m.budgetQuantity != null && net > Number(m.budgetQuantity) ? ' negative' : ''}`}>{qty(net)} {m.unit}</td>
                  <td className="num">{money(m.budgetCost)}</td><td className="num">{money(m.value)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}

      <h3>Labour (approved hours)</h3>
      {labour.length === 0 ? <Empty>No approved hours yet.</Empty> : (
        <table>
          <thead><tr><th>Person</th><th className="num">Hours</th><th className="num">Billable hours</th><th className="num">Cost</th><th className="num">At charge rates</th></tr></thead>
          <tbody>
            {labour.map((l) => (
              <tr key={l.staffId}><td>{l.staffName}</td><td className="num">{qty(l.hours)}</td><td className="num">{qty(l.billableHours)}</td><td className="num">{money(l.cost)}</td><td className="num">{money(l.chargeValue)}</td></tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
