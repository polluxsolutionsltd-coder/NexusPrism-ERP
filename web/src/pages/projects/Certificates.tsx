import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad, useRoute } from '../../hooks';
import { today } from '../../format';
import { DocumentActions } from '../../components/DocumentActions';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { label } from './types';
import { CERT_KINDS, type CertHeader, type Certificate, type CertResult, type Link } from './buildTypes';

const go = (projectId: string, id?: string) => (window.location.hash = `#/projects/projects/${projectId}/certificates${id ? `/${id}` : ''}`);

/** Cable test, calibration and commissioning certificates for a project. */
export function Certificates({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const [route] = useRoute();
  const open = route[4];
  const list = useLoad(() => api.get<CertHeader[]>(`/api/v1/projects/${projectId}/certificates`), [projectId]);
  const [form, setForm] = useState<Certificate | 'new' | null>(null);
  const manage = can('projects.manage');
  if (list.error) return <ErrorText error={list.error} />;
  if (!list.data) return <Loading />;
  return (
    <>
      <div className="doc-toolbar">{manage && !form && <button onClick={() => { go(projectId); setForm('new'); }}>New certificate</button>}</div>
      {form && (
        <CertificateForm projectId={projectId} cert={form === 'new' ? undefined : form} onClose={() => setForm(null)}
          onSaved={(id) => { setForm(null); list.reload(); go(projectId, id); }} />
      )}
      {open && !form && <CertificateDetail projectId={projectId} id={open} onEdit={setForm} onChanged={list.reload} />}
      {list.data.length === 0 ? <Empty>No certificates yet. Record cable tests, instrument calibrations and commissioning results here, then issue them for the handover pack.</Empty> : (
        <div className="scroll-x">
          <table className="clickable">
            <thead><tr><th>Number</th><th>Kind</th><th>Title</th><th>Tested</th><th>By</th><th className="num">Points</th><th>Result</th><th>Status</th></tr></thead>
            <tbody>
              {list.data.map((c) => (
                <tr key={c.id} onClick={() => { setForm(null); go(projectId, c.id); }} className={c.id === open ? 'selected' : ''}>
                  <td>{c.number}</td><td>{label(CERT_KINDS, c.kind)}</td><td>{c.title}{c.subject && <div className="inline-note">{c.subject}</div>}</td>
                  <td>{c.testedOn}</td><td>{c.testedBy}</td>
                  <td className="num">{c.points}{c.failures > 0 && <span className="tag tone-warn"> {c.failures} failed</span>}</td>
                  <td>{c.status === 'ISSUED' && c.result ? <StatusTag status={c.result} /> : ''}</td><td><StatusTag status={c.status} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </>
  );
}

const show = (v: number | null | undefined, unit?: string | null) => (v == null ? '' : `${v}${unit ? ` ${unit}` : ''}`);

function CertificateDetail({ projectId, id, onEdit, onChanged }: { projectId: string; id: string; onEdit: (c: Certificate) => void; onChanged: () => void }) {
  const { api, can } = useSession();
  const base = `/api/v1/projects/${projectId}/certificates/${id}`;
  const cert = useLoad(() => api.get<Certificate>(base), [id]);
  const [error, setError] = useState<string | null>(null);
  async function act(fn: () => Promise<unknown>) {
    setError(null);
    try {
      await fn();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const h = cert.data?.header;
  const cable = h?.kind === 'CABLE_TEST';
  return (
    <Panel title={h ? `${label(CERT_KINDS, h.kind)} certificate ${h.number}` : 'Certificate'} onClose={() => go(projectId)}>
      <ErrorText error={error ?? cert.error} />
      {cert.data && h && (
        <>
          <div className="doc-toolbar"><DocumentActions path={`/api/v1/documents/certificates/${id}.pdf`} number={h.number} /></div>
          <div className="detail-grid">
            <div><span>Title</span>{h.title}</div>
            {h.subject && <div><span>{cable ? 'Installation' : 'Item tested'}</span>{h.subject}</div>}
            {h.standard && <div><span>Standard</span>{h.standard}</div>}
            {h.instrument && <div><span>Instrument</span>{h.instrument}{h.instrumentSerial && ` · ${h.instrumentSerial}`}</div>}
            {h.instrumentCalibratedUntil && <div><span>Instrument calibrated until</span>{h.instrumentCalibratedUntil}</div>}
            <div><span>Tested</span>{h.testedOn} by {h.testedBy}</div>
            <div><span>Status</span><StatusTag status={h.status} /></div>
            {h.status === 'ISSUED' && <div><span>Result</span><StatusTag status={h.result ?? ''} /></div>}
            {h.issuedByName && <div><span>Issued by</span>{h.issuedByName}</div>}
          </div>
          {cert.data.results.length === 0 ? <Empty>No results recorded yet.</Empty> : (
            <div className="scroll-x">
              <table>
                <thead>
                  {cable
                    ? <tr><th>Link</th><th className="num">Length (m)</th><th className="num">Worst margin (dB)</th><th>Result</th><th>Remark</th></tr>
                    : <tr><th>Test point</th><th className="num">Reference</th><th className="num">As found</th><th className="num">As left</th><th className="num">Tolerance</th><th>Result</th><th>Remark</th></tr>}
                </thead>
                <tbody>
                  {cert.data.results.map((r) => (
                    <tr key={r.lineNo}>
                      {cable ? (
                        <><td>{r.linkLabel ?? r.point}</td><td className="num">{show(r.lengthM)}</td><td className="num">{show(r.marginDb)}</td></>
                      ) : (
                        <><td>{r.point}</td><td className="num">{show(r.reference, r.unit)}</td><td className="num">{show(r.asFound, r.unit)}</td>
                          <td className="num">{show(r.asLeft, r.unit)}</td><td className="num">{r.tolerance == null ? '' : `± ${show(r.tolerance, r.unit)}`}</td></>
                      )}
                      <td><StatusTag status={r.passed ? 'PASS' : 'FAIL'} /></td><td>{r.remark ?? ''}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {h.notes && <p className="inline-note">{h.notes}</p>}
          <div className="form-actions">
            {h.status === 'DRAFT' && can('projects.manage') && (
              <>
                <button className="secondary" onClick={() => confirm('Delete this draft certificate?') && act(async () => { await api.del(base); go(projectId); })}>Delete</button>
                <button className="secondary" onClick={() => onEdit(cert.data!)}>Edit</button>
              </>
            )}
            {h.status === 'DRAFT' && can('projects.approve') && (
              <button onClick={() => confirm('Issue this certificate? It cannot be changed afterwards.') && act(async () => { await api.post(`${base}/issue`); cert.reload(); })}>Issue certificate</button>
            )}
          </div>
        </>
      )}
    </Panel>
  );
}

type Row = Record<'linkId' | 'linkLabel' | 'point' | 'reference' | 'asFound' | 'asLeft' | 'tolerance' | 'unit' | 'lengthM' | 'marginDb' | 'passed' | 'remark', string>;
const str = (v: unknown) => (v == null ? '' : String(v));
const toRow = (r: CertResult): Row => ({
  linkId: str(r.linkId), linkLabel: str(r.linkLabel), point: str(r.point), reference: str(r.reference), asFound: str(r.asFound),
  asLeft: str(r.asLeft), tolerance: str(r.tolerance), unit: str(r.unit), lengthM: str(r.lengthM), marginDb: str(r.marginDb),
  passed: r.passed ? 'yes' : 'no', remark: str(r.remark),
});
const blank = (unit = ''): Row => ({ linkId: '', linkLabel: '', point: '', reference: '', asFound: '', asLeft: '', tolerance: '', unit, lengthM: '', marginDb: '', passed: '', remark: '' });

function CertificateForm({ projectId, cert, onClose, onSaved }: { projectId: string; cert?: Certificate; onClose: () => void; onSaved: (id: string) => void }) {
  const { api } = useSession();
  const h = cert?.header;
  const [f, setF] = useState({
    kind: h?.kind ?? 'CABLE_TEST', title: h?.title ?? '', subject: h?.subject ?? '', standard: h?.standard ?? '',
    instrument: h?.instrument ?? '', instrumentSerial: h?.instrumentSerial ?? '', instrumentCalibratedUntil: h?.instrumentCalibratedUntil ?? '',
    testedOn: h?.testedOn ?? today(), testedBy: h?.testedBy ?? '', notes: h?.notes ?? '',
  });
  const [rows, setRows] = useState<Row[]>(cert ? cert.results.map(toRow) : []);
  const [error, setError] = useState<string | null>(null);
  const cable = f.kind === 'CABLE_TEST';
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const setRow = (i: number, k: keyof Row, v: string) => setRows(rows.map((r, j) => (j === i ? { ...r, [k]: v } : r)));

  async function addInstalled() {
    setError(null);
    try {
      const links = await api.get<Link[]>(`/api/v1/projects/${projectId}/build/links`);
      const have = new Set(rows.map((r) => r.linkId));
      const add = links.filter((l) => (l.status === 'INSTALLED' || l.status === 'FAILED') && !have.has(l.id));
      if (add.length === 0) setError('No installed links are waiting for a test. Mark links installed on the port schedule first.');
      setRows([...rows.filter((r) => r.linkId || r.point), ...add.map((l) => ({ ...blank(), linkId: l.id, linkLabel: l.label, lengthM: str(l.lengthM) }))]);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const n = (v: string) => (v.trim() === '' ? null : v.trim());
    const body = {
      ...f, subject: n(f.subject), standard: n(f.standard), instrument: n(f.instrument), instrumentSerial: n(f.instrumentSerial),
      instrumentCalibratedUntil: n(f.instrumentCalibratedUntil), notes: n(f.notes),
      results: rows.filter((r) => r.linkId || r.point.trim()).map((r) => ({
        linkId: r.linkId || null, point: n(r.point), reference: n(r.reference), asFound: n(r.asFound), asLeft: n(r.asLeft),
        tolerance: n(r.tolerance), unit: n(r.unit), lengthM: n(r.lengthM), marginDb: n(r.marginDb),
        passed: r.passed === 'yes' ? true : r.passed === 'no' ? false : null, remark: n(r.remark),
      })),
    };
    try {
      const saved = h
        ? await api.put<Certificate>(`/api/v1/projects/${projectId}/certificates/${h.id}`, body)
        : await api.post<Certificate>(`/api/v1/projects/${projectId}/certificates`, body);
      onSaved(saved.header.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const passCell = (r: Row, i: number, hint: string) => (
    <td>
      <select value={r.passed} onChange={(e) => setRow(i, 'passed', e.target.value)} title={hint}>
        <option value="">Work it out</option><option value="yes">Pass</option><option value="no">Fail</option>
      </select>
    </td>
  );

  return (
    <Panel title={h ? `Edit ${h.number}` : 'New certificate'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label>Kind
          <select value={f.kind} onChange={set('kind')} disabled={rows.length > 0 && !!h}>
            {CERT_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label className="wide">Title<input value={f.title} onChange={set('title')} placeholder={cable ? 'e.g. Cat6A permanent links, floor 2' : 'e.g. Weighbridge calibration'} required /></label>
        <label className="wide">{cable ? 'Installation' : 'Item tested'}<input value={f.subject} onChange={set('subject')} placeholder={cable ? 'e.g. Floor 2 horizontal cabling' : 'e.g. Weighbridge WB-2, 60 t'} /></label>
        <label>Standard<input value={f.standard} onChange={set('standard')} placeholder={cable ? 'e.g. ISO/IEC 11801 Class EA' : 'e.g. OIML R76'} /></label>
        <label>Instrument<input value={f.instrument} onChange={set('instrument')} placeholder={cable ? 'e.g. Fluke DSX-8000' : 'e.g. Test weights set'} /></label>
        <label>Instrument serial<input value={f.instrumentSerial} onChange={set('instrumentSerial')} /></label>
        <label>Instrument calibrated until<input type="date" value={f.instrumentCalibratedUntil} onChange={set('instrumentCalibratedUntil')} /></label>
        <label>Tested on<input type="date" value={f.testedOn} onChange={set('testedOn')} required /></label>
        <label>Tested by<input value={f.testedBy} onChange={set('testedBy')} required /></label>
        <label className="full">Notes<input value={f.notes} onChange={set('notes')} /></label>

        <div className="full">
          <h4 className="group-title">Results</h4>
          {rows.length > 0 && (
            <div className="scroll-x">
              <table className="lines">
                <thead>
                  {cable
                    ? <tr><th>Link or point</th><th>Length (m)</th><th>Worst margin (dB)</th><th>Result</th><th>Remark</th><th /></tr>
                    : <tr><th>Test point</th><th>Reference</th><th>As found</th><th>As left</th><th>Tolerance (±)</th><th>Unit</th><th>Result</th><th>Remark</th><th /></tr>}
                </thead>
                <tbody>
                  {rows.map((r, i) => (
                    <tr key={i}>
                      {cable ? (
                        <>
                          <td>{r.linkId ? r.linkLabel : <input value={r.point} onChange={(e) => setRow(i, 'point', e.target.value)} placeholder="e.g. Backbone F1" />}</td>
                          <td><input className="num" type="number" step="0.1" value={r.lengthM} onChange={(e) => setRow(i, 'lengthM', e.target.value)} /></td>
                          <td><input className="num" type="number" step="0.1" value={r.marginDb} onChange={(e) => setRow(i, 'marginDb', e.target.value)} /></td>
                          {passCell(r, i, 'Left blank, a link passes when its worst margin is 0 dB or more')}
                        </>
                      ) : (
                        <>
                          <td><input value={r.point} onChange={(e) => setRow(i, 'point', e.target.value)} placeholder="e.g. 20 t" /></td>
                          <td><input className="num" type="number" step="any" value={r.reference} onChange={(e) => setRow(i, 'reference', e.target.value)} /></td>
                          <td><input className="num" type="number" step="any" value={r.asFound} onChange={(e) => setRow(i, 'asFound', e.target.value)} /></td>
                          <td><input className="num" type="number" step="any" value={r.asLeft} onChange={(e) => setRow(i, 'asLeft', e.target.value)} /></td>
                          <td><input className="num" type="number" step="any" min={0} value={r.tolerance} onChange={(e) => setRow(i, 'tolerance', e.target.value)} /></td>
                          <td><input value={r.unit} onChange={(e) => setRow(i, 'unit', e.target.value)} /></td>
                          {passCell(r, i, 'Left blank, a point passes when the as-left reading is within the tolerance of the reference')}
                        </>
                      )}
                      <td><input value={r.remark} onChange={(e) => setRow(i, 'remark', e.target.value)} /></td>
                      <td><button type="button" className="link" onClick={() => setRows(rows.filter((_, j) => j !== i))}>Remove</button></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <div className="actions">
            {cable && <button type="button" className="secondary" onClick={addInstalled}>Add installed links</button>}
            <button type="button" className="secondary" onClick={() => setRows([...rows, blank(rows[rows.length - 1]?.unit ?? '')])}>Add {cable ? 'a point' : 'a test point'}</button>
          </div>
          <p className="inline-note">
            {cable
              ? 'Enter each link\'s length and worst-case margin from the tester. A link passes at 0 dB margin or more unless you set the result.'
              : 'Enter the reference and readings. A point passes when the as-left reading is within the tolerance of the reference, unless you set the result.'}
          </p>
        </div>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save draft</button></div>
      </form>
    </Panel>
  );
}
