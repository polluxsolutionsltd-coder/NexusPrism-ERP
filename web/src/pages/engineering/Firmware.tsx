import { useState } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, PageHeader } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import { FirmwareForm, Tag } from './Products';
import { FW_STATUS, type FirmwareRelease } from './types';

const go = (id?: string) => (window.location.hash = `#/engineering/firmware${id ? `/${id}` : ''}`);

interface PinnedIn { productId: string; code: string; name: string; revisionId: string; revision: string; status: string }

export function Firmware({ id }: { id?: string }) {
  const { api, entity } = useSession();
  const list = useLoad(() => api.get<FirmwareRelease[]>(`/api/v1/engineering/firmware?entityId=${entity!.id}`), [entity!.id]);
  if (id) return <ReleaseView id={id} onChanged={list.reload} />;
  return (
    <>
      <PageHeader title={`Firmware releases · ${entity!.name}`} />
      <p className="muted small">Every firmware version with the Git commit it was built from and the checksum of the image. Add versions from a firmware product's page.</p>
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No firmware versions yet.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Product</th><th>Version</th><th>Status</th><th>Tag</th><th>Commit</th><th>Released</th><th className="num">In BOMs</th></tr></thead>
            <tbody>
              {list.data.map((f) => (
                <tr key={f.id} onClick={() => go(f.id)}>
                  <td>{f.productCode}</td><td>{f.version}</td><td><Tag map={FW_STATUS} status={f.status} /></td><td>{f.gitTag ?? ''}</td>
                  <td className="mono">{f.gitCommit?.slice(0, 10) ?? ''}</td><td>{f.releasedAt?.slice(0, 10) ?? ''}</td><td className="num">{f.usedInBoms}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function ReleaseView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<{ release: FirmwareRelease; pinnedIn: PinnedIn[] }>(`/api/v1/engineering/firmware/${id}`), [id]);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const f = d.data.release;
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <p><a href="#/engineering/firmware">‹ All firmware</a></p>
      <PageHeader title={`${f.productCode} ${f.version}`}>
        <Tag map={FW_STATUS} status={f.status} />
        {f.status === 'DRAFT' && can('engineering.manage') && !editing && <button className="secondary" onClick={() => setEditing(true)}>Edit</button>}
        {f.status === 'DRAFT' && can('engineering.approve') && <button onClick={() => act(() => api.post(`/api/v1/engineering/firmware/${id}/release`))}>Release</button>}
        {f.status === 'RELEASED' && can('engineering.approve') && <button className="secondary" onClick={() => {
          const reason = prompt(`Why is ${f.version} being withdrawn?`);
          if (reason) act(() => api.post(`/api/v1/engineering/firmware/${id}/withdraw`, { reason }));
        }}>Withdraw</button>}
      </PageHeader>
      {editing && <FirmwareForm productId={f.productId} release={f} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); }} />}
      <ErrorText error={error} />
      <div className="detail-grid">
        <div><span>Product</span><a href={`#/engineering/products/${f.productId}`}>{f.productCode} · {f.productName}</a></div>
        <div><span>Git tag</span>{f.gitTag ?? '—'}</div>
        <div><span>Commit</span><span className="mono">{f.gitCommit ?? '—'}</span></div>
        <div><span>Released</span>{f.releasedAt ? `${f.releasedAt.slice(0, 10)} · ${f.releasedByName ?? ''}` : '—'}</div>
      </div>
      <p><span className="muted small">Image SHA-256</span><br /><span className="mono">{f.checksum ?? '—'}</span></p>
      {f.withdrawnReason && <p className="inline-note">Withdrawn: {f.withdrawnReason}</p>}
      {f.releaseNotes && <><h4 className="group-title">Release notes</h4><p className="pre">{f.releaseNotes}</p></>}
      <h4 className="group-title">Pinned in</h4>
      {d.data.pinnedIn.length === 0 ? <p className="muted">No BOM pins this version.</p> : (
        <table className="compact clickable">
          <thead><tr><th>Product</th><th>Revision</th></tr></thead>
          <tbody>{d.data.pinnedIn.map((p) => <tr key={p.revisionId} onClick={() => (window.location.hash = `#/engineering/products/${p.productId}/${p.revisionId}`)}><td>{p.code} · {p.name}</td><td>Rev {p.revision} ({p.status.toLowerCase()})</td></tr>)}</tbody>
        </table>
      )}
      {f.status === 'WITHDRAWN' && d.data.pinnedIn.some((p) => p.status === 'RELEASED') && <p className="tag tone-warn">Released BOMs still pin this version. Raise change orders to move them to a good version.</p>}
      <h4 className="group-title">Files</h4>
      <Attachments recordType="FIRMWARE_RELEASE" recordId={id} manage={can('engineering.manage')} intro="Images, test reports, change logs." />
    </>
  );
}
