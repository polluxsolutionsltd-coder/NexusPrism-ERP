import { Tabs } from '../../components/ui';
import { useSession } from '../../session';
import { Stock } from './Stock';
import { Items } from './Items';
import { Warehouses } from './Warehouses';
import { Receipts } from './Receipts';
import { StockDocuments } from './StockDocuments';
import { Serials, Reels } from './Tracking';
import { ReceivedNotBilled } from './ReceivedNotBilled';

const TABS: [string, string][] = [
  ['stock', 'Stock on hand'],
  ['receipts', 'Goods received'],
  ['movements', 'Issues and transfers'],
  ['serials', 'Serial numbers'],
  ['reels', 'Cable reels'],
  ['items', 'Items'],
  ['warehouses', 'Warehouses and vans'],
  ['not-billed', 'Received not billed'],
];

export function InventoryPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'stock';
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/inventory/${k}`)} />
      {active === 'stock' && <Stock />}
      {active === 'receipts' && <Receipts />}
      {active === 'movements' && <StockDocuments />}
      {active === 'serials' && <Serials />}
      {active === 'reels' && <Reels />}
      {active === 'items' && <Items />}
      {active === 'warehouses' && <Warehouses />}
      {active === 'not-billed' && <ReceivedNotBilled />}
    </>
  );
}
