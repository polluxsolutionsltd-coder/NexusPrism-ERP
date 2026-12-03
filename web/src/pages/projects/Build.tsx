import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, Panel } from '../../components/ui';
import { label } from './types';
import { ITEM_KINDS, ZONE_KINDS, type Build as BuildData, type Rack, type RackItem, type Zone } from './buildTypes';

const kw = (n: number | string | null | undefined) => `${Number(n ?? 0).toLocaleString(undefined, { maximumFractionDigits: 2 })} kW`;

/** Load against a capacity, as a bar that turns amber near the limit and red over it. */
function LoadBar({ load, capacity }: { load: number; capacity: number | null }) {
  if (!capacity) return <span>{kw(load)}</span>;
  const pct = (Number(load) / Number(capacity)) * 100;
  const tone = pct > 100 ? 'over' : pct > 80 ? 'near' : 'ok';
  return (
    <span className="load">
      <span className="load-bar"><span className={`load-fill ${tone}`} style={{ width: `${Math.min(pct, 100)}%` }} /></span>
      {kw(load)} of {kw(capacity)}
    </span>
  );
}

/** Zones and racks for a cabling or data centre build, with rack elevations and power load. */
export function Build({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const base = `/api/v1/projects/${projectId}/build`;
  const build = useLoad(() => api.get<BuildData>(base), [projectId]);
  const [zoneForm, setZoneForm] = useState<Zone | 'new' | null>(null);
  const [rackForm, setRackForm] = useState<Rack | 'new' | null>(null);
  const [rackId, setRackId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const manage = can('projects.manage');
  if (build.error) return <ErrorText error={build.error} />;
  if (!build.data) return <Loading />;
  const { zones, racks, links } = build.data;
  const rack = racks.find((r) => r.id === rackId) ?? null;

  async function remove(path: string, what: string) {
    if (!confirm(`Delete this ${what}?`)) return;
    setError(null);
    try {
      await api.del(`${base}/${path}`);
      build.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <div className="doc-toolbar">
        {manage && !zoneForm && <button className="secondary" onClick={() => setZoneForm('new')}>Add zone</button>}
        {manage && !rackForm && zones.length > 0 && <button onClick={() => setRackForm('new')}>Add rack</button>}
      </div>
      <ErrorText error={error} />
      {zoneForm && <ZoneForm base={base} zone={zoneForm === 'new' ? undefined : zoneForm} onClose={() => setZoneForm(null)} onSaved={() => { setZoneForm(null); build.reload(); }} />}
      {rackForm && <RackForm base={base} zones={zones} rack={rackForm === 'new' ? undefined : rackForm} onClose={() => setRackForm(null)} onSaved={() => { setRackForm(null); build.reload(); }} />}
      {links.total > 0 && (
        <div className="stat-row">
          <div><span>Links</span><strong>{links.total}</strong></div>
          <div><span>Planned</span><strong>{links.planned}</strong></div>
          <div><span>Installed, not tested</span><strong>{links.installed}</strong></div>
          <div><span>Passed</span><strong>{links.passed}</strong></div>
          <div><span>Failed</span><strong>{links.failed}</strong></div>
        </div>
      )}
      {zones.length === 0 ? <Empty>No zones yet. Add the rooms or areas of the build, such as a data hall or a comms room, then their racks.</Empty> : (
        <>
          <h4 className="group-title">Zones</h4>
          <div className="scroll-x">
            <table>
              <thead><tr><th>Code</th><th>Zone</th><th>Kind</th><th className="num">Racks</th><th>Power load</th><th>Cooling</th>{manage && <th />}</tr></thead>
              <tbody>
                {zones.map((z) => (
                  <tr key={z.id}>
                    <td>{z.code}</td><td>{z.name}{z.notes && <div className="inline-note">{z.notes}</div>}</td>
                    <td>{label(ZONE_KINDS, z.kind)}</td><td className="num">{z.racks}</td>
                    <td><LoadBar load={z.loadKw} capacity={z.powerCapacityKw} /></td>
                    <td><LoadBar load={z.loadKw} capacity={z.coolingCapacityKw} /></td>
                    {manage && <td className="nowrap"><button className="link" onClick={() => setZoneForm(z)}>Edit</button><button className="link" onClick={() => remove(`zones/${z.id}`, 'zone')}>Delete</button></td>}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="inline-note">Cooling compares the heat from the racks' load with the zone's cooling capacity.</p>
        </>
      )}
      {racks.length > 0 && (
        <>
          <h4 className="group-title">Racks</h4>
          <div className="scroll-x">
            <table className="clickable">
              <thead><tr><th>Rack</th><th>Zone</th><th className="num">Units used</th><th>Power</th><th className="num">Items</th></tr></thead>
              <tbody>
                {racks.map((r) => (
                  <tr key={r.id} onClick={() => setRackId(r.id)} className={r.id === rackId ? 'selected' : ''}>
                    <td>{r.code}</td><td>{r.zoneCode}</td><td className="num">{r.usedUnits} / {r.units}U</td>
                    <td><LoadBar load={r.loadKw} capacity={r.powerBudgetKw} /></td><td className="num">{r.items.length}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
      {rack && (
        <RackDetail base={base} rack={rack} manage={manage} onClose={() => setRackId(null)} onChanged={build.reload}
          onEdit={() => setRackForm(rack)} onDelete={() => remove(`racks/${rack.id}`, 'rack').then(() => setRackId(null))} />
      )}
    </>
  );
}

function ZoneForm({ base, zone, onClose, onSaved }: { base: string; zone?: Zone; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({
    code: zone?.code ?? '', name: zone?.name ?? '', kind: zone?.kind ?? 'COMMS_ROOM',
    powerCapacityKw: zone?.powerCapacityKw == null ? '' : String(zone.powerCapacityKw),
    coolingCapacityKw: zone?.coolingCapacityKw == null ? '' : String(zone.coolingCapacityKw), notes: zone?.notes ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, powerCapacityKw: f.powerCapacityKw || null, coolingCapacityKw: f.coolingCapacityKw || null, notes: f.notes || null };
    try {
      if (zone) await api.put(`${base}/zones/${zone.id}`, body);
      else await api.post(`${base}/zones`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={zone ? `Zone ${zone.code}` : 'New zone'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Code<input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} placeholder="e.g. DH1" required /></label>
        <label className="wide">Name<input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder="e.g. Data hall 1" required /></label>
        <label>Kind
          <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
            {ZONE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Power capacity (kW)<input type="number" step="0.01" min={0} value={f.powerCapacityKw} onChange={(e) => setF({ ...f, powerCapacityKw: e.target.value })} /></label>
        <label>Cooling capacity (kW)<input type="number" step="0.01" min={0} value={f.coolingCapacityKw} onChange={(e) => setF({ ...f, coolingCapacityKw: e.target.value })} /></label>
        <label className="full">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save zone</button></div>
      </form>
    </Panel>
  );
}

function RackForm({ base, zones, rack, onClose, onSaved }: { base: string; zones: Zone[]; rack?: Rack; onClose: () => void; onSaved: () => void }) {
  const { api } = useSession();
  const [f, setF] = useState({
    zoneId: rack?.zoneId ?? zones[0]?.id ?? '', code: rack?.code ?? '', units: String(rack?.units ?? 42),
    powerBudgetKw: rack?.powerBudgetKw == null ? '' : String(rack.powerBudgetKw), notes: rack?.notes ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, units: Number(f.units), powerBudgetKw: f.powerBudgetKw || null, notes: f.notes || null };
    try {
      if (rack) await api.put(`${base}/racks/${rack.id}`, body);
      else await api.post(`${base}/racks`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={rack ? `Rack ${rack.code}` : 'New rack'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Zone
          <select value={f.zoneId} onChange={(e) => setF({ ...f, zoneId: e.target.value })}>
            {zones.map((z) => <option key={z.id} value={z.id}>{z.code} · {z.name}</option>)}
          </select>
        </label>
        <label>Code<input value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} placeholder="e.g. R01" required /></label>
        <label>Height (U)<input type="number" min={1} max={60} value={f.units} onChange={(e) => setF({ ...f, units: e.target.value })} required /></label>
        <label>Power budget (kW)<input type="number" step="0.01" min={0} value={f.powerBudgetKw} onChange={(e) => setF({ ...f, powerBudgetKw: e.target.value })} /></label>
        <label className="full">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save rack</button></div>
      </form>
    </Panel>
  );
}

/** A rack's elevation, top U first, with the equipment in it. */
function RackDetail({ base, rack, manage, onClose, onChanged, onEdit, onDelete }: {
  base: string; rack: Rack; manage: boolean; onClose: () => void; onChanged: () => void; onEdit: () => void; onDelete: () => void;
}) {
  const { api } = useSession();
  const [editing, setEditing] = useState<RackItem | number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const top = new Map(rack.items.map((i) => [i.position + i.height - 1, i]));
  const covered = new Set(rack.items.flatMap((i) => Array.from({ length: i.height }, (_, k) => i.position + k)));
  const rows = [];
  for (let u = rack.units; u >= 1; u--) {
    const item = top.get(u);
    if (item) {
      rows.push(
        <div key={u} className={`ru item kind-${item.kind.toLowerCase()}`} style={{ height: `${item.height * 1.25}rem` }}
          onClick={() => manage && setEditing(item)} title={manage ? 'Edit' : undefined}>
          <span className="ru-n">{item.height > 1 ? `${item.position}–${item.position + item.height - 1}` : item.position}</span>
          <span className="ru-label">{item.label}</span>
          <span className="ru-meta">{label(ITEM_KINDS, item.kind)}{item.powerWatts ? ` · ${item.powerWatts} W` : ''}{item.ports ? ` · ${item.ports} ports` : ''}</span>
        </div>,
      );
    } else if (!covered.has(u)) {
      rows.push(
        <div key={u} className="ru empty" onClick={() => manage && setEditing(u)} title={manage ? `Add equipment at U${u}` : undefined}>
          <span className="ru-n">{u}</span>
        </div>,
      );
    }
  }
  async function removeItem(item: RackItem) {
    setError(null);
    try {
      await api.del(`${base}/racks/${rack.id}/items/${item.id}`);
      setEditing(null);
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={`Rack ${rack.code} · ${rack.zoneCode}`} onClose={onClose}>
      <div className="detail-grid">
        <div><span>Units used</span>{rack.usedUnits} of {rack.units}U</div>
        <div><span>Power</span><LoadBar load={rack.loadKw} capacity={rack.powerBudgetKw} /></div>
        {rack.notes && <div><span>Notes</span>{rack.notes}</div>}
      </div>
      <ErrorText error={error} />
      <div className="rack-layout">
        <div className="rack">{rows}</div>
        <div>
          {editing != null && manage && (
            <ItemForm base={base} rack={rack} item={typeof editing === 'number' ? undefined : editing}
              position={typeof editing === 'number' ? editing : undefined}
              onClose={() => setEditing(null)} onSaved={() => { setEditing(null); onChanged(); }}
              onDelete={typeof editing === 'number' ? undefined : () => removeItem(editing)} />
          )}
          {editing == null && manage && <p className="inline-note">Click an empty U to add equipment there, or a piece of equipment to change it.</p>}
        </div>
      </div>
      {manage && (
        <div className="form-actions">
          <button className="secondary" onClick={onDelete}>Delete rack</button>
          <button className="secondary" onClick={onEdit}>Edit rack</button>
        </div>
      )}
    </Panel>
  );
}

function ItemForm({ base, rack, item, position, onClose, onSaved, onDelete }: {
  base: string; rack: Rack; item?: RackItem; position?: number; onClose: () => void; onSaved: () => void; onDelete?: () => void;
}) {
  const { api } = useSession();
  const [f, setF] = useState({
    position: String(item?.position ?? position ?? 1), height: String(item?.height ?? 1), kind: item?.kind ?? 'PATCH_PANEL',
    label: item?.label ?? '', powerWatts: item?.powerWatts ? String(item.powerWatts) : '', ports: item?.ports == null ? '' : String(item.ports),
  });
  const [error, setError] = useState<string | null>(null);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = {
      position: Number(f.position), height: Number(f.height), kind: f.kind, label: f.label,
      powerWatts: f.powerWatts ? Number(f.powerWatts) : 0, ports: f.ports ? Number(f.ports) : null,
      itemId: item?.itemId ?? null, serialId: item?.serialId ?? null,
    };
    try {
      if (item) await api.put(`${base}/racks/${rack.id}/items/${item.id}`, body);
      else await api.post(`${base}/racks/${rack.id}/items`, body);
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <form onSubmit={submit} className="grid-form compact">
      <label>Bottom U<input type="number" min={1} max={rack.units} value={f.position} onChange={(e) => setF({ ...f, position: e.target.value })} required /></label>
      <label>Height (U)<input type="number" min={1} max={rack.units} value={f.height} onChange={(e) => setF({ ...f, height: e.target.value })} required /></label>
      <label>Kind
        <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
          {ITEM_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
      </label>
      <label className="full">Label<input value={f.label} onChange={(e) => setF({ ...f, label: e.target.value })} placeholder="e.g. PP1 24-port Cat6A" required /></label>
      <label>Power draw (W)<input type="number" min={0} value={f.powerWatts} onChange={(e) => setF({ ...f, powerWatts: e.target.value })} /></label>
      <label>Ports<input type="number" min={0} value={f.ports} onChange={(e) => setF({ ...f, ports: e.target.value })} /></label>
      <ErrorText error={error} />
      <div className="form-actions">
        {onDelete && <button type="button" className="secondary" onClick={onDelete}>Remove</button>}
        <button type="button" className="secondary" onClick={onClose}>Cancel</button>
        <button type="submit">{item ? 'Save' : 'Add to rack'}</button>
      </div>
    </form>
  );
}
