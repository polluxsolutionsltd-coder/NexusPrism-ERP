import { Tabs } from '../../components/ui';
import { useSession } from '../../session';
import { AgingReport } from '../../components/AgingReport';
import { Bills } from './Bills';
import { Orders } from './Orders';
import { Payments } from './Payments';
import { Suppliers } from './Suppliers';

const TABS: [string, string][] = [
  ['bills', 'Bills'],
  ['orders', 'Purchase orders'],
  ['payments', 'Payments'],
  ['suppliers', 'Suppliers'],
  ['ageing', 'Payables ageing'],
];

export function PurchasingPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'bills';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/purchasing/${k}`)} />
      {active === 'bills' && <Bills />}
      {active === 'orders' && <Orders />}
      {active === 'payments' && <Payments />}
      {active === 'suppliers' && <Suppliers />}
      {active === 'ageing' && <AgingReport path="/api/v1/purchasing/reports/ap-aging" title="Payables ageing" party="Supplier" />}
    </>
  );
}
