import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, Tabs } from '../../components/ui';
import { Attachments } from '../../components/Attachments';
import { Tag } from './Products';
import { CHANGE_STATUS, DISPOSITIONS, label, type Change, type ChangeDetail, type Product } from './types';

const go = (id?: string) => (window.location.hash = `#/engineering/changes${id ? `/${id}` : ''}`);

export function Changes({ id }: { id?: string }) {
  const { api, entity } = useSession();
  const [view, setView] = useState('OPEN');
  const list = useLoad(() => api.get<Change[]>(`/api/v1/engineering/changes?entityId=${entity!.id}`), [entity!.id]);
  if (id) return <ChangeView id={id} onChanged={list.reload} />;
  const rows = (list.data ?? []).filter((c) => view === 'ALL' || ['DRAFT', 'SUBMITTED', 'APPROVED'].includes(c.status));
  return (
    <>
      <PageHeader title={`Change orders · ${entity!.name}`} />
      <p className="muted small">A change order proposes a new BOM revision. Someone who approves engineering changes, other than the person who raised it, approves it; implementing it releases the new revision. Raise one from a product's page.</p>
      <Tabs tabs={[['OPEN', 'Open'], ['ALL', 'All']]} active={view} onSelect={setView} />
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : rows.length === 0 ? <Empty>No change orders here.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Product</th><th>Title</th><th>Revision</th><th>Priority</th><th>Raised by</th><th>Status</th></tr></thead>
            <tbody>
              {rows.map((c) => (
                <tr key={c.id} onClick={() => go(c.id)}>
                  <td className="nowrap">{c.number}</td><td>{c.productCode}</td><td>{c.title}</td>
                  <td className="nowrap">{c.fromRevision ?? '–'} → {c.toRevision}</td>
                  <td>{c.priority === 'URGENT' ? <span className="tag tone-bad">Urgent</span> : c.priority.toLowerCase()}</td>
                  <td>{c.requestedByName ?? ''}</td><td><Tag map={CHANGE_STATUS} status={c.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

export function NewChangeForm({ product, change, onClose, onSaved }: { product: Product; change?: Change; onClose: () => void; onSaved: (c: ChangeDetail) => void }) {
  const { api } = useSession();
  const [f, setF] = useState({
    title: change?.title ?? '', reason: change?.reason ?? '', description: change?.description ?? '',
    priority: change?.priority ?? 'NORMAL', disposition: change?.disposition ?? 'NEXT_BUILD',
  });
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      const body = { ...f, productId: product.id };
      onSaved(change ? await api.put<ChangeDetail>(`/api/v1/engineering/changes/${change.id}`, body) : await api.post<ChangeDetail>('/api/v1/engineering/changes', body));
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={change ? `Edit ${change.number}` : `Change order for ${product.code}`} onClose={onClose}>
      {!change && <p className="muted small">A new draft revision is started from Rev {product.releasedRevision}. Edit its BOM, then submit the change for approval.</p>}
      <form className="grid-form" onSubmit={submit}>
        <label className="full">What changes<input value={f.title} onChange={set('title')} placeholder="e.g. Stronger board mounting" required /></label>
        <label className="full">Why<textarea rows={2} value={f.reason} onChange={set('reason')} placeholder="e.g. Boards crack on vibrating loaders" required /></label>
        <label className="full">Details<textarea rows={3} value={f.description} onChange={set('description')} /></label>
        <label>Priority<select value={f.priority} onChange={set('priority')}><option value="URGENT">Urgent</option><option value="NORMAL">Normal</option><option value="LOW">Low</option></select></label>
        <label className="wide">Units already built<select value={f.disposition} onChange={set('disposition')}>{DISPOSITIONS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="button" className="secondary" onClick={onClose}>Cancel</button><button type="submit">{change ? 'Save' : 'Raise change order'}</button></div>
      </form>
    </Panel>
  );
}

function ChangeView({ id, onChanged }: { id: string; onChanged: () => void }) {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<ChangeDetail>(`/api/v1/engineering/changes/${id}`), [id]);
  const product = useLoad(() => (d.data ? api.get<{ product: Product }>(`/api/v1/engineering/products/${d.data.change.productId}`) : undefined), [d.data?.change.productId]);
  const [editing, setEditing] = useState(false);
  const [note, setNote] = useState('');
  const [error, setError] = useState<string | null>(null);
  if (d.error) return <ErrorText error={d.error} />;
  if (!d.data) return <Loading />;
  const { change: c, impact: im, canDecide } = d.data;
  const manage = can('engineering.manage');
  async function act(path: string, body?: unknown, ask?: string) {
    if (ask && !confirm(ask)) return;
    setError(null);
    try {
      await api.post(`/api/v1/engineering/changes/${id}/${path}`, body);
      setNote('');
      d.reload();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const delta = im.unitCostBefore === null ? null : Number(im.unitCostAfter) - Number(im.unitCostBefore);
  return (
    <>
      <p><a href="#/engineering/changes">‹ All change orders</a></p>
      <PageHeader title={`${c.number} · ${c.title}`}><Tag map={CHANGE_STATUS} status={c.status} /></PageHeader>
      {editing && product.data && <NewChangeForm product={product.data.product} change={c} onClose={() => setEditing(false)} onSaved={() => { setEditing(false); d.reload(); }} />}
      <div className="detail-grid">
        <div><span>Product</span><a href={`#/engineering/products/${c.productId}`}>{c.productCode} · {c.productName}</a></div>
        <div><span>Revision</span>{c.fromRevision ?? 'none'} → <a href={`#/engineering/products/${c.productId}/${c.toRevisionId}`}>Rev {c.toRevision}</a></div>
        <div><span>Priority</span>{c.priority.toLowerCase()}</div>
        <div><span>Units already built</span>{label(DISPOSITIONS, c.disposition)}</div>
        <div><span>Raised by</span>{c.requestedByName ?? ''} · {c.createdAt.slice(0, 10)}</div>
        {c.decidedByName && <div><span>Decided by</span>{c.decidedByName} · {c.decidedAt?.slice(0, 10)}</div>}
      </div>
      <p><strong>Why:</strong> {c.reason}</p>
      {c.description && <p className="pre">{c.description}</p>}
      {c.decisionNote && <p className="inline-note">Note: {c.decisionNote}</p>}

      <h4 className="group-title">Impact</h4>
      {im.warnings.map((w) => <p key={w}><span className="tag tone-warn">{w}</span></p>)}
      <div className="detail-grid">
        <div><span>Cost per unit before</span>{im.unitCostBefore === null ? '—' : money(im.unitCostBefore)}</div>
        <div><span>Cost per unit after</span>{money(im.unitCostAfter)}{im.costComplete ? '' : ' (some parts have no cost)'}</div>
        {delta !== null && <div><span>Difference</span><span className={`tag tone-${delta > 0 ? 'bad' : 'good'}`}>{delta > 0 ? '+' : ''}{money(delta)}</span></div>}
        <div><span>Installed at customers</span>{im.installedUnits} unit(s), {im.installedCustomers} customer(s)</div>
        <div><span>Used in</span>{im.usedIn.length === 0 ? 'No other product' : im.usedIn.map((w) => `${w.code} Rev ${w.revision}`).join(', ')}</div>
      </div>
      {im.lines.length === 0 ? <p className="muted">Rev {c.toRevision} is the same as the released BOM so far. <a href={`#/engineering/products/${c.productId}/${c.toRevisionId}`}>Edit its BOM</a>.</p> : (
        <table className="compact">
          <thead><tr><th>Change</th><th>Component</th><th className="num">Qty before</th><th className="num">Qty after</th><th>Firmware</th><th>Reference</th><th className="num">In stock</th></tr></thead>
          <tbody>
            {im.lines.map((l, i) => (
              <tr key={i}>
                <td><span className={`tag tone-${l.change === 'ADDED' ? 'good' : l.change === 'REMOVED' ? 'bad' : 'info'}`}>{l.change.toLowerCase()}</span></td>
                <td>{l.code} · {l.name}</td><td className="num">{l.quantityBefore ?? ''}</td><td className="num">{l.quantityAfter ?? ''}</td>
                <td>{l.firmwareBefore !== l.firmwareAfter ? `${l.firmwareBefore ?? '–'} → ${l.firmwareAfter ?? '–'}` : l.firmwareAfter ?? ''}</td>
                <td>{l.referenceBefore !== l.referenceAfter ? `${l.referenceBefore ?? '–'} → ${l.referenceAfter ?? '–'}` : l.referenceAfter ?? ''}</td>
                <td className="num">{l.stockOnHand ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <ErrorText error={error} />
      <div className="form-actions" style={{ justifyContent: 'flex-start', flexWrap: 'wrap' }}>
        {c.status === 'DRAFT' && manage && <>
          <button className="secondary" onClick={() => setEditing(true)}>Edit details</button>
          <button className="secondary" onClick={() => (window.location.hash = `#/engineering/products/${c.productId}/${c.toRevisionId}`)}>Edit BOM of Rev {c.toRevision}</button>
          <button onClick={() => act('submit')}>Submit for approval</button>
        </>}
        {c.status === 'SUBMITTED' && canDecide && <>
          <input value={note} onChange={(e) => setNote(e.target.value)} placeholder="Note (needed to reject)" style={{ minWidth: '16rem' }} />
          <button onClick={() => act('approve', { note })}>Approve</button>
          <button className="secondary" onClick={() => act('reject', { note })}>Reject</button>
        </>}
        {c.status === 'SUBMITTED' && manage && <button className="secondary" onClick={() => act('return', { note }, 'Send this change back to draft so the BOM can be edited?')}>Back to draft</button>}
        {c.status === 'SUBMITTED' && !canDecide && can('engineering.approve') && <p className="muted small">You raised this change, so someone else must approve it.</p>}
        {c.status === 'APPROVED' && manage && <button onClick={() => act('implement', undefined, `Release Rev ${c.toRevision} of ${c.productCode}? Rev ${c.fromRevision ?? ''} will be superseded.`)}>Implement: release Rev {c.toRevision}</button>}
        {['DRAFT', 'SUBMITTED', 'APPROVED'].includes(c.status) && manage && <button className="secondary" onClick={() => act('cancel', undefined, `Cancel ${c.number}?`)}>Cancel change</button>}
      </div>
      <h4 className="group-title">Files</h4>
      <Attachments recordType="ENGINEERING_CHANGE" recordId={id} manage={manage} intro="Test results, marked-up drawings, supplier notices." />
    </>
  );
}
