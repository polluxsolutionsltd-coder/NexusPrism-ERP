import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import { CustomerSelect, useCustomers } from '../projects/shared';
import { ASSET_CATEGORIES, ASSET_STATUSES, CONTRACT_KINDS, MAINTENANCE_KINDS, PRIORITIES, TICKET_STATUSES, label, type Asset, type AssetDetail, type MaintenancePlan, type ServiceReturn, type Ticket, type Visit } from './types';

const STATUS_TAG: Record<string, string> = { ACTIVE: 'ACTIVE', UNDER_REPAIR: 'ON_HOLD', RETIRED: 'INACTIVE' };

/** What each company has installed at customer sites and supports. */
export function Assets() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openId = route[2];
  const customers = useCustomers();
  const [customerId, setCustomerId] = useState('');
  const [category, setCategory] = useState('');
  const [status, setStatus] = useState('ACTIVE');
  const [q, setQ] = useState('');
  const [uncovered, setUncovered] = useState(false);
  const [adding, setAdding] = useState(false);
  const list = useLoad(
    () => api.get<Asset[]>(`/api/v1/service/assets${qs({ entityId: entity!.id, customerId, category, status, q, uncovered: uncovered ? 'true' : '' })}`),
    [entity!.id, customerId, category, status, q, uncovered],
  );

  return (
    <>
      <PageHeader title={`Installed base · ${entity!.name}`}>
        <CustomerSelect customers={customers.data ?? []} value={customerId} onChange={setCustomerId} emptyLabel="All customers" />
        <select value={category} onChange={(e) => setCategory(e.target.value)} aria-label="Category">
          <option value="">All categories</option>
          {ASSET_CATEGORIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
          <option value="">Any status</option>
          {ASSET_STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        <input type="search" placeholder="Search name, serial, site…" value={q} onChange={(e) => setQ(e.target.value)} />
        <label className="check"><input type="checkbox" checked={uncovered} onChange={(e) => setUncovered(e.target.checked)} />Not under a contract</label>
        {can('service.manage') && !adding && <button onClick={() => setAdding(true)}>Add asset</button>}
      </PageHeader>
      <p className="muted">Assets come from signed project handovers (open the handover and choose "Add to installed base") or are added here by hand.</p>
      {adding && <AssetForm onClose={() => setAdding(false)} onSaved={(a) => { setAdding(false); list.reload(); window.location.hash = `#/service/assets/${a.asset.id}`; }} />}
      {openId && <AssetView id={openId} onChanged={list.reload} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No assets match.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Asset</th><th>Category</th><th>Customer</th><th>Site and location</th><th>Serial</th><th>Warranty</th><th>Contract</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((a) => (
                <tr key={a.id} onClick={() => (window.location.hash = `#/service/assets/${a.id}`)} className={a.id === openId ? 'selected' : ''}>
                  <td className="nowrap">{a.number}</td><td>{a.name}{a.model && <div className="inline-note">{[a.manufacturer, a.model].filter(Boolean).join(' ')}</div>}</td>
                  <td>{label(ASSET_CATEGORIES, a.category)}</td><td>{a.customerName}</td>
                  <td>{a.site ?? ''}{a.location && <div className="inline-note">{a.location}</div>}</td>
                  <td>{a.serial ?? ''}</td>
                  <td>{a.warrantyUntil ? <>{a.warrantyUntil} {a.underWarranty ? <span className="tag tone-good">in warranty</span> : <span className="tag tone-neutral">expired</span>}</> : ''}</td>
                  <td className="nowrap">{a.contractNumbers ?? <span className="muted">None</span>}</td>
                  <td><StatusTag status={STATUS_TAG[a.status]} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function AssetView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<AssetDetail>(`/api/v1/service/assets/${id}`), [id]);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const close = () => (window.location.hash = '#/service/assets');
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const a = d.data.asset;
  if (editing) {
    return <AssetForm asset={a} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />;
  }
  return (
    <Panel title={`${a.number} · ${a.name}`} onClose={close}>
      <div className="detail-grid">
        <div><span>Customer</span>{a.customerName}</div>
        <div><span>Category</span>{label(ASSET_CATEGORIES, a.category)}</div>
        <div><span>Status</span>{label(ASSET_STATUSES, a.status)}</div>
        {a.site && <div><span>Site</span>{a.site}</div>}
        {a.location && <div><span>Location</span>{a.location}</div>}
        {(a.manufacturer || a.model) && <div><span>Make and model</span>{[a.manufacturer, a.model].filter(Boolean).join(' ')}</div>}
        {a.serial && <div><span>Serial</span>{a.serial}</div>}
        {a.itemCode && <div><span>Item</span>{a.itemCode}</div>}
        {a.installedOn && <div><span>Installed</span>{a.installedOn}</div>}
        {a.warrantyUntil && <div><span>Warranty until</span>{a.warrantyUntil}</div>}
        {a.deviceId && <div><span>Device id</span><span className="mono">{a.deviceId}</span>{a.health && <> · <a href="#/service/devices">{a.health === 'OK' ? 'healthy' : a.health.toLowerCase()}</a></>}{a.lastSeenAt && <div className="inline-note">Last heard from {new Date(a.lastSeenAt).toLocaleString('en-KE', { timeZone: 'Africa/Nairobi' })}</div>}</div>}
        {a.projectNumber && <div><span>Project</span><a href={`#/projects/projects/${a.projectId}`}>{a.projectNumber}</a>{a.handoverNumber && ` · handover ${a.handoverNumber}`}</div>}
      </div>
      {a.notes && <p className="pre">{a.notes}</p>}
      <h4 className="group-title">Service contracts</h4>
      {d.data.contracts.length === 0 ? <p className="inline-note">Not on any contract.</p> : (
        <ul className="plain">
          {d.data.contracts.map((c) => (
            <li key={c.id}><a href={`#/service/contracts/${c.id}`}>{c.number}</a> · {label(CONTRACT_KINDS, c.kind)} · {c.title} · {c.startDate} to {c.endDate ?? 'ongoing'} {c.status !== 'ACTIVE' && <StatusTag status={c.status} />}</li>
          ))}
        </ul>
      )}
      <AssetHistory assetId={a.id} entityId={a.legalEntityId} />
      <Attachments recordType="ASSET" recordId={a.id} manage={can('service.manage')} intro="Photos, manuals, datasheets and configuration backups." />
      <ErrorText error={error} />
      {can('service.manage') && (
        <div className="form-actions">
          <button className="secondary" onClick={async () => {
            if (!confirm(`Delete ${a.number}? To keep its history, mark it retired instead.`)) return;
            setError(null);
            try { await api.del(`/api/v1/service/assets/${a.id}`); onChanged(); close(); } catch (err) { setError((err as Error).message); }
          }}>Delete</button>
          <button onClick={() => setEditing(true)}>Edit</button>
        </div>
      )}
    </Panel>
  );
}

function AssetForm({ asset, onClose, onSaved }: { asset?: Asset; onClose: () => void; onSaved: (a: AssetDetail) => void }) {
  const { api, entity } = useSession();
  const customers = useCustomers();
  const [f, setF] = useState({
    customerId: asset?.customerId ?? '', name: asset?.name ?? '', category: asset?.category ?? 'OTHER', site: asset?.site ?? '',
    location: asset?.location ?? '', manufacturer: asset?.manufacturer ?? '', model: asset?.model ?? '', serial: asset?.serial ?? '',
    installedOn: asset?.installedOn ?? '', warrantyUntil: asset?.warrantyUntil ?? '', status: asset?.status ?? 'ACTIVE', notes: asset?.notes ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body: Record<string, unknown> = { ...f, entityId: asset?.legalEntityId ?? entity!.id, projectId: asset?.projectId ?? null, itemId: asset?.itemId ?? null };
    for (const k of ['installedOn', 'warrantyUntil']) if (body[k] === '') body[k] = null;
    try {
      const res = asset ? await api.put<AssetDetail>(`/api/v1/service/assets/${asset.id}`, body) : await api.post<AssetDetail>('/api/v1/service/assets', body);
      onSaved(res);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={asset ? `Edit ${asset.number}` : 'New asset'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Customer
          <CustomerSelect customers={customers.data ?? []} value={f.customerId} onChange={(id) => set({ customerId: id })} emptyLabel="Choose customer…" required />
        </label>
        <label className="wide">Name<input value={f.name} onChange={(e) => set({ name: e.target.value })} required placeholder="e.g. Weighbridge WB-2, 60 t" /></label>
        <label>Category
          <select value={f.category} onChange={(e) => set({ category: e.target.value })}>
            {ASSET_CATEGORIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Site<input value={f.site} onChange={(e) => set({ site: e.target.value })} placeholder="e.g. Mombasa plant" /></label>
        <label>Location on site<input value={f.location} onChange={(e) => set({ location: e.target.value })} placeholder="e.g. Comms room 2, rack R03" /></label>
        <label>Manufacturer<input value={f.manufacturer} onChange={(e) => set({ manufacturer: e.target.value })} /></label>
        <label>Model<input value={f.model} onChange={(e) => set({ model: e.target.value })} /></label>
        <label>Serial number<input value={f.serial} onChange={(e) => set({ serial: e.target.value })} /></label>
        <label>Installed<input type="date" value={f.installedOn} onChange={(e) => set({ installedOn: e.target.value })} /></label>
        <label>Warranty until<input type="date" value={f.warrantyUntil} onChange={(e) => set({ warrantyUntil: e.target.value })} /></label>
        {asset && (
          <label>Status
            <select value={f.status} onChange={(e) => set({ status: e.target.value })}>
              {ASSET_STATUSES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
        )}
        <label className="full">Notes<textarea value={f.notes} onChange={(e) => set({ notes: e.target.value })} rows={2} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save asset</button></div>
      </form>
    </Panel>
  );
}

/** Maintenance plans, recent visits, tickets and returns for one asset. */
function AssetHistory({ assetId, entityId }: { assetId: string; entityId: string }) {
  const { api } = useSession();
  const h = useLoad(() => Promise.all([
    api.get<MaintenancePlan[]>(`/api/v1/service/maintenance/plans?entityId=${entityId}&assetId=${assetId}`),
    api.get<Visit[]>(`/api/v1/service/maintenance/visits?entityId=${entityId}&assetId=${assetId}`),
    api.get<Ticket[]>(`/api/v1/service/tickets?entityId=${entityId}&assetId=${assetId}&view=ALL`),
    api.get<ServiceReturn[]>(`/api/v1/service/returns?entityId=${entityId}&assetId=${assetId}`),
  ]), [assetId]);
  if (h.error) return <ErrorText error={h.error} />;
  if (!h.data) return <Loading />;
  const [plans, visits, tickets, returns] = h.data;
  return (
    <>
      <h4 className="group-title">Maintenance and calibration</h4>
      {plans.length === 0 ? <p className="inline-note">No plans.</p> : (
        <ul className="plain">
          {plans.map((p) => <li key={p.id}>{p.title} · {label(MAINTENANCE_KINDS, p.kind)} every {p.intervalMonths} months · next due {p.nextDue}{p.overdue && <span className="tag tone-bad">overdue</span>}{!p.isActive && <span className="tag tone-neutral">off</span>}</li>)}
        </ul>
      )}
      {visits.length > 0 && (
        <ul className="plain">
          {visits.slice(0, 5).map((v) => <li key={v.id}>{v.number} · {v.title} · {v.status === 'DONE' ? `done ${v.doneOn}, ${(v.result ?? '').toLowerCase()}${v.certificateRef ? `, ${v.certificateRef}` : ''}` : `${v.status.toLowerCase()} for ${v.scheduledFor}`}</li>)}
        </ul>
      )}
      <h4 className="group-title">Tickets and returns</h4>
      {tickets.length === 0 && returns.length === 0 ? <p className="inline-note">None.</p> : (
        <ul className="plain">
          {tickets.slice(0, 10).map((t) => <li key={t.id}><a href={`#/service/tickets/${t.id}`}>{t.number}</a> · {t.subject} · {label(PRIORITIES, t.priority)} · {label(TICKET_STATUSES, t.status)}</li>)}
          {returns.map((r) => <li key={r.id}><a href={`#/service/returns/${r.id}`}>{r.number}</a> · {r.fault} · received {r.receivedOn}</li>)}
        </ul>
      )}
    </>
  );
}
