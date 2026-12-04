import { Tabs } from '../../components/ui';
import { useSession } from '../../session';
import { Contracts } from './Contracts';
import { Assets } from './Assets';
import { Tickets } from './Tickets';
import { Maintenance } from './Maintenance';
import { Returns } from './Returns';
import { Devices } from './Devices';

const TABS: [string, string][] = [
  ['tickets', 'Helpdesk'],
  ['contracts', 'Service contracts'],
  ['maintenance', 'Maintenance and calibration'],
  ['returns', 'Returns (RMA)'],
  ['assets', 'Installed base'],
  ['devices', 'Device health'],
];

export function ServicePage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'tickets';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/service/${k}`)} />
      {active === 'tickets' && <Tickets />}
      {active === 'contracts' && <Contracts />}
      {active === 'maintenance' && <Maintenance />}
      {active === 'returns' && <Returns />}
      {active === 'assets' && <Assets />}
      {active === 'devices' && <Devices />}
    </>
  );
}
