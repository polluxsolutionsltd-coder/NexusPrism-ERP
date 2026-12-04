import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { qs } from '../../api';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import {
  HEALTH, label,
  type Asset, type Device, type DeviceEvent, type IntegrationKey, type UnknownDevice, type UsagePeriod, type UsageRun,
} from './types';

const HEALTH_TONE: Record<string, string> = { OK: 'good', WARNING: 'warn', FAULT: 'bad' };
const SEVERITY_TONE: Record<string, string> = { INFO: 'neutral', WARNING: 'warn', CRITICAL: 'bad' };

function when(at: string | null): string {
  if (!at) return 'never';
  const minutes = Math.round((Date.now() - new Date(at).getTime()) / 60000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 48 * 60) return `${Math.round(minutes / 60)} h ago`;
  return `${Math.round(minutes / 1440)} days ago`;
}

function stamp(at: string): string {
  return new Date(at).toLocaleString('en-KE', { timeZone: 'Africa/Nairobi' });
}

function Health({ device }: { device: Device }) {
  if (device.silent) return <span className="tag tone-neutral" title="Nothing received in the last 24 hours">Silent</span>;
  if (!device.health) return <span className="muted">{device.lastSeenAt ? 'Reporting, no health sent' : 'Nothing received yet'}</span>;
  return <span className={`tag tone-${HEALTH_TONE[device.health] ?? 'neutral'}`}>{label(HEALTH, device.health)}</span>;
}

/** Units the product platforms report on: health, faults that open tickets, and usage that bills. */
export function Devices() {
  const { api, entity, can } = useSession();
  const [route] = useRoute();
  const openAsset = route[2];
  const devices = useLoad(() => api.get<Device[]>(`/api/v1/service/devices${qs({ entityId: entity!.id })}`), [entity!.id]);
  const unknown = useLoad(() => api.get<UnknownDevice[]>(`/api/v1/service/devices/unknown${qs({ entityId: entity!.id })}`), [entity!.id]);
  const list = devices.data ?? [];
  const reload = () => { devices.reload(); unknown.reload(); };
  return (
    <>
      <PageHeader title={`Device health · ${entity!.name}`} />
      <p className="muted small">
        Faults and usage sent by the product platforms (JETTEX, KOIP, ECTS and others) for units in the installed base.
        A warning or critical fault opens a helpdesk ticket, or adds to the one already open for that unit.
      </p>
      {devices.data && (
        <div className="stat-row">
          <div><span>Units reporting</span><strong>{list.length}</strong></div>
          <div><span>Faults</span><strong className={list.some((d) => d.health === 'FAULT') ? 'negative' : ''}>{list.filter((d) => d.health === 'FAULT').length}</strong></div>
          <div><span>Warnings</span><strong>{list.filter((d) => d.health === 'WARNING').length}</strong></div>
          <div><span>Silent for a day or more</span><strong className={list.some((d) => d.silent) ? 'negative' : ''}>{list.filter((d) => d.silent).length}</strong></div>
          <div><span>Open monitoring tickets</span><strong>{list.filter((d) => d.openTicketId).length}</strong></div>
        </div>
      )}
      {openAsset && <EventsPanel assetId={openAsset} device={list.find((d) => d.assetId === openAsset)} onChanged={reload} />}
      <ErrorText error={devices.error} />
      {!devices.data ? <Loading /> : list.length === 0 ? (
        <Empty>No unit has a device id yet. Give an asset the id its platform knows it by, below or from a device that has already reported.</Empty>
      ) : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Asset</th><th>Customer and site</th><th>Device id</th><th>Health</th><th>Last heard from</th><th>Open ticket</th><th className="num">Faults, 7 days</th></tr></thead>
            <tbody>
              {list.map((d) => (
                <tr key={d.assetId} onClick={() => (window.location.hash = `#/service/devices/${d.assetId}`)} className={d.assetId === openAsset ? 'selected' : ''}>
                  <td className="nowrap">{d.assetNumber}<div className="inline-note">{d.assetName}</div></td>
                  <td>{d.customerName}{d.site && <div className="inline-note">{d.site}</div>}</td>
                  <td className="mono">{d.deviceId}</td>
                  <td><Health device={d} /></td>
                  <td className="nowrap" title={d.lastSeenAt ? stamp(d.lastSeenAt) : ''}>{when(d.lastSeenAt)}</td>
                  <td>{d.openTicketId ? <a href={`#/service/tickets/${d.openTicketId}`} onClick={(e) => e.stopPropagation()}>{d.openTicketNumber}</a> : ''}</td>
                  <td className="num">{d.faultsLast7Days || ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      <UnknownDevices unknown={unknown.data} error={unknown.error} onLinked={reload} />
      {can('service.manage') && <LinkForm onLinked={reload} />}
      <Usage />
      {can('integrations.manage') && <IntegrationKeys />}
    </>
  );
}

function EventsPanel({ assetId, device, onChanged }: { assetId: string; device?: Device; onChanged: () => void }) {
  const { api, entity, can } = useSession();
  const events = useLoad(() => api.get<DeviceEvent[]>(`/api/v1/service/devices/events${qs({ entityId: entity!.id, assetId, limit: 100 })}`), [assetId]);
  const [error, setError] = useState<string | null>(null);
  const close = () => (window.location.hash = '#/service/devices');
  return (
    <Panel title={device ? `${device.assetNumber} · ${device.assetName ?? ''}` : 'Device'} onClose={close}>
      {device && (
        <div className="detail-grid">
          <div><span>Device id</span><span className="mono">{device.deviceId}</span></div>
          <div><span>Health</span><Health device={device} /></div>
          <div><span>Last heard from</span>{device.lastSeenAt ? stamp(device.lastSeenAt) : 'never'}</div>
          <div><span>Asset</span><a href={`#/service/assets/${device.assetId}`}>{device.assetNumber}</a></div>
        </div>
      )}
      <h4 className="group-title">Latest events</h4>
      <ErrorText error={events.error} />
      {!events.data ? <Loading /> : events.data.length === 0 ? <p className="inline-note">Nothing received yet.</p> : (
        <div className="scroll-x">
          <table className="compact">
            <thead><tr><th>When</th><th>Event</th><th>Detail</th><th>Ticket</th><th>Sent by</th></tr></thead>
            <tbody>
              {events.data.map((e) => (
                <tr key={e.id}>
                  <td className="nowrap">{stamp(e.occurredAt)}</td>
                  <td className="nowrap">{e.kind === 'USAGE' ? 'Usage' : e.kind.charAt(0) + e.kind.slice(1).toLowerCase()} {e.kind !== 'USAGE' && e.kind !== 'HEARTBEAT' && <span className={`tag tone-${SEVERITY_TONE[e.severity] ?? 'neutral'}`}>{e.severity.toLowerCase()}</span>}</td>
                  <td>{e.kind === 'USAGE' ? `${Number(e.value).toLocaleString('en-KE')} ${e.metric}` : [e.code, e.message].filter(Boolean).join(': ')}</td>
                  <td>{e.ticketId ? <a href={`#/service/tickets/${e.ticketId}`}>{e.ticketNumber}</a> : ''}</td>
                  <td className="muted">{e.keyName ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <ErrorText error={error} />
      {can('service.manage') && device && (
        <div className="form-actions">
          <button className="secondary" onClick={async () => {
            if (!confirm(`Take device id ${device.deviceId} off ${device.assetNumber}? Events from it will show as unknown until it is given to an asset again.`)) return;
            try {
              await api.put('/api/v1/service/devices/link', { assetId, deviceId: null });
              onChanged();
              close();
            } catch (err) {
              setError((err as Error).message);
            }
          }}>Remove device id</button>
        </div>
      )}
    </Panel>
  );
}

function useAssetsWithoutDevice() {
  const { api, entity } = useSession();
  return useLoad(() => api.get<Asset[]>(`/api/v1/service/assets${qs({ entityId: entity!.id })}`)
    .then((rows) => rows.filter((a) => !a.deviceId && a.status !== 'RETIRED')), [entity!.id]);
}

function UnknownDevices({ unknown, error, onLinked }: { unknown: UnknownDevice[] | null; error: string | null; onLinked: () => void }) {
  const { api, can } = useSession();
  const assets = useAssetsWithoutDevice();
  const [choice, setChoice] = useState<Record<string, string>>({});
  const [failed, setFailed] = useState<string | null>(null);
  if (error) return <ErrorText error={error} />;
  if (!unknown || unknown.length === 0) return null;
  const manage = can('service.manage');
  return (
    <section>
      <h3>Devices not on any asset ({unknown.length})</h3>
      <p className="muted small">These have sent events, which are kept. Give each one to its asset and its history moves with it.</p>
      <div className="scroll-x">
        <table>
          <thead><tr><th>Device id</th><th className="num">Events</th><th>First seen</th><th>Last seen</th><th>Last said</th>{manage && <th>Asset</th>}</tr></thead>
          <tbody>
            {unknown.map((u) => (
              <tr key={u.deviceId}>
                <td className="mono">{u.deviceId}</td><td className="num">{u.events}</td>
                <td className="nowrap">{stamp(u.firstSeenAt)}</td><td className="nowrap">{when(u.lastSeenAt)}</td>
                <td>{u.lastKind.toLowerCase()}{u.lastMessage ? `: ${u.lastMessage}` : ''}</td>
                {manage && (
                  <td className="nowrap">
                    <select value={choice[u.deviceId] ?? ''} onChange={(e) => setChoice({ ...choice, [u.deviceId]: e.target.value })} aria-label={`Asset for ${u.deviceId}`}>
                      <option value="">Choose asset…</option>
                      {(assets.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name} ({a.customerName})</option>)}
                    </select>{' '}
                    <button className="secondary" disabled={!choice[u.deviceId]} onClick={async () => {
                      setFailed(null);
                      try {
                        await api.put('/api/v1/service/devices/link', { assetId: choice[u.deviceId], deviceId: u.deviceId });
                        assets.reload();
                        onLinked();
                      } catch (err) {
                        setFailed((err as Error).message);
                      }
                    }}>Link</button>
                  </td>
                )}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <ErrorText error={failed} />
    </section>
  );
}

function LinkForm({ onLinked }: { onLinked: () => void }) {
  const { api } = useSession();
  const assets = useAssetsWithoutDevice();
  const [assetId, setAssetId] = useState('');
  const [deviceId, setDeviceId] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState(false);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put('/api/v1/service/devices/link', { assetId, deviceId: deviceId.trim() });
      setAssetId('');
      setDeviceId('');
      setOpen(false);
      assets.reload();
      onLinked();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  if (!open) return <p><button className="link" onClick={() => setOpen(true)}>Give an asset its device id</button></p>;
  return (
    <Panel title="Give an asset its device id" onClose={() => setOpen(false)}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Asset
          <select value={assetId} onChange={(e) => setAssetId(e.target.value)} required>
            <option value="">Choose asset…</option>
            {(assets.data ?? []).map((a) => <option key={a.id} value={a.id}>{a.number} · {a.name} ({a.customerName})</option>)}
          </select>
        </label>
        <label>Device id<input value={deviceId} onChange={(e) => setDeviceId(e.target.value)} required placeholder="As the platform knows it, e.g. JTX-00412" /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save</button></div>
      </form>
    </Panel>
  );
}

function Usage() {
  const { api, entity, can } = useSession();
  const usage = useLoad(() => api.get<UsagePeriod[]>(`/api/v1/service/usage${qs({ entityId: entity!.id })}`), [entity!.id]);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const cur = entity!.baseCurrency;
  const rows = usage.data ?? [];
  const due = rows.filter((p) => p.ended && p.contractStatus !== 'SUSPENDED');
  async function run() {
    setBusy(true);
    setError(null);
    setNotice(null);
    try {
      const res = await api.post<UsageRun>('/api/v1/service/usage/run', { entityId: entity!.id });
      const parts: string[] = [];
      const n = res.invoiced.length;
      if (n) parts.push(`${n === 1 ? 'A draft invoice is' : `${n} draft invoices are`} ready in Sales: ${res.invoiced.map((i) => `${i.invoiceNumber} (${i.contractNumber}, ${money(i.amount)})`).join(', ')}.`);
      const w = res.periodsWithinAllowance;
      if (w) parts.push(`${w === 1 ? 'One period' : `${w} periods`} stayed within what the fee includes, so there was nothing to bill for ${w === 1 ? 'it' : 'them'}.`);
      if (res.skipped.length) parts.push(`Skipped: ${res.skipped.join('; ')}.`);
      setNotice(parts.join(' ') || 'Nothing was due.');
      usage.reload();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (usage.data && rows.length === 0 && !notice) return null;
  return (
    <section>
      <div className="page-header">
        <h3>Metered usage not yet billed</h3>
        {can('sales.manage') && due.length > 0 && <button disabled={busy} onClick={run}>Bill {due.length} ended {due.length === 1 ? 'period' : 'periods'}</button>}
      </div>
      <p className="muted small">Contracts with a usage metric are billed for use above what the fee includes, after each period ends.</p>
      {notice && <p className="success">{notice}</p>}
      <ErrorText error={usage.error ?? error} />
      {!usage.data ? <Loading /> : rows.length > 0 && (
        <div className="scroll-x">
          <table>
            <thead><tr><th>Contract</th><th>Customer</th><th>Period</th><th className="num">Used</th><th className="num">Included</th><th className="num">Above</th><th className="num">{cur} before VAT</th></tr></thead>
            <tbody>
              {rows.map((p) => (
                <tr key={`${p.contractId}-${p.periodStart}`} className={p.ended ? '' : 'muted'}>
                  <td><a href={`#/service/contracts/${p.contractId}`}>{p.contractNumber}</a>{p.contractStatus === 'SUSPENDED' && <div className="inline-note">suspended</div>}</td>
                  <td>{p.customerName}</td>
                  <td className="nowrap">{p.periodStart} to {p.periodEnd}{!p.ended && <div className="inline-note">so far</div>}</td>
                  <td className="num">{Number(p.quantity).toLocaleString('en-KE')} {p.metric}</td>
                  <td className="num">{Number(p.included).toLocaleString('en-KE')}</td>
                  <td className="num">{Number(p.billable).toLocaleString('en-KE')} × {money(p.rate)}</td>
                  <td className="num">{money(p.amount)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

function IntegrationKeys() {
  const { api, entity } = useSession();
  const keys = useLoad(() => api.get<IntegrationKey[]>(`/api/v1/integrations/keys${qs({ entityId: entity!.id })}`), [entity!.id]);
  const [name, setName] = useState('');
  const [secret, setSecret] = useState<{ name: string; value: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  async function create(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      const res = await api.post<{ key: IntegrationKey; secret: string }>('/api/v1/integrations/keys', { entityId: entity!.id, name });
      setSecret({ name: res.key.name, value: res.secret });
      setName('');
      keys.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <section>
      <h3>Integration keys</h3>
      <p className="muted small">
        Each platform signs in with its own key, for {entity!.name} only. It sends events to <span className="mono">POST /api/v1/ingest/events</span> with
        the key in the <span className="mono">X-Api-Key</span> header. A key is shown once, when it is made; if one is lost, revoke it and make another.
      </p>
      {secret && (
        <div className="notice">
          <p><strong>Key for {secret.name}.</strong> Copy it into the platform's settings now. It will not be shown again.</p>
          <p className="mono" style={{ wordBreak: 'break-all' }}>{secret.value}</p>
          <p>
            <button className="secondary" onClick={() => navigator.clipboard?.writeText(secret.value)}>Copy</button>{' '}
            <button className="link" onClick={() => setSecret(null)}>Done</button>
          </p>
        </div>
      )}
      <ErrorText error={keys.error ?? error} />
      {keys.data && keys.data.length > 0 && (
        <table>
          <thead><tr><th>Name</th><th>Key starts</th><th>Made</th><th>Last used</th><th className="num">Events, 7 days</th><th></th></tr></thead>
          <tbody>
            {keys.data.map((k) => (
              <tr key={k.id} className={k.revokedAt ? 'muted' : ''}>
                <td>{k.name}</td><td className="mono">npk_{k.prefix}_…</td>
                <td className="nowrap">{stamp(k.createdAt)}{k.createdByName && <div className="inline-note">{k.createdByName}</div>}</td>
                <td className="nowrap">{when(k.lastUsedAt)}</td><td className="num">{k.eventsLast7Days}</td>
                <td className="nowrap">{k.revokedAt ? `Revoked ${stamp(k.revokedAt)}` : (
                  <button className="link" onClick={async () => {
                    if (!confirm(`Revoke the key for ${k.name}? The platform will be refused from now on.`)) return;
                    try {
                      await api.post(`/api/v1/integrations/keys/${k.id}/revoke`, {});
                      keys.reload();
                    } catch (err) {
                      setError((err as Error).message);
                    }
                  }}>Revoke</button>
                )}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <form onSubmit={create} className="inline-form">
        <input value={name} onChange={(e) => setName(e.target.value)} placeholder="Platform, e.g. JETTEX production" required maxLength={80} aria-label="Key name" />{' '}
        <button type="submit">Make a key</button>
      </form>
    </section>
  );
}
