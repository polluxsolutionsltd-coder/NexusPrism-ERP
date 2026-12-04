import { useEffect, useRef, useState, type FormEvent, type PointerEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { today } from '../../format';
import { DocumentActions } from '../../components/DocumentActions';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { label } from './types';
import { CERT_KINDS, type CertHeader, type Handover as HandoverData, type HandoverHeader } from './buildTypes';

const go = (projectId: string, id?: string) => (window.location.hash = `#/projects/projects/${projectId}/handover${id ? `/${id}` : ''}`);

/** Digital handover: the scope, open snags and issued certificates, signed for by the customer. */
export function Handover({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const [route] = useRoute();
  const open = route[4];
  const list = useLoad(() => api.get<HandoverHeader[]>(`/api/v1/projects/${projectId}/handovers`), [projectId]);
  const [form, setForm] = useState<HandoverData | 'new' | null>(null);
  const manage = can('projects.manage');
  if (list.error) return <ErrorText error={list.error} />;
  if (!list.data) return <Loading />;
  return (
    <>
      <div className="doc-toolbar">{manage && !form && <button onClick={() => { go(projectId); setForm('new'); }}>New handover</button>}</div>
      {form && (
        <HandoverForm projectId={projectId} handover={form === 'new' ? undefined : form} onClose={() => setForm(null)}
          onSaved={(id) => { setForm(null); list.reload(); go(projectId, id); }} />
      )}
      {open && !form && <HandoverDetail projectId={projectId} id={open} onEdit={setForm} onChanged={list.reload} />}
      {list.data.length === 0 ? <Empty>No handovers yet. A handover lists the work done, open snags and the issued certificates, and the customer signs for it on screen.</Empty> : (
        <table className="clickable">
          <thead><tr><th>Number</th><th>Date</th><th>Scope</th><th>Recipient</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((h) => (
              <tr key={h.id} onClick={() => { setForm(null); go(projectId, h.id); }} className={h.id === open ? 'selected' : ''}>
                <td>{h.number}</td><td>{h.handoverDate ?? ''}</td><td>{h.scope.split('\n')[0]}</td><td>{h.recipientName ?? ''}</td><td><StatusTag status={h.status} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function HandoverDetail({ projectId, id, onEdit, onChanged }: { projectId: string; id: string; onEdit: (h: HandoverData) => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const base = `/api/v1/projects/${projectId}/handovers/${id}`;
  const ho = useLoad(() => api.get<HandoverData>(base), [id]);
  const [signing, setSigning] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const h = ho.data?.header;
  return (
    <Panel title={h ? `Handover ${h.number}` : 'Handover'} onClose={() => go(projectId)}>
      <ErrorText error={error ?? ho.error} />
      {ho.data && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/handovers/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Status</span><StatusTag status={h.status} /></div>
            {h.handoverDate && <div><span>Handover date</span>{h.handoverDate}</div>}
            {h.warrantyUntil && <div><span>Warranty until</span>{h.warrantyUntil}</div>}
            {h.recipientName && <div><span>{h.status === 'SIGNED' ? 'Signed by' : 'Recipient'}</span>{h.recipientName}{h.recipientTitle && `, ${h.recipientTitle}`}</div>}
            {h.signedAt && <div><span>Signed</span>{new Date(h.signedAt).toLocaleString()}</div>}
            {h.witnessedByName && <div><span>Witnessed by</span>{h.witnessedByName}</div>}
          </div>
          <h4 className="group-title">Scope</h4>
          <p className="pre">{h.scope}</p>
          {h.snags && <><h4 className="group-title">Open snags</h4><ul className="plain">{h.snags.split('\n').filter((s) => s.trim()).map((s, i) => <li key={i}>{s}</li>)}</ul></>}
          <h4 className="group-title">Certificates</h4>
          {ho.data.certificates.length === 0 ? <p className="inline-note">None attached.</p> : (
            <ul className="plain">
              {ho.data.certificates.map((c) => (
                <li key={c.id}><a href={`#/projects/projects/${projectId}/certificates/${c.id}`}>{c.number}</a> · {label(CERT_KINDS, c.kind)} · {c.title} {c.result && <StatusTag status={c.result} />}</li>
              ))}
            </ul>
          )}
          {h.status === 'DRAFT' && signing && (
            <SignForm handover={h} onCancel={() => setSigning(false)}
              onSign={async (body) => {
                setError(null);
                await api.post(`${base}/sign`, body);
                setSigning(false);
                ho.reload();
                onChanged();
              }} />
          )}
          {h.status === 'SIGNED' && can('service.manage') && (
            <div className="form-actions">
              {notice && <p className="success">{notice}</p>}
              <button className="secondary" onClick={async () => {
                setError(null);
                try {
                  const res = await api.post<{ added: number; alreadyListed: number }>('/api/v1/service/assets/from-handover', { handoverId: id });
                  setNotice(res.added === 0
                    ? 'Everything in this handover is already in the installed base.'
                    : `${res.added} assets added to the installed base${res.alreadyListed ? ` (${res.alreadyListed} were already there)` : ''}. See Service > Installed base.`);
                } catch (err) { setError((err as Error).message); }
              }}>Add to installed base</button>
            </div>
          )}
          {h.status === 'DRAFT' && can('projects.manage') && !signing && (
            <div className="form-actions">
              <button className="secondary" onClick={async () => {
                if (!confirm('Delete this draft handover?')) return;
                try { await api.del(base); onChanged(); go(projectId); } catch (err) { setError((err as Error).message); }
              }}>Delete</button>
              <button className="secondary" onClick={() => onEdit(ho.data!)}>Edit</button>
              <button onClick={() => setSigning(true)}>Sign for handover</button>
            </div>
          )}
        </>
      )}
    </Panel>
  );
}

/** A pad the customer signs on with a finger, stylus or mouse; it is sent as a PNG. */
function SignForm({ handover, onSign, onCancel }: {
  handover: HandoverHeader; onSign: (body: { recipientName: string; recipientTitle: string | null; signature: string }) => Promise<void>; onCancel: () => void;
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const last = useRef<{ x: number; y: number } | null>(null);
  const [inked, setInked] = useState(false);
  const [name, setName] = useState(handover.recipientName ?? '');
  const [title, setTitle] = useState(handover.recipientTitle ?? '');
  const [agree, setAgree] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    const c = canvas.current!;
    const ratio = window.devicePixelRatio || 1;
    c.width = c.clientWidth * ratio;
    c.height = c.clientHeight * ratio;
    const g = c.getContext('2d')!;
    g.scale(ratio, ratio);
    g.lineWidth = 2.2;
    g.lineCap = 'round';
    g.lineJoin = 'round';
    g.strokeStyle = '#111';
  }, []);

  const point = (e: PointerEvent<HTMLCanvasElement>) => {
    const r = e.currentTarget.getBoundingClientRect();
    return { x: e.clientX - r.left, y: e.clientY - r.top };
  };
  function down(e: PointerEvent<HTMLCanvasElement>) {
    e.currentTarget.setPointerCapture(e.pointerId);
    last.current = point(e);
  }
  function move(e: PointerEvent<HTMLCanvasElement>) {
    if (!last.current) return;
    const p = point(e);
    const g = e.currentTarget.getContext('2d')!;
    g.beginPath();
    g.moveTo(last.current.x, last.current.y);
    g.lineTo(p.x, p.y);
    g.stroke();
    last.current = p;
    setInked(true);
  }
  function clear() {
    const c = canvas.current!;
    c.getContext('2d')!.clearRect(0, 0, c.width, c.height);
    setInked(false);
  }
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await onSign({ recipientName: name.trim(), recipientTitle: title.trim() || null, signature: canvas.current!.toDataURL('image/png') });
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <form onSubmit={submit} className="grid-form sign-form">
      <label>Signed by<input value={name} onChange={(e) => setName(e.target.value)} required /></label>
      <label>Position<input value={title} onChange={(e) => setTitle(e.target.value)} placeholder="e.g. ICT Manager" /></label>
      <div className="full">
        <canvas ref={canvas} className="signature-pad" aria-label="Signature pad"
          onPointerDown={down} onPointerMove={move} onPointerUp={() => (last.current = null)} onPointerLeave={() => (last.current = null)} />
        <div className="actions"><span className="inline-note">Sign above with a finger, stylus or mouse.</span><button type="button" className="link" onClick={clear}>Clear</button></div>
      </div>
      <label className="check full"><input type="checkbox" checked={agree} onChange={(e) => setAgree(e.target.checked)} />
        I accept the work described, subject to the open snags listed.</label>
      <ErrorText error={error} />
      <div className="form-actions">
        <button type="button" className="secondary" onClick={onCancel}>Cancel</button>
        <button type="submit" disabled={!inked || !agree || !name.trim() || busy}>{busy ? 'Signing…' : 'Sign and lock'}</button>
      </div>
    </form>
  );
}

function HandoverForm({ projectId, handover, onClose, onSaved }: { projectId: string; handover?: HandoverData; onClose: () => void; onSaved: (id: string) => void }) {
  const { api } = useSession();
  const h = handover?.header;
  const certs = useLoad(() => api.get<CertHeader[]>(`/api/v1/projects/${projectId}/certificates`), [projectId]);
  const [f, setF] = useState({
    handoverDate: h?.handoverDate ?? today(), scope: h?.scope ?? '', snags: h?.snags ?? '', warrantyUntil: h?.warrantyUntil ?? '',
    recipientName: h?.recipientName ?? '', recipientTitle: h?.recipientTitle ?? '', recipientEmail: h?.recipientEmail ?? '',
  });
  const [picked, setPicked] = useState<Set<string>>(new Set(handover?.certificates.map((c) => c.id) ?? []));
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const issued = (certs.data ?? []).filter((c) => c.status === 'ISSUED');
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const n = (v: string) => (v.trim() === '' ? null : v.trim());
    const body = {
      handoverDate: n(f.handoverDate), scope: f.scope, snags: n(f.snags), warrantyUntil: n(f.warrantyUntil),
      recipientName: n(f.recipientName), recipientTitle: n(f.recipientTitle), recipientEmail: n(f.recipientEmail), certificateIds: [...picked],
    };
    try {
      const saved = h
        ? await api.put<HandoverData>(`/api/v1/projects/${projectId}/handovers/${h.id}`, body)
        : await api.post<HandoverData>(`/api/v1/projects/${projectId}/handovers`, body);
      onSaved(saved.header.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={h ? `Edit ${h.number}` : 'New handover'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Handover date<input type="date" value={f.handoverDate} onChange={set('handoverDate')} /></label>
        <label>Warranty until<input type="date" value={f.warrantyUntil} onChange={set('warrantyUntil')} /></label>
        <label>Recipient<input value={f.recipientName} onChange={set('recipientName')} /></label>
        <label>Position<input value={f.recipientTitle} onChange={set('recipientTitle')} /></label>
        <label>Email<input type="email" value={f.recipientEmail} onChange={set('recipientEmail')} /></label>
        <label className="full">Scope of work handed over<textarea rows={3} value={f.scope} onChange={set('scope')} required /></label>
        <label className="full">Open snags, one per line<textarea rows={3} value={f.snags} onChange={set('snags')} /></label>
        <div className="full">
          <h4 className="group-title">Certificates in the handover pack</h4>
          {!certs.data ? <Loading /> : issued.length === 0 ? <p className="inline-note">No issued certificates yet. Issue test certificates first to include them.</p> : issued.map((c) => (
            <label key={c.id} className="check">
              <input type="checkbox" checked={picked.has(c.id)} onChange={(e) => {
                const next = new Set(picked);
                if (e.target.checked) next.add(c.id);
                else next.delete(c.id);
                setPicked(next);
              }} />
              {c.number} · {c.title} {c.result && <StatusTag status={c.result} />}
            </label>
          ))}
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save draft</button></div>
      </form>
    </Panel>
  );
}
