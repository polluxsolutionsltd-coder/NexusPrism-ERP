import { Tabs } from '../../components/ui';
import { useSession } from '../../session';
import { Contracts } from './Contracts';
import { Assets } from './Assets';

const TABS: [string, string][] = [
  ['contracts', 'Service contracts'],
  ['assets', 'Installed base'],
];

export function ServicePage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'contracts';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/service/${k}`)} />
      {active === 'contracts' && <Contracts />}
      {active === 'assets' && <Assets />}
    </>
  );
}
