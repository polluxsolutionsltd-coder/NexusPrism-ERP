import { Tabs } from '../../components/ui';
import { ChartOfAccounts } from './ChartOfAccounts';
import { Journals } from './Journals';
import { Reports } from './Reports';
import { AccountingSettings } from './AccountingSettings';
import { Revenue } from './Revenue';
import { Consolidation } from './Consolidation';
import { useSession } from '../../session';

const TABS: [string, string][] = [
  ['journals', 'Journals'],
  ['reports', 'Reports'],
  ['revenue', 'Revenue (IFRS 15)'],
  ['consolidation', 'Group consolidation'],
  ['chart', 'Chart of accounts'],
  ['settings', 'Settings'],
];

export function AccountingPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'journals';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/accounting/${k}`)} />
      {active === 'journals' && <Journals />}
      {active === 'reports' && <Reports />}
      {active === 'revenue' && <Revenue />}
      {active === 'consolidation' && <Consolidation />}
      {active === 'chart' && <ChartOfAccounts />}
      {active === 'settings' && <AccountingSettings />}
    </>
  );
}
