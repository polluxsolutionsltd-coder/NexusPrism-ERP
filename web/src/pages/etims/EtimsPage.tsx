import { useEffect, useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import type { EtimsSettings, Submission } from './types';

const MODES: [string, string][] = [
  ['OFF', 'Off: invoices are not sent'],
  ['SIMULATOR', 'Simulator: signed locally for training, not sent to KRA'],
  ['OSCU', 'Live: sent to KRA through the Online Sales Control Unit'],
];

export function EtimsPage() {
  const { api, entity, can } = useSession();
  const [status, setStatus] = useState('');
  const settings = useLoad(() => api.get<EtimsSettings>(`/api/v1/etims/settings?entityId=${entity!.id}`), [entity!.id]);
  const list = useLoad(() => api.get<Submission[]>(`/api/v1/etims/submissions${qs({ entityId: entity!.id, status })}`), [entity!.id, status]);
  const [editing, setEditing] = useState(false);

  async function resend(id: string) {
    try {
      await api.post(`/api/v1/etims/submissions/${id}/send`);
    } finally {
      list.reload();
    }
  }

  const pack = entity!.countryPack;
  if (pack && pack.code !== 'KE') {
    return (
      <>
        <PageHeader title={`KRA eTIMS · ${entity!.name}`} />
        <p className="notice">
          eTIMS is Kenya's system. {entity!.name} is registered in {pack.name}
          {pack.eInvoicing ? `, where fiscal invoices go through ${pack.eInvoicing}; the ERP does not connect to it yet, so issue them there.` : '.'}
        </p>
      </>
    );
  }
  return (
    <>
      <PageHeader title={`KRA eTIMS · ${entity!.name}`}>
        {can('etims.manage') && !editing && <button className="secondary" onClick={() => setEditing(true)}>Connection settings</button>}
      </PageHeader>
      {settings.data && !editing && (
        <p className="inline-note">
          Mode: <strong>{MODES.find((m) => m[0] === settings.data!.mode)?.[1]}</strong>
          {settings.data.mode !== 'OFF' && ` · branch ${settings.data.branchId}`}
          {!entity!.taxPin && ' · this company has no KRA PIN yet'}
        </p>
      )}
      {editing && settings.data && (
        <SettingsForm current={settings.data} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); settings.reload(); }} />
      )}
      <div className="page-header">
        <h3 className="group-title">Submissions</h3>
        <select value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">All</option>
          <option value="FAILED">Failed</option>
          <option value="PENDING">Pending</option>
          <option value="SUBMITTED">Signed</option>
        </select>
      </div>
      <ErrorText error={list.error ?? settings.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>Nothing has been sent to eTIMS yet.</Empty> : (
        <table>
          <thead><tr><th>eTIMS no.</th><th>Document</th><th>Date</th><th>Customer</th><th>Status</th><th>Signature / error</th><th /></tr></thead>
          <tbody>
            {list.data.map((s) => (
              <tr key={s.id}>
                <td>{s.etimsNumber}</td>
                <td>{s.invoiceNumber}{s.invoiceKind === 'CREDIT_NOTE' && <span className="tag tone-info">refund</span>}</td>
                <td>{s.invoiceDate}</td>
                <td>{s.customerName}</td>
                <td><StatusTag status={s.status} />{s.mode === 'SIMULATOR' && <span className="tag tone-neutral">simulated</span>}</td>
                <td>{s.receiptSignature ? <code>{s.receiptSignature}</code> : <span className="error">{s.lastError}</span>}</td>
                <td className="num">{s.status !== 'SUBMITTED' && can('sales.post') && <button className="link" onClick={() => resend(s.id)}>Send again</button>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function SettingsForm({ current, onClose, onSaved }: { current: EtimsSettings; onClose: () => void; onSaved: () => void }) {
  const { api, entity } = useSession();
  const [f, setF] = useState({
    mode: current.mode,
    branchId: current.branchId,
    deviceSerial: current.deviceSerial ?? '',
    baseUrl: current.baseUrl ?? '',
    cmcKey: '',
    defaultItemClassCode: current.defaultItemClassCode,
    defaultPackageUnit: current.defaultPackageUnit,
    defaultQuantityUnit: current.defaultQuantityUnit,
  });
  const [error, setError] = useState<string | null>(null);
  useEffect(() => setError(null), [f.mode]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put('/api/v1/etims/settings', { ...f, entityId: entity!.id, cmcKey: f.cmcKey || null });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title="eTIMS connection" onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="full">Mode
          <select value={f.mode} onChange={(e) => setF({ ...f, mode: e.target.value as EtimsSettings['mode'] })}>
            {MODES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Branch ID<input value={f.branchId} maxLength={2} onChange={(e) => setF({ ...f, branchId: e.target.value })} /></label>
        <label>Device serial<input value={f.deviceSerial} onChange={(e) => setF({ ...f, deviceSerial: e.target.value })} /></label>
        {f.mode === 'OSCU' && (
          <>
            <label className="wide">eTIMS address<input value={f.baseUrl} onChange={(e) => setF({ ...f, baseUrl: e.target.value })} placeholder="https://etims-api.kra.go.ke/etims-api" /></label>
            <label className="wide">Communication key (cmcKey)
              <input type="password" value={f.cmcKey} onChange={(e) => setF({ ...f, cmcKey: e.target.value })} placeholder={current.hasCmcKey ? 'Saved; leave blank to keep' : 'Issued by KRA at device initialisation'} />
            </label>
          </>
        )}
        <label>Item class code<input value={f.defaultItemClassCode} onChange={(e) => setF({ ...f, defaultItemClassCode: e.target.value })} /></label>
        <label>Package unit<input value={f.defaultPackageUnit} onChange={(e) => setF({ ...f, defaultPackageUnit: e.target.value })} /></label>
        <label>Quantity unit<input value={f.defaultQuantityUnit} onChange={(e) => setF({ ...f, defaultQuantityUnit: e.target.value })} /></label>
        <p className="inline-note full">
          Posted invoices and credit notes are sent after they are saved, so a KRA outage never blocks invoicing. Failed
          submissions stay listed below with KRA's error and can be sent again.
        </p>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save settings</button></div>
      </form>
    </Panel>
  );
}
