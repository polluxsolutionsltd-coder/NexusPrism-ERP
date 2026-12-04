import { Tabs } from '../../components/ui';
import { useRoute } from '../../hooks';
import { useSession } from '../../session';
import { Products } from './Products';
import { Changes } from './Changes';
import { Firmware } from './Firmware';

const TABS: [string, string][] = [['products', 'Products and BOMs'], ['changes', 'Change orders'], ['firmware', 'Firmware releases']];

/** Product engineering: bills of materials, change orders and firmware. */
export function EngineeringPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const [route] = useRoute();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'products';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/engineering/${k}`)} />
      {active === 'products' && <Products key={`${route[2] ?? ''}`} id={route[2]} revisionId={route[3]} />}
      {active === 'changes' && <Changes id={route[2]} />}
      {active === 'firmware' && <Firmware id={route[2]} />}
    </>
  );
}
