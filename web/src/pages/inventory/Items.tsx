import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { AmountInput } from '../../components/AmountInput';
import { BusinessLineSelect } from '../../components/pickers';
import { useTaxCodes } from '../../components/LineEditor';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import type { BusinessLine } from '../accounting/types';
import { qty, type Item } from './types';

const blank = {
  code: '', name: '', description: '', kind: 'STOCK', tracking: 'NONE', unit: 'pcs', category: '', taxCode: 'B',
  salePrice: '', reelLength: '', reorderLevel: '', businessLineId: '', isActive: true,
};

const TRACKING: [string, string][] = [
  ['NONE', 'By quantity'],
  ['SERIAL', 'One by one, by serial, MAC or IMEI'],
  ['REEL', 'Per cable reel, by length left'],
];

export function Items() {
  const taxCodes = useTaxCodes();
  const { api, entity, can } = useSession();
  const list = useLoad(() => api.get<Item[]>(`/api/v1/inventory/items?entityId=${entity!.id}`), [entity!.id]);
  const lines = useLoad(() => api.get<BusinessLine[]>('/api/v1/accounting/business-lines'), []);
  const [editing, setEditing] = useState<Item | 'new' | null>(null);
  const [form, setForm] = useState(blank);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState('');

  function open(i: Item | 'new') {
    setEditing(i);
    setError(null);
    setForm(i === 'new' ? blank : {
      code: i.code, name: i.name, description: i.description ?? '', kind: i.kind, tracking: i.tracking, unit: i.unit,
      category: i.category ?? '', taxCode: i.taxCode, salePrice: i.salePrice == null ? '' : String(i.salePrice),
      reelLength: i.reelLength == null ? '' : String(i.reelLength), reorderLevel: i.reorderLevel == null ? '' : String(i.reorderLevel),
      businessLineId: i.businessLineId ?? '', isActive: i.isActive,
    });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      ...form,
      salePrice: form.salePrice || null, reelLength: form.reelLength || null, reorderLevel: form.reorderLevel || null,
      businessLineId: form.businessLineId || null, unit: form.unit || null,
    };
    try {
      if (editing === 'new') await api.post('/api/v1/inventory/items', body);
      else await api.put(`/api/v1/inventory/items/${(editing as Item).id}`, body);
      setEditing(null);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const shown = (list.data ?? []).filter((i) => !filter || `${i.code} ${i.name} ${i.category ?? ''}`.toLowerCase().includes(filter.toLowerCase()));

  return (
    <>
      <PageHeader title="Items">
        <input placeholder="Search items" value={filter} onChange={(e) => setFilter(e.target.value)} />
        {can('inventory.manage') && !editing && <button onClick={() => open('new')}>Add item</button>}
      </PageHeader>
      <p className="inline-note">
        Items are shared by every company in the group. An item code typed on a purchase order line links that line to the item,
        so it can be received into stock and its bill clears "goods received not invoiced".
      </p>
      {editing && (
        <Panel title={editing === 'new' ? 'New item' : `Edit ${form.code}`} onClose={() => setEditing(null)}>
          <form onSubmit={submit} className="grid-form">
            <label>Code<input value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} required /></label>
            <label className="wide">Name<input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required /></label>
            <label>Kind
              <select value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value, tracking: e.target.value === 'SERVICE' ? 'NONE' : form.tracking })}>
                <option value="STOCK">Stock item</option>
                <option value="SERVICE">Service (not held in stock)</option>
              </select>
            </label>
            {form.kind === 'STOCK' && (
              <label className="wide">Tracked
                <select value={form.tracking} onChange={(e) => setForm({ ...form, tracking: e.target.value, unit: e.target.value === 'REEL' ? 'm' : form.unit })}>
                  {TRACKING.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
                </select>
              </label>
            )}
            <label>Unit<input value={form.unit} onChange={(e) => setForm({ ...form, unit: e.target.value })} placeholder="pcs, m, box" /></label>
            <label>Category<input value={form.category} onChange={(e) => setForm({ ...form, category: e.target.value })} placeholder="Cabling, Active, Power…" /></label>
            <label>VAT
              <select value={form.taxCode} onChange={(e) => setForm({ ...form, taxCode: e.target.value })}>
                {taxCodes.map(([c, l]) => <option key={c} value={c}>{l}</option>)}
              </select>
            </label>
            <label>Selling price<AmountInput value={form.salePrice} onChange={(e) => setForm({ ...form, salePrice: e.target.value })} /></label>
            {form.tracking === 'REEL' && <label>Full reel length<AmountInput value={form.reelLength} onChange={(e) => setForm({ ...form, reelLength: e.target.value })} placeholder="305" /></label>}
            {form.kind === 'STOCK' && <label>Reorder at<AmountInput value={form.reorderLevel} onChange={(e) => setForm({ ...form, reorderLevel: e.target.value })} /></label>}
            <label>Business line<BusinessLineSelect lines={lines.data ?? []} value={form.businessLineId} onChange={(id) => setForm({ ...form, businessLineId: id })} /></label>
            <label className="full">Description<input value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} /></label>
            {editing !== 'new' && <label className="check"><input type="checkbox" checked={form.isActive} onChange={(e) => setForm({ ...form, isActive: e.target.checked })} />Active</label>}
            <ErrorText error={error} />
            <div className="form-actions"><button type="submit">Save item</button></div>
          </form>
        </Panel>
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="items" /> : shown.length === 0 ? <Empty>No items yet.</Empty> : (
        <table className={can('inventory.manage') ? 'clickable' : ''}>
          <thead><tr><th>Code</th><th>Name</th><th>Category</th><th>Tracked</th><th className="num">Selling price</th><th className="num">On hand</th><th className="num">Value</th><th>Status</th></tr></thead>
          <tbody>
            {shown.map((i) => (
              <tr key={i.id} onClick={() => can('inventory.manage') && open(i)}>
                <td>{i.code}</td>
                <td>{i.name}</td>
                <td>{i.category ?? ''}</td>
                <td>{i.kind === 'SERVICE' ? 'Service' : i.tracking === 'SERIAL' ? 'Serials' : i.tracking === 'REEL' ? 'Reels' : 'Quantity'}</td>
                <td className="num">{i.salePrice == null ? '' : money(i.salePrice)}</td>
                <td className="num">{i.kind === 'STOCK' ? `${qty(i.onHand)} ${i.unit}` : ''}</td>
                <td className="num">{Number(i.value) ? money(i.value) : ''}</td>
                <td><StatusTag status={i.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
