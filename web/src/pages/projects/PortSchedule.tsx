import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { Empty, ErrorText, Loading, Panel, StatusTag } from '../../components/ui';
import { label } from './types';
import { MEDIA, type Build, type Link } from './buildTypes';

/** The port schedule: every link from a patch panel port to its outlet, and how far it has got. */
export function PortSchedule({ projectId }: { projectId: string }) {
  const { api, can } = useSession();
  const base = `/api/v1/projects/${projectId}/build`;
  const links = useLoad(() => api.get<Link[]>(`${base}/links`), [projectId]);
  const build = useLoad(() => api.get<Build>(base), [projectId]);
  const [form, setForm] = useState<'range' | 'one' | Link | null>(null);
  const [status, setStatus] = useState('');
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [error, setError] = useState<string | null>(null);
  const manage = can('projects.manage');
  if (links.error) return <ErrorText error={links.error} />;
  if (!links.data) return <Loading />;
  const shown = links.data.filter((l) => !status || l.status === status);
  const editable = (l: Link) => l.status === 'PLANNED' || l.status === 'INSTALLED';
  const pickable = shown.filter(editable);

  async function mark(to: 'INSTALLED' | 'PLANNED') {
    setError(null);
    try {
      await api.post(`${base}/links/status`, { ids: [...picked], status: to });
      setPicked(new Set());
      links.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  function toggle(id: string) {
    const next = new Set(picked);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    setPicked(next);
  }

  return (
    <>
      <div className="doc-toolbar">
        <select value={status} onChange={(e) => { setStatus(e.target.value); setPicked(new Set()); }}>
          <option value="">All links</option>
          {[['PLANNED', 'Planned'], ['INSTALLED', 'Installed'], ['PASSED', 'Passed'], ['FAILED', 'Failed']].map(([k, l]) => <option key={k} value={k}>{l}</option>)}
        </select>
        {manage && !form && <button className="secondary" onClick={() => setForm('one')}>Add link</button>}
        {manage && !form && <button onClick={() => setForm('range')}>Add a run of links</button>}
      </div>
      {form && (
        <LinkForm base={base} racks={build.data?.racks ?? []} link={typeof form === 'object' ? form : undefined} range={form === 'range'}
          onClose={() => setForm(null)} onSaved={() => { setForm(null); links.reload(); build.reload(); }} />
      )}
      <ErrorText error={error} />
      {manage && picked.size > 0 && (
        <div className="bulk-bar">
          {picked.size} selected
          <button onClick={() => mark('INSTALLED')}>Mark installed</button>
          <button className="secondary" onClick={() => mark('PLANNED')}>Back to planned</button>
        </div>
      )}
      {links.data.length === 0 ? <Empty>No links yet. Add a run of links, such as outlets 2A-01 to 2A-48 on patch panel PP1, to build the port schedule.</Empty> : (
        <div className="scroll-x">
          <table>
            <thead>
              <tr>
                {manage && <th><input type="checkbox" aria-label="Select all" checked={pickable.length > 0 && pickable.every((l) => picked.has(l.id))}
                  onChange={(e) => setPicked(e.target.checked ? new Set(pickable.map((l) => l.id)) : new Set())} /></th>}
                <th>Label</th><th>Rack</th><th>Panel</th><th>Port</th><th>Far end</th><th>Media</th><th className="num">Length (m)</th><th>Status</th><th>Certificate</th>{manage && <th />}
              </tr>
            </thead>
            <tbody>
              {shown.map((l) => (
                <tr key={l.id}>
                  {manage && <td>{editable(l) && <input type="checkbox" aria-label={`Select ${l.label}`} checked={picked.has(l.id)} onChange={() => toggle(l.id)} />}</td>}
                  <td>{l.label}</td><td>{l.rackCode ?? ''}</td><td>{l.panel ?? ''}</td><td>{l.port ?? ''}</td><td>{l.toLocation}</td>
                  <td>{label(MEDIA, l.media)}</td><td className="num">{l.lengthM ?? ''}</td><td><StatusTag status={l.status} /></td>
                  <td>{l.certificateNumber ? <a href={`#/projects/projects/${projectId}/certificates/${l.certificateId}`}>{l.certificateNumber}</a> : ''}</td>
                  {manage && <td className="nowrap">{!l.certificateId && <button className="link" onClick={() => setForm(l)}>Edit</button>}</td>}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {links.data.length > 0 && <p className="inline-note">Links are marked passed or failed when a cable test certificate that covers them is issued.</p>}
    </>
  );
}

function LinkForm({ base, racks, link, range, onClose, onSaved }: {
  base: string; racks: Build['racks']; link?: Link; range: boolean; onClose: () => void; onSaved: () => void;
}) {
  const { api } = useSession();
  const [f, setF] = useState({
    label: link?.label ?? '', rackId: link?.rackId ?? '', panel: link?.panel ?? '', port: link?.port ?? '',
    toLocation: link?.toLocation ?? '', media: link?.media ?? 'CAT6A', lengthM: link?.lengthM == null ? '' : String(link.lengthM),
    labelPrefix: '', from: '1', to: '24', digits: '2', toPrefix: '',
  });
  const [error, setError] = useState<string | null>(null);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const pad = (n: number) => String(n).padStart(Number(f.digits) || 0, '0');
  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const common = { rackId: f.rackId || null, panel: f.panel || null, media: f.media, lengthM: f.lengthM || null };
    try {
      if (range) {
        await api.post(`${base}/links/range`, {
          ...common, labelPrefix: f.labelPrefix, from: Number(f.from), to: Number(f.to), digits: Number(f.digits) || null, toPrefix: f.toPrefix || null,
        });
      } else if (link) {
        await api.put(`${base}/links/${link.id}`, { ...common, label: f.label, port: f.port || null, toLocation: f.toLocation, status: link.status });
      } else {
        await api.post(`${base}/links`, { ...common, label: f.label, port: f.port || null, toLocation: f.toLocation });
      }
      onSaved();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Panel title={range ? 'Add a run of links' : link ? `Link ${link.label}` : 'New link'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        {range ? (
          <>
            <label>Label prefix<input value={f.labelPrefix} onChange={set('labelPrefix')} placeholder="e.g. 2A-" /></label>
            <label>From<input type="number" min={0} value={f.from} onChange={set('from')} required /></label>
            <label>To<input type="number" min={0} value={f.to} onChange={set('to')} required /></label>
            <label>Digits<input type="number" min={0} max={6} value={f.digits} onChange={set('digits')} /></label>
            <label>Far end prefix<input value={f.toPrefix} onChange={set('toPrefix')} placeholder="Defaults to the label" /></label>
          </>
        ) : (
          <>
            <label>Label<input value={f.label} onChange={set('label')} placeholder="e.g. 2A-01" required /></label>
            <label>Port<input value={f.port} onChange={set('port')} /></label>
            <label className="wide">Far end<input value={f.toLocation} onChange={set('toLocation')} placeholder="e.g. Office 2.04 outlet A" required /></label>
          </>
        )}
        <label>Rack
          <select value={f.rackId} onChange={set('rackId')}>
            <option value="">None</option>
            {racks.map((r) => <option key={r.id} value={r.id}>{r.zoneCode} · {r.code}</option>)}
          </select>
        </label>
        <label>Patch panel<input value={f.panel} onChange={set('panel')} placeholder="e.g. PP1" /></label>
        <label>Media
          <select value={f.media} onChange={set('media')}>
            {MEDIA.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        <label>Length (m)<input type="number" step="0.1" min={0} value={f.lengthM} onChange={set('lengthM')} /></label>
        {range && Number(f.to) >= Number(f.from) && (
          <p className="inline-note full">
            Adds {Number(f.to) - Number(f.from) + 1} links, {f.labelPrefix}{pad(Number(f.from))} to {f.labelPrefix}{pad(Number(f.to))}{f.panel ? `, on ${f.panel} ports ${f.from} to ${f.to}` : ''}.
          </p>
        )}
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">{range ? 'Add links' : 'Save link'}</button></div>
      </form>
    </Panel>
  );
}
