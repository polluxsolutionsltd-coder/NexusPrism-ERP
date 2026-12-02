import { Tabs } from '../../components/ui';
import { useSession } from '../../session';
import { Customers } from './Customers';
import { Quotations } from './Quotations';
import { Invoices } from './Invoices';
import { Receipts } from './Receipts';
import { AgingReport } from '../../components/AgingReport';
import { EtimsPage } from '../etims/EtimsPage';

const TABS: [string, string][] = [
  ['invoices', 'Invoices'],
  ['quotations', 'Quotations'],
  ['receipts', 'Receipts'],
  ['customers', 'Customers'],
  ['ageing', 'Receivables ageing'],
  ['etims', 'KRA eTIMS'],
];

export function SalesPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'invoices';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/sales/${k}`)} />
      {active === 'invoices' && <Invoices />}
      {active === 'quotations' && <Quotations />}
      {active === 'receipts' && <Receipts />}
      {active === 'customers' && <Customers />}
      {active === 'etims' && <EtimsPage />}
      {active === 'ageing' && <AgingReport path="/api/v1/sales/reports/ar-aging" title="Receivables ageing" party="Customer" />}
    </>
  );
}
