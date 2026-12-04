import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import type { Item } from '../inventory/types';
import {
  CHANGE_STATUS, FW_STATUS, KINDS, LIFECYCLES, REV_STATUS, label,
  type BomLine, type Explosion, type FirmwareRelease, type Product, type ProductDetail, type RevisionDetail,
} from './types';
import { NewChangeForm } from './Changes';

const go = (path = '') => (window.location.hash = `#/engineering/products${path}`);

export function Tag({ map, status }: { map: Record<string, [string, string]>; status: string }) {
  const [text, tone] = map[status] ?? [status, 'neutral'];
  return <span className={`tag tone-${tone}`}>{text}</span>;
}

const cost = (v: number | null | undefined) => (v === null || v === undefined ? '—' : money(v));

export function Products({ id, revisionId }: { id?: string; revisionId?: string }) {
  const { api, entity, can } = useSession();
  const [kind, setKind] = useState('');
  const [adding, setAdding] = useState(false);
  const list = useLoad(() => api.get<Product[]>(`/api/v1/engineering/products?entityId=${entity!.id}${kind ? `&kind=${kind}` : ''}`), [entity!.id, kind]);
  if (id && revisionId) return <RevisionView productId={id} revisionId={revisionId} />;
  if (id) return <ProductView id={id} onChanged={list.reload} />;
  return (
    <>
      <PageHeader title={`Products · ${entity!.name}`}>
        <select value={kind} onChange={(e) => setKind(e.target.value)} aria-label="Kind">
          <option value="">All kinds</option>{KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        {can('engineering.manage') && !adding && <button onClick={() => setAdding(true)}>New product</button>}
      </PageHeader>
      <p className="muted small">The things you design and build. Each product has a bill of materials (BOM) kept by revision; changes to a released BOM go through a change order.</p>
      {adding && <ProductForm onClose={() => setAdding(false)} onSaved={(p) => { setAdding(false); list.reload(); go(`/${p.id}`); }} />}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="products" /> : list.data.length === 0 ? <Empty>No products yet.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Code</th><th>Name</th><th>Kind</th><th>Stage</th><th>Released BOM</th><th>Drafts</th><th>Open changes</th><th className="num">Installed</th></tr></thead>
            <tbody>
              {list.data.map((p) => (
                <tr key={p.id} onClick={() => go(`/${p.id}`)} className={p.lifecycle === 'OBSOLETE' ? 'inactive' : ''}>
                  <td className="nowrap">{p.code}</td><td>{p.name}</td><td>{label(KINDS, p.kind)}</td><td>{label(LIFECYCLES, p.lifecycle)}</td>
                  <td>{p.releasedRevision ? `Rev ${p.releasedRevision}` : <span className="muted">None yet</span>}</td>
                  <td>{p.draftRevisions || ''}</td>
                  <td>{p.openChanges > 0 && <span className="tag tone-warn">{p.openChanges}</span>}</td>
                  <td className="num">{p.installedUnits || ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

function ProductForm({ product, onClose, onSaved }: { product?: Product; onClose: () => void; onSaved: (p: Product) => void }) {
  const { api, entity, can } = useSession();
  const items = useLoad(() => api.get<Item[]>('/api/v1/inventory/items'), []);
  const [f, setF] = useState({
    code: product?.code ?? '', name: product?.name ?? '', description: product?.description ?? '', kind: product?.kind ?? 'HARDWARE',
    lifecycle: product?.lifecycle ?? 'DESIGN', itemId: product?.itemId ?? '', repositoryUrl: product?.repositoryUrl ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...Object.fromEntries(Object.entries(f).map(([k, v]) => [k, v.trim() === '' ? null : v.trim()])), entityId: entity!.id };
    try {
      const d = product ? await api.put<ProductDetail>(`/api/v1/engineering/products/${product.id}`, body) : await api.post<ProductDetail>('/api/v1/engineering/products', body);
      onSaved(d.product);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={product ? `Edit ${product.code}` : 'New product'} onClose={onClose}>
      <form className="grid-form" onSubmit={submit}>
        <label>Code<input value={f.code} onChange={set('code')} disabled={!!product} placeholder="e.g. KOIP-WL" required /></label>
        <label className="wide">Name<input value={f.name} onChange={set('name')} required /></label>
        <label>Kind<select value={f.kind} onChange={set('kind')} disabled={!!product?.releasedRevisionId}>{KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></label>
        <label>Stage<select value={f.lifecycle} onChange={set('lifecycle')}>{LIFECYCLES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></label>
        {(can('inventory.read') || can('engineering.read')) && (
          <label className="wide">Sold and installed as (stock item)
            <select value={f.itemId} onChange={set('itemId')}>
              <option value="">Not a stock item</option>
              {(items.data ?? []).filter((i) => i.isActive || i.id === f.itemId).map((i) => <option key={i.id} value={i.id}>{i.code} · {i.name}</option>)}
            </select>
          </label>
        )}
        {(f.kind === 'FIRMWARE' || f.kind === 'SOFTWARE') && <label className="wide">Source repository<input value={f.repositoryUrl} onChange={set('repositoryUrl')} placeholder="https://…" /></label>}
        <label className="full">Description<input value={f.description} onChange={set('description')} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">Save</button></div>
      </form>
    </Panel>
  );
}

function ProductView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<ProductDetail>(`/api/v1/engineering/products/${id}`), [id]);
  const [editing, setEditing] = useState(false);
  const [raising, setRaising] = useState(false);
  const [newFw, setNewFw] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const { product: p, revisions, whereUsed, changes, firmware } = d.data;
  const manage = can('engineering.manage');
  const hasDraft = revisions.some((r) => r.status === 'DRAFT');
  async function newRevision() {
    setError(null);
    try {
      const r = await api.post<RevisionDetail>(`/api/v1/engineering/products/${id}/revisions`, {});
      go(`/${id}/${r.revision.id}`);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <p><a href="#/engineering/products">‹ All products</a></p>
      <PageHeader title={`${p.code} · ${p.name}`}>
        {manage && !editing && <button className="secondary" onClick={() => setEditing(true)}>Edit</button>}
      </PageHeader>
      {editing && <ProductForm product={p} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); onChanged(); }} />}
      <div className="detail-grid">
        <div><span>Kind</span>{label(KINDS, p.kind)}</div>
        <div><span>Stage</span>{label(LIFECYCLES, p.lifecycle)}</div>
        <div><span>Released BOM</span>{p.releasedRevision ? `Rev ${p.releasedRevision}` : 'None yet'}</div>
        <div><span>Stock item</span>{p.itemCode ?? '—'}</div>
        <div><span>Installed at customers</span>{p.installedUnits}</div>
        {p.repositoryUrl && <div><span>Source</span><a href={p.repositoryUrl} target="_blank" rel="noreferrer">{p.repositoryUrl}</a></div>}
      </div>
      {p.description && <p>{p.description}</p>}
      <ErrorText error={error} />

      <h4 className="group-title">BOM revisions
        {manage && p.releasedRevisionId && <button className="link" onClick={() => setRaising(true)}>Raise a change order</button>}
        {manage && !hasDraft && !p.releasedRevisionId && <button className="link" onClick={newRevision}>New revision</button>}
      </h4>
      {raising && <NewChangeForm product={p} onClose={() => setRaising(false)} onSaved={(c) => (window.location.hash = `#/engineering/changes/${c.change.id}`)} />}
      <table className="clickable compact">
        <thead><tr><th>Revision</th><th>Status</th><th className="num">Lines</th><th>Released</th><th>Change order</th><th>Notes</th></tr></thead>
        <tbody>
          {revisions.map((r) => (
            <tr key={r.id} onClick={() => go(`/${id}/${r.id}`)}>
              <td>Rev {r.revision}</td><td><Tag map={REV_STATUS} status={r.status} /></td><td className="num">{r.lineCount}</td>
              <td>{r.releasedAt ? `${r.releasedAt.slice(0, 10)}${r.releasedByName ? ` · ${r.releasedByName}` : ''}` : ''}</td>
              <td>{r.ecoNumber ?? ''}</td><td>{r.notes ?? ''}</td>
            </tr>
          ))}
        </tbody>
      </table>

      {whereUsed.length > 0 && (
        <>
          <h4 className="group-title">Used in</h4>
          <table className="compact clickable">
            <thead><tr><th>Product</th><th>Revision</th><th className="num">Quantity</th></tr></thead>
            <tbody>{whereUsed.map((w) => <tr key={w.revisionId} onClick={() => go(`/${w.productId}/${w.revisionId}`)}><td>{w.code} · {w.name}</td><td>Rev {w.revision} <Tag map={REV_STATUS} status={w.status} /></td><td className="num">{w.quantity}</td></tr>)}</tbody>
          </table>
        </>
      )}

      {p.kind === 'FIRMWARE' && (
        <>
          <h4 className="group-title">Firmware releases {manage && !newFw && <button className="link" onClick={() => setNewFw(true)}>New version</button>}</h4>
          {newFw && <FirmwareForm productId={p.id} onClose={() => setNewFw(false)} onSaved={(f) => (window.location.hash = `#/engineering/firmware/${f.id}`)} />}
          {firmware.length === 0 ? <p className="muted">No versions yet.</p> : (
            <table className="compact clickable">
              <thead><tr><th>Version</th><th>Status</th><th>Tag</th><th>Commit</th><th>Released</th><th className="num">In BOMs</th></tr></thead>
              <tbody>{firmware.map((f) => <tr key={f.id} onClick={() => (window.location.hash = `#/engineering/firmware/${f.id}`)}><td>{f.version}</td><td><Tag map={FW_STATUS} status={f.status} /></td><td>{f.gitTag ?? ''}</td><td className="mono">{f.gitCommit?.slice(0, 10) ?? ''}</td><td>{f.releasedAt?.slice(0, 10) ?? ''}</td><td className="num">{f.usedInBoms}</td></tr>)}</tbody>
            </table>
          )}
        </>
      )}

      {changes.length > 0 && (
        <>
          <h4 className="group-title">Change orders</h4>
          <table className="compact clickable">
            <thead><tr><th>Number</th><th>Title</th><th>Status</th><th>Raised</th></tr></thead>
            <tbody>{changes.map((c) => <tr key={c.id} onClick={() => (window.location.hash = `#/engineering/changes/${c.id}`)}><td>{c.number}</td><td>{c.title}</td><td><Tag map={CHANGE_STATUS} status={c.status} /></td><td>{c.createdAt.slice(0, 10)}</td></tr>)}</tbody>
          </table>
        </>
      )}
      <h4 className="group-title">Files</h4>
      <Attachments recordType="PRODUCT" recordId={id} manage={manage} intro="Drawings, schematics, Gerbers, datasheets and test procedures." />
    </>
  );
}

export function FirmwareForm({ productId, release, onClose, onSaved }: { productId: string; release?: FirmwareRelease; onClose: () => void; onSaved: (f: FirmwareRelease) => void }) {
  const { api } = useSession();
  const [f, setF] = useState({ version: release?.version ?? '', gitTag: release?.gitTag ?? '', gitCommit: release?.gitCommit ?? '', checksum: release?.checksum ?? '', releaseNotes: release?.releaseNotes ?? '' });
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...f, productId };
    try {
      const d = release ? await api.put<{ release: FirmwareRelease }>(`/api/v1/engineering/firmware/${release.id}`, body) : await api.post<{ release: FirmwareRelease }>('/api/v1/engineering/firmware', body);
      onSaved(d.release);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={release ? `Edit ${release.version}` : 'New firmware version'} onClose={onClose}>
      <form className="grid-form" onSubmit={submit}>
        <label>Version<input value={f.version} onChange={set('version')} disabled={!!release} placeholder="e.g. 2.4.1" required /></label>
        <label>Git tag<input value={f.gitTag} onChange={set('gitTag')} placeholder="v2.4.1" /></label>
        <label className="wide">Git commit<input value={f.gitCommit} onChange={set('gitCommit')} placeholder="e.g. 3f9c2a1b" /></label>
        <label className="full">Image SHA-256 checksum<input value={f.checksum} onChange={set('checksum')} placeholder="64 hexadecimal characters" /></label>
        <label className="full">Release notes<textarea rows={4} value={f.releaseNotes} onChange={set('releaseNotes')} /></label>
        <p className="muted small full">The commit and checksum are needed before the version can be released, so every unit's firmware can be traced to its source.</p>
        <ErrorText error={error} />
        <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">Save</button></div>
      </form>
    </Panel>
  );
}

interface EditLine { type: 'ITEM' | 'PRODUCT'; itemId: string; componentProductId: string; firmwareReleaseId: string; quantity: string; reference: string; notes: string }

const toEdit = (l: BomLine): EditLine => ({
  type: l.type, itemId: l.itemId ?? '', componentProductId: l.componentProductId ?? '', firmwareReleaseId: l.firmwareReleaseId ?? '',
  quantity: String(l.quantity), reference: l.reference ?? '', notes: l.notes ?? '',
});

function RevisionView({ productId, revisionId }: { productId: string; revisionId: string }) {
  const { api, entity, can } = useSession();
  const d = useLoad(() => api.get<RevisionDetail>(`/api/v1/engineering/products/revisions/${revisionId}`), [revisionId]);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const { revision: r, product: p, lines } = d.data;
  const draft = r.status === 'DRAFT';
  const firstRelease = draft && !p.releasedRevisionId;
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      d.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <>
      <p><a href={`#/engineering/products/${productId}`}>‹ {p.code}</a></p>
      <PageHeader title={`${p.code} · Rev ${r.revision}`}>
        <Tag map={REV_STATUS} status={r.status} />
        {draft && can('engineering.manage') && !editing && <button className="secondary" onClick={() => setEditing(true)}>Edit BOM</button>}
        {firstRelease && can('engineering.approve') && !editing && <button onClick={() => confirm(`Release Rev ${r.revision} of ${p.code}? Later changes will need a change order.`) && act(() => api.post(`/api/v1/engineering/products/revisions/${revisionId}/release`))}>Release this revision</button>}
        {draft && can('engineering.manage') && !editing && <button className="secondary" onClick={() => confirm(`Delete draft Rev ${r.revision}?`) && act(async () => { await api.del(`/api/v1/engineering/products/revisions/${revisionId}`); window.location.hash = `#/engineering/products/${productId}`; })}>Delete draft</button>}
      </PageHeader>
      {draft && !firstRelease && <p className="inline-note">This draft is released through a change order. {r.ecoNumber ? '' : 'Raise one from the product page.'}</p>}
      <ErrorText error={error} />
      {d.data.warnings.map((w) => <p key={w} className="tag tone-warn">{w}</p>)}
      {editing ? (
        <BomEditor productId={productId} revisionId={revisionId} lines={lines} notes={r.notes ?? ''} entityId={entity!.id}
          onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); }} />
      ) : lines.length === 0 ? <Empty>No lines yet.{draft ? ' Edit the BOM to add parts and sub-assemblies.' : ''}</Empty> : (
        <div className="scroll-x">
          <table className="compact">
            <thead><tr><th>#</th><th>Component</th><th>Firmware</th><th className="num">Qty</th><th>Reference</th><th className="num">Unit cost</th><th className="num">Cost</th><th>Notes</th></tr></thead>
            <tbody>
              {lines.map((l) => (
                <tr key={l.id}>
                  <td>{l.position}</td>
                  <td>{l.type === 'PRODUCT' ? <a href={`#/engineering/products/${l.componentProductId}`}>{l.code}</a> : l.code} · {l.name}
                    {l.type === 'PRODUCT' && <div className="inline-note">{l.componentRevision ? `Rev ${l.componentRevision}` : 'No released BOM'}</div>}</td>
                  <td>{l.firmwareVersion ? <>{l.firmwareVersion} {l.firmwareStatus !== 'RELEASED' && <Tag map={FW_STATUS} status={l.firmwareStatus!} />}</> : ''}</td>
                  <td className="num">{l.quantity} {l.unit}</td><td>{l.reference ?? ''}</td>
                  <td className="num">{cost(l.unitCost)}</td><td className="num">{cost(l.extendedCost)}</td><td>{l.notes ?? ''}</td>
                </tr>
              ))}
            </tbody>
            <tfoot><tr><td colSpan={6}>Cost of one unit{d.data.costComplete ? '' : ' (incomplete: some parts have no cost yet)'}</td><td className="num"><strong>{money(d.data.unitCost)}</strong></td><td /></tr></tfoot>
          </table>
        </div>
      )}
      {!editing && lines.length > 0 && <ExplodeView revisionId={revisionId} />}
    </>
  );
}

function BomEditor({ productId, revisionId, lines, notes, entityId, onClose, onSaved }: {
  productId: string; revisionId: string; lines: BomLine[]; notes: string; entityId: string; onClose: () => void; onSaved: () => void;
}) {
  const { api } = useSession();
  const items = useLoad(() => api.get<Item[]>('/api/v1/inventory/items'), []);
  const products = useLoad(() => api.get<Product[]>(`/api/v1/engineering/products?entityId=${entityId}`), [entityId]);
  const firmware = useLoad(() => api.get<FirmwareRelease[]>(`/api/v1/engineering/firmware?entityId=${entityId}`), [entityId]);
  const [rows, setRows] = useState<EditLine[]>(() => lines.map(toEdit));
  const [revNotes, setRevNotes] = useState(notes);
  const [error, setError] = useState<string | null>(null);
  const blank: EditLine = { type: 'ITEM', itemId: '', componentProductId: '', firmwareReleaseId: '', quantity: '1', reference: '', notes: '' };
  const update = (i: number, patch: Partial<EditLine>) => setRows(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  const move = (i: number, by: number) => {
    const j = i + by;
    if (j < 0 || j >= rows.length) return;
    const copy = [...rows];
    [copy[i], copy[j]] = [copy[j], copy[i]];
    setRows(copy);
  };
  async function save(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put(`/api/v1/engineering/products/revisions/${revisionId}/lines`, {
        notes: revNotes,
        lines: rows.map((r) => ({
          itemId: r.type === 'ITEM' ? r.itemId || null : null,
          componentProductId: r.type === 'PRODUCT' ? r.componentProductId || null : null,
          firmwareReleaseId: r.type === 'PRODUCT' ? r.firmwareReleaseId || null : null,
          quantity: r.quantity, reference: r.reference || null, notes: r.notes || null,
        })),
      });
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const productList = (products.data ?? []).filter((p) => p.id !== productId && p.lifecycle !== 'OBSOLETE');
  return (
    <form onSubmit={save} className="panel">
      <div className="scroll-x">
        <table className="compact">
          <thead><tr><th>Type</th><th>Component</th><th>Firmware version</th><th className="num">Qty</th><th>Reference</th><th>Notes</th><th /></tr></thead>
          <tbody>
            {rows.map((r, i) => {
              const comp = productList.find((p) => p.id === r.componentProductId);
              const versions = (firmware.data ?? []).filter((f) => f.productId === r.componentProductId && f.status !== 'WITHDRAWN');
              return (
                <tr key={i}>
                  <td><select value={r.type} onChange={(e) => update(i, { type: e.target.value as EditLine['type'], firmwareReleaseId: '' })}><option value="ITEM">Part</option><option value="PRODUCT">Product</option></select></td>
                  <td>
                    {r.type === 'ITEM' ? (
                      <select value={r.itemId} onChange={(e) => update(i, { itemId: e.target.value })} required>
                        <option value="">Choose a part…</option>
                        {(items.data ?? []).filter((it) => it.isActive || it.id === r.itemId).map((it) => <option key={it.id} value={it.id}>{it.code} · {it.name}</option>)}
                      </select>
                    ) : (
                      <select value={r.componentProductId} onChange={(e) => update(i, { componentProductId: e.target.value, firmwareReleaseId: '' })} required>
                        <option value="">Choose a product…</option>
                        {productList.map((p) => <option key={p.id} value={p.id}>{p.code} · {p.name} ({label(KINDS, p.kind).toLowerCase()})</option>)}
                      </select>
                    )}
                  </td>
                  <td>
                    {r.type === 'PRODUCT' && comp?.kind === 'FIRMWARE' && (
                      <select value={r.firmwareReleaseId} onChange={(e) => update(i, { firmwareReleaseId: e.target.value })}>
                        <option value="">Any (not pinned)</option>
                        {versions.map((f) => <option key={f.id} value={f.id}>{f.version}{f.status === 'DRAFT' ? ' (draft)' : ''}</option>)}
                      </select>
                    )}
                  </td>
                  <td><input className="num" inputMode="decimal" value={r.quantity} onChange={(e) => update(i, { quantity: e.target.value })} style={{ width: '6rem' }} required /></td>
                  <td><input value={r.reference} onChange={(e) => update(i, { reference: e.target.value })} placeholder="e.g. R1, R4" /></td>
                  <td><input value={r.notes} onChange={(e) => update(i, { notes: e.target.value })} /></td>
                  <td className="nowrap">
                    <button type="button" className="link" onClick={() => move(i, -1)} aria-label="Move up">↑</button>
                    <button type="button" className="link" onClick={() => move(i, 1)} aria-label="Move down">↓</button>
                    <button type="button" className="link" onClick={() => setRows(rows.filter((_, j) => j !== i))}>Remove</button>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <p><button type="button" className="link" onClick={() => setRows([...rows, blank])}>Add a line</button></p>
      <label>Revision notes<input value={revNotes} onChange={(e) => setRevNotes(e.target.value)} placeholder="What this revision changes" /></label>
      <ErrorText error={error} />
      <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">Save BOM</button></div>
    </form>
  );
}

function ExplodeView({ revisionId }: { revisionId: string }) {
  const { api } = useSession();
  const [qty, setQty] = useState('1');
  const [shown, setShown] = useState(false);
  const x = useLoad(() => (shown ? api.get<Explosion>(`/api/v1/engineering/products/revisions/${revisionId}/explode?quantity=${Number(qty) > 0 ? qty : 1}`) : undefined), [revisionId, qty, shown]);
  return (
    <>
      <h4 className="group-title">All levels and parts needed
        {!shown && <button className="link" onClick={() => setShown(true)}>Show</button>}
      </h4>
      {shown && (
        <>
          <label className="inline">Units to build <input inputMode="numeric" value={qty} onChange={(e) => setQty(e.target.value.replace(/[^0-9.]/g, ''))} style={{ width: '5rem' }} /></label>
          <ErrorText error={x.error} />
          {x.data && (
            <>
              <table className="compact">
                <thead><tr><th>Level</th><th>Component</th><th className="num">Per parent</th><th className="num">Per unit</th><th className="num">Cost</th><th /></tr></thead>
                <tbody>
                  {x.data.nodes.map((n) => (
                    <tr key={n.path}>
                      <td>{n.path}</td>
                      <td style={{ paddingLeft: `${(n.level - 1) * 1.2 + 0.5}rem` }}>{n.type === 'PRODUCT' ? <strong>{n.code}</strong> : n.code} · {n.name}{n.revision ? ` (Rev ${n.revision})` : ''}{n.firmwareVersion ? ` · fw ${n.firmwareVersion}` : ''}</td>
                      <td className="num">{n.quantityPer}</td><td className="num">{n.totalPerUnit} {n.unit}</td><td className="num">{cost(n.extendedCost)}</td>
                      <td>{n.warning && <span className="tag tone-warn">{n.warning}</span>}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              <h4 className="group-title">Parts to build {qty || 1}</h4>
              <table className="compact">
                <thead><tr><th>Part</th><th className="num">Per unit</th><th className="num">Needed</th><th className="num">In stock</th><th className="num">Short</th></tr></thead>
                <tbody>
                  {x.data.needs.map((n) => (
                    <tr key={n.itemId}><td>{n.code} · {n.name}</td><td className="num">{n.perUnit}</td><td className="num">{n.required} {n.unit}</td><td className="num">{n.onHand}</td>
                      <td className="num">{Number(n.shortage) > 0 ? <span className="tag tone-bad">{n.shortage}</span> : ''}</td></tr>
                  ))}
                </tbody>
              </table>
            </>
          )}
        </>
      )}
    </>
  );
}
