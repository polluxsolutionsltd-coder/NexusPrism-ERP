import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { api, client } from '../api';
import { store } from './store';
import { shrinkPhoto, SignInNeeded, syncAll } from './sync';
import type { Company, Jobs, Problem, QueuedAction, QueuedPhoto, Session, Site, TicketJob, VisitJob } from './types';

const STATUS_LABEL: Record<string, string> = {
  NEW: 'New', IN_PROGRESS: 'In progress', WAITING: 'On hold', RESOLVED: 'Resolved', CLOSED: 'Closed', CANCELLED: 'Cancelled',
  SCHEDULED: 'Scheduled', DONE: 'Done',
};
const KIND_LABEL: Record<string, string> = { PREVENTIVE: 'Preventive maintenance', CALIBRATION: 'Calibration', VERIFICATION: 'Verification' };

function when(iso: string | null | undefined) {
  if (!iso) return '';
  return new Date(iso).toLocaleString(undefined, { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
}

function useHash(): string {
  const [hash, setHash] = useState(window.location.hash);
  useEffect(() => {
    const on = () => setHash(window.location.hash);
    window.addEventListener('hashchange', on);
    return () => window.removeEventListener('hashchange', on);
  }, []);
  return hash;
}

function useOnline() {
  const [online, setOnline] = useState(navigator.onLine);
  useEffect(() => {
    const on = () => setOnline(true);
    const off = () => setOnline(false);
    window.addEventListener('online', on);
    window.addEventListener('offline', off);
    return () => { window.removeEventListener('online', on); window.removeEventListener('offline', off); };
  }, []);
  return online;
}

/** The technician's app: sign in once, then work from the phone's own copy of the jobs. */
export function FieldApp() {
  const [session, setSession] = useState<Session | null | undefined>(undefined);
  const [needSignIn, setNeedSignIn] = useState<string | null>(null);
  useEffect(() => { store.session().then((s) => setSession(s ?? null)); }, []);
  if (session === undefined) return <p className="f-muted f-pad">Opening…</p>;
  if (!session || needSignIn) {
    return (
      <SignIn
        previous={session ?? null}
        notice={needSignIn}
        onSignedIn={(s) => { setSession(s); setNeedSignIn(null); }}
      />
    );
  }
  return (
    <Work
      session={session}
      onSignInNeeded={(why) => setNeedSignIn(why)}
      onSignOut={async () => { await store.clearSession(); setSession(null); }}
    />
  );
}

function SignIn({ previous, notice, onSignedIn }: { previous: Session | null; notice: string | null; onSignedIn: (s: Session) => void }) {
  const [tenant, setTenant] = useState(previous?.tenant ?? '');
  const [email, setEmail] = useState(previous?.email ?? '');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const res = await api.login(tenant.trim(), email.trim(), password);
      if (!res.permissions.includes('service.field')) {
        setError('Your role does not include field work. Ask an administrator to give you the Field technician role.');
        return;
      }
      const http = client(res.accessToken);
      const [me, companies] = await Promise.all([
        http.get<{ user: { fullName: string } }>('/api/v1/me'),
        http.get<Company[]>('/api/v1/legal-entities'),
      ]);
      await store.saveCompanies(companies.map(({ id, code, name }) => ({ id, code, name })));
      const s: Session = { token: res.accessToken, expiresAt: res.expiresAt, tenant: tenant.trim(), email: email.trim(), name: me.user.fullName };
      await store.saveSession(s);
      onSignedIn(s);
    } catch (err) {
      setError(navigator.onLine ? (err as Error).message : 'You are offline. Signing in needs signal; your saved work stays on this phone.');
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="f-signin">
      <img src="/logo-full.png" alt="NexusPrism ERP" className="f-logo" />
      <h1>Field app</h1>
      {notice && <p className="f-note">{notice}. Sign in again to send your saved work.</p>}
      <form onSubmit={submit} className="f-stack">
        <label>Organisation<input value={tenant} onChange={(e) => setTenant(e.target.value)} autoCapitalize="none" required /></label>
        <label>Email<input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoCapitalize="none" required /></label>
        <label>Password<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required /></label>
        {error && <p className="f-error">{error}</p>}
        <button type="submit" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
      </form>
      <p className="f-muted f-small">Sign in once with signal. After that the app opens and saves your work without signal, and sends it when you are back in coverage.</p>
    </main>
  );
}

interface Local { queue: QueuedAction[]; photos: QueuedPhoto[]; problems: Problem[] }

function Work({ session, onSignInNeeded, onSignOut }: { session: Session; onSignInNeeded: (why: string) => void; onSignOut: () => void }) {
  const online = useOnline();
  const hash = useHash();
  const [companies, setCompanies] = useState<Company[]>([]);
  const [companyId, setCompanyId] = useState<string | undefined>();
  const [jobs, setJobs] = useState<Jobs | null>(null);
  const [local, setLocal] = useState<Local>({ queue: [], photos: [], problems: [] });
  const [syncing, setSyncing] = useState(false);
  const [message, setMessage] = useState<string | null>(null);

  const reload = useCallback(async (entity = companyId) => {
    const [queue, photos, problems] = await Promise.all([store.queue(), store.photos(), store.problems()]);
    setLocal({ queue, photos, problems });
    if (entity) setJobs((await store.jobs(entity)) ?? null);
  }, [companyId]);

  useEffect(() => {
    (async () => {
      const list = (await store.companies()) ?? [];
      setCompanies(list);
      const saved = await store.companyId();
      const id = list.find((c) => c.id === saved)?.id ?? list[0]?.id;
      setCompanyId(id);
      await reload(id);
    })();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  const sync = useCallback(async (quiet = false) => {
    if (!navigator.onLine || syncing) return;
    setSyncing(true);
    if (!quiet) setMessage(null);
    try {
      const r = await syncAll(session, companyId);
      const parts = [];
      if (r.sent) parts.push(`${r.sent} update${r.sent === 1 ? '' : 's'} sent`);
      if (r.photos) parts.push(`${r.photos} photo${r.photos === 1 ? '' : 's'} sent`);
      if (r.rejected) parts.push(`${r.rejected} not accepted (see below)`);
      if (parts.length || !quiet) setMessage(parts.length ? parts.join(', ') : 'Up to date');
    } catch (e) {
      if (e instanceof SignInNeeded) onSignInNeeded(e.message);
      else if (!quiet) setMessage(navigator.onLine ? (e as Error).message : 'No signal. Your work is saved on this phone.');
    } finally {
      setSyncing(false);
      await reload();
    }
  }, [session, companyId, syncing, onSignInNeeded, reload]);

  // Send saved work as soon as signal returns, and refresh every few minutes while online.
  useEffect(() => { if (online && companyId) sync(true); }, [online, companyId]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const t = setInterval(() => { if (navigator.onLine) sync(true); }, 3 * 60 * 1000);
    return () => clearInterval(t);
  }, [sync]);

  const save = useCallback(async (a: Omit<QueuedAction, 'clientId' | 'entityId' | 'occurredAt'>, photos: File[]) => {
    const occurredAt = new Date().toISOString();
    await store.enqueue({ ...a, clientId: crypto.randomUUID(), entityId: companyId!, occurredAt });
    for (const [i, f] of photos.entries()) {
      const stamp = occurredAt.slice(0, 16).replace(/[-:T]/g, '');
      await store.addPhoto({
        id: crypto.randomUUID(), entityId: companyId!, recordType: a.kind === 'TICKET_UPDATE' ? 'TICKET' : 'MAINTENANCE_VISIT',
        recordId: a.targetId, label: a.label.split(':')[0], fileName: `${a.label.split(':')[0]}-${stamp}-${i + 1}.jpg`,
        blob: await shrinkPhoto(f), takenAt: occurredAt,
      });
    }
    await reload();
    if (navigator.onLine) sync(true);
  }, [companyId, reload, sync]);

  const pending = local.queue.length + local.photos.length;
  const route = hash.replace(/^#\/?/, '').split('/');
  const ticket = route[0] === 'ticket' ? jobs?.tickets.find((t) => t.ticket.id === route[1]) : undefined;
  const visit = route[0] === 'visit' ? jobs?.visits.find((v) => v.visit.id === route[1]) : undefined;

  let body: ReactNode;
  if (ticket) body = <TicketScreen job={ticket} queued={local.queue.filter((q) => q.targetId === ticket.ticket.id)} onSave={save} />;
  else if (visit) body = <VisitScreen job={visit} queued={local.queue.filter((q) => q.targetId === visit.visit.id)} onSave={save} />;
  else if (route[0] === 'outbox') body = <Outbox local={local} onDismiss={async (id) => { await store.dismissProblem(id); reload(); }} />;
  else body = <JobList jobs={jobs} queue={local.queue} problems={local.problems.length} />;

  return (
    <div className="f-app">
      <header className="f-bar">
        {route[0] ? <a href="#/" className="f-back" aria-label="Back to jobs">‹ Jobs</a> : <strong>My jobs</strong>}
        <span className={`f-signal ${online ? 'on' : 'off'}`}>{online ? 'Online' : 'Offline'}</span>
        <a href="#/outbox" className="f-outbox">{pending ? `${pending} to send` : 'All sent'}{local.problems.length ? ' · !' : ''}</a>
      </header>
      <div className="f-sub">
        <span>{session.name}</span>
        {companies.length > 1 && (
          <select value={companyId} onChange={async (e) => { setCompanyId(e.target.value); await store.saveCompanyId(e.target.value); await reload(e.target.value); if (navigator.onLine) sync(true); }}>
            {companies.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
          </select>
        )}
        <button className="f-link" onClick={() => sync()} disabled={!online || syncing}>{syncing ? 'Syncing…' : 'Sync now'}</button>
      </div>
      {message && <p className="f-note f-pad">{message}</p>}
      {jobs && <p className="f-muted f-small f-pad">Job list from {when(jobs.downloadedAt)}{online ? '' : '. Changes you make are saved here and sent when you have signal.'}</p>}
      {body}
      <footer className="f-foot">
        <a href="/">Open the full ERP</a>
        <button className="f-link" onClick={() => {
          if (pending && !confirm(`${pending} item(s) have not been sent yet. They stay on this phone and are sent after you sign in again. Sign out?`)) return;
          onSignOut();
        }}>Sign out</button>
      </footer>
    </div>
  );
}

/** The status a ticket will have once the saved work is sent. */
function localStatus(status: string, queued: QueuedAction[]) {
  return [...queued].reverse().find((q) => q.status)?.status ?? status;
}

function JobList({ jobs, queue, problems }: { jobs: Jobs | null; queue: QueuedAction[]; problems: number }) {
  if (!jobs) return <p className="f-pad f-muted">No job list on this phone yet. Connect to the internet and tap Sync now.</p>;
  if (!jobs.technician) {
    return <p className="f-pad f-note">Your sign-in is not linked to an employee record in this company, so no jobs can be assigned to you. Ask HR to pick your sign-in on your employee record.</p>;
  }
  const doneVisits = new Set(queue.filter((q) => q.kind === 'VISIT_COMPLETE').map((q) => q.targetId));
  return (
    <>
      {problems > 0 && <a href="#/outbox" className="f-card f-warn">{problems} item{problems === 1 ? '' : 's'} could not be saved in the ERP. Tap to see why.</a>}
      <h2 className="f-h">Tickets <span className="f-count">{jobs.tickets.length}</span></h2>
      {jobs.tickets.length === 0 && <p className="f-pad f-muted">No open tickets assigned to you.</p>}
      {jobs.tickets.map(({ ticket: t, site }) => {
        const q = queue.filter((x) => x.targetId === t.id);
        const st = localStatus(t.status, q);
        return (
          <a key={t.id} href={`#/ticket/${t.id}`} className={`f-card prio-${t.priority.toLowerCase()}`}>
            <div className="f-row"><strong>{t.number}</strong><span className={`f-tag st-${st.toLowerCase()}`}>{STATUS_LABEL[st] ?? st}</span></div>
            <div>{t.subject}</div>
            <div className="f-muted f-small">{t.customerName}{site?.site ? ` · ${site.site}` : ''}</div>
            <div className={`f-small ${t.resolveBreached ? 'f-late' : 'f-muted'}`}>{t.priority.toLowerCase()} · fix by {when(t.resolveDueAt)}</div>
            {q.length > 0 && <div className="f-small f-pending">{q.length} change{q.length === 1 ? '' : 's'} waiting to send</div>}
          </a>
        );
      })}
      <h2 className="f-h">Maintenance visits <span className="f-count">{jobs.visits.length}</span></h2>
      {jobs.visits.length === 0 && <p className="f-pad f-muted">No visits scheduled for you in the next 60 days.</p>}
      {jobs.visits.map(({ visit: v, site }) => (
        <a key={v.id} href={`#/visit/${v.id}`} className="f-card">
          <div className="f-row"><strong>{v.number}</strong><span className={`f-tag ${doneVisits.has(v.id) ? 'st-done' : v.overdue ? 'st-late' : ''}`}>{doneVisits.has(v.id) ? 'Done, to send' : v.overdue ? 'Overdue' : v.scheduledFor}</span></div>
          <div>{v.title}</div>
          <div className="f-muted f-small">{v.assetName} · {site?.customerName ?? v.customerName}{v.site ? ` · ${v.site}` : ''}</div>
        </a>
      ))}
    </>
  );
}

function SiteCard({ site }: { site: Site | null }) {
  if (!site) return null;
  const maps = site.site ? `https://maps.google.com/?q=${encodeURIComponent(`${site.site} ${site.customerAddress ?? ''}`)}` : null;
  return (
    <div className="f-card f-plain">
      <div><strong>{site.customerName}</strong></div>
      {site.customerPhone && <div><a href={`tel:${site.customerPhone}`}>Call {site.customerPhone}</a></div>}
      {site.customerAddress && <div className="f-small">{site.customerAddress}</div>}
      {site.assetName && (
        <dl className="f-dl">
          <dt>Equipment</dt><dd>{site.assetNumber} {site.assetName}</dd>
          {(site.manufacturer || site.model) && <><dt>Make / model</dt><dd>{[site.manufacturer, site.model].filter(Boolean).join(' ')}</dd></>}
          {site.serial && <><dt>Serial</dt><dd>{site.serial}</dd></>}
          {site.site && <><dt>Site</dt><dd>{site.site}{site.location ? `, ${site.location}` : ''}</dd></>}
          {site.warrantyUntil && <><dt>Warranty</dt><dd>until {site.warrantyUntil}</dd></>}
        </dl>
      )}
      {maps && <a className="f-small" href={maps} target="_blank" rel="noreferrer">Directions</a>}
    </div>
  );
}

function PhotoPicker({ files, onChange }: { files: File[]; onChange: (f: File[]) => void }) {
  return (
    <label className="f-photo">
      <span>Photos {files.length > 0 && `(${files.length})`}</span>
      <input type="file" accept="image/*" capture="environment" multiple onChange={(e) => onChange([...files, ...Array.from(e.target.files ?? [])])} />
    </label>
  );
}

function TicketScreen({ job, queued, onSave }: { job: TicketJob; queued: QueuedAction[]; onSave: (a: Omit<QueuedAction, 'clientId' | 'entityId' | 'occurredAt'>, photos: File[]) => Promise<void> }) {
  const t = job.ticket;
  const status = localStatus(t.status, queued);
  const [mode, setMode] = useState<null | 'note' | 'WAITING' | 'RESOLVED'>(null);
  const [note, setNote] = useState('');
  const [hours, setHours] = useState('');
  const [photos, setPhotos] = useState<File[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState<string | null>(null);

  async function commit(newStatus: string | null, label: string) {
    setError(null);
    if (newStatus === 'RESOLVED' && !note.trim()) { setError('Describe what you did to fix it'); return; }
    if (hours && !(Number(hours) > 0 && Number(hours) <= 24)) { setError('Hours must be more than 0 and at most 24'); return; }
    if (!newStatus && !note.trim() && !hours && photos.length === 0) { setError('Write a note, record time or add a photo'); return; }
    await onSave({ kind: 'TICKET_UPDATE', targetId: t.id, label: `${t.number}: ${label}`, note: note.trim() || null, hours: hours || null, status: newStatus }, photos);
    setNote(''); setHours(''); setPhotos([]); setMode(null);
    setSaved(navigator.onLine ? 'Saved. Sending now.' : 'Saved on this phone. It will be sent when you have signal.');
  }

  const history = useMemo(() => [...job.updates].reverse(), [job.updates]);
  return (
    <div className="f-pad">
      <div className="f-row"><h2>{t.number}</h2><span className={`f-tag st-${status.toLowerCase()}`}>{STATUS_LABEL[status] ?? status}</span></div>
      <p><strong>{t.subject}</strong></p>
      {t.description && <p className="f-pre">{t.description}</p>}
      <p className="f-small">
        Priority {t.priority.toLowerCase()} · respond by {when(t.responseDueAt)} · fix by <span className={t.resolveBreached ? 'f-late' : ''}>{when(t.resolveDueAt)}</span>
        {t.contractNumber ? ` · contract ${t.contractNumber}` : t.chargeable ? ' · chargeable (no contract or warranty)' : ''}
      </p>
      {t.reportedBy && <p className="f-small">Reported by {t.reportedBy}{t.reporterContact ? <> · <a href={`tel:${t.reporterContact}`}>{t.reporterContact}</a></> : ''}</p>}
      <SiteCard site={job.site} />
      {saved && <p className="f-note">{saved}</p>}

      {!mode && (
        <div className="f-actions">
          {(status === 'NEW' || status === 'WAITING') && <button onClick={() => commit('IN_PROGRESS', status === 'WAITING' ? 'back at work' : 'started')}>{status === 'WAITING' ? 'Resume work' : 'Start work'}</button>}
          <button className="secondary" onClick={() => setMode('note')}>Add note, time or photos</button>
          {status !== 'WAITING' && status !== 'RESOLVED' && <button className="secondary" onClick={() => setMode('WAITING')}>Put on hold</button>}
          {status !== 'RESOLVED' && <button className="good" onClick={() => setMode('RESOLVED')}>Resolve</button>}
        </div>
      )}
      {mode && (
        <form className="f-stack f-card f-plain" onSubmit={(e) => { e.preventDefault(); commit(mode === 'note' ? null : mode, mode === 'note' ? 'note' : mode === 'WAITING' ? 'on hold' : 'resolved'); }}>
          <h3>{mode === 'note' ? 'Add to the ticket' : mode === 'WAITING' ? 'Put on hold (waiting on the customer)' : 'Resolve'}</h3>
          <label>{mode === 'RESOLVED' ? 'What you did to fix it' : mode === 'WAITING' ? 'What you are waiting for' : 'Note'}
            <textarea rows={4} value={note} onChange={(e) => setNote(e.target.value)} required={mode === 'RESOLVED'} />
          </label>
          <label>Hours worked<input inputMode="decimal" value={hours} onChange={(e) => setHours(e.target.value.replace(/[^0-9.]/g, ''))} placeholder="e.g. 1.5" /></label>
          <PhotoPicker files={photos} onChange={setPhotos} />
          {error && <p className="f-error">{error}</p>}
          <div className="f-actions"><button type="button" className="secondary" onClick={() => { setMode(null); setError(null); }}>Cancel</button><button type="submit">Save</button></div>
        </form>
      )}

      {queued.length > 0 && (
        <>
          <h3>Waiting to send</h3>
          {queued.map((q) => <div key={q.clientId} className="f-history f-pending"><span className="f-small">{when(q.occurredAt)}</span> {q.label.split(': ')[1]}{q.note ? `: ${q.note}` : ''}{q.hours ? ` (${q.hours} h)` : ''}</div>)}
        </>
      )}
      <h3>History</h3>
      {history.map((u) => (
        <div key={u.id} className="f-history">
          <span className="f-small f-muted">{when(u.createdAt)} · {u.createdByName ?? 'System'}{u.fromField ? ' · field' : ''}</span>
          {u.toStatus && <div className="f-small">{STATUS_LABEL[u.fromStatus ?? ''] ?? u.fromStatus} → {STATUS_LABEL[u.toStatus] ?? u.toStatus}</div>}
          {u.note && <div className="f-pre">{u.note}</div>}
          {u.hours && <div className="f-small">{u.hours} h</div>}
        </div>
      ))}
    </div>
  );
}

function VisitScreen({ job, queued, onSave }: { job: VisitJob; queued: QueuedAction[]; onSave: (a: Omit<QueuedAction, 'clientId' | 'entityId' | 'occurredAt'>, photos: File[]) => Promise<void> }) {
  const v = job.visit;
  const done = queued.find((q) => q.kind === 'VISIT_COMPLETE');
  const [checklist, setChecklist] = useState(v.checklist ?? '');
  const [result, setResult] = useState('');
  const [findings, setFindings] = useState('');
  const [cert, setCert] = useState('');
  const [hours, setHours] = useState('');
  const [photos, setPhotos] = useState<File[]>([]);
  const [error, setError] = useState<string | null>(null);
  const needsCert = v.kind !== 'PREVENTIVE' && result !== 'FAIL';

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    if (!result) { setError('Choose pass, fail or adjusted'); return; }
    if (needsCert && !cert.trim()) { setError(`Give the ${v.kind === 'CALIBRATION' ? 'calibration' : 'verification'} certificate or sticker number`); return; }
    if (hours && !(Number(hours) > 0)) { setError('Hours must be more than 0'); return; }
    await onSave({
      kind: 'VISIT_COMPLETE', targetId: v.id, label: `${v.number}: ${result.toLowerCase()}`, result,
      findings: findings.trim() || null, certificateRef: cert.trim() || null, hours: hours || null,
      checklist: checklist.trim() !== (v.checklist ?? '').trim() ? checklist.trim() : null,
    }, photos);
  }

  return (
    <div className="f-pad">
      <div className="f-row"><h2>{v.number}</h2><span className={`f-tag ${done ? 'st-done' : v.overdue ? 'st-late' : ''}`}>{done ? 'Done, to send' : v.overdue ? 'Overdue' : `Due ${v.scheduledFor}`}</span></div>
      <p><strong>{v.title}</strong></p>
      <p className="f-small">{KIND_LABEL[v.kind] ?? v.kind}{v.contractNumber ? ` · contract ${v.contractNumber}` : ''}</p>
      <SiteCard site={job.site} />
      {done ? (
        <p className="f-note">Recorded as {done.result?.toLowerCase()} on {when(done.occurredAt)}. {navigator.onLine ? 'Sending now.' : 'It will be sent when you have signal.'}</p>
      ) : (
        <form className="f-stack" onSubmit={submit}>
          <label>Checklist<textarea rows={Math.min(12, Math.max(4, checklist.split('\n').length + 1))} value={checklist} onChange={(e) => setChecklist(e.target.value)} placeholder="Tick items off as you go, e.g. add ✓ or notes" /></label>
          <fieldset className="f-choice">
            <legend>Result</legend>
            {[['PASS', 'Pass'], ['ADJUSTED', 'Adjusted (put right on the visit)'], ['FAIL', 'Fail (needs follow-up)']].map(([k, l]) => (
              <label key={k}><input type="radio" name="result" value={k} checked={result === k} onChange={() => setResult(k)} /> {l}</label>
            ))}
          </fieldset>
          <label>Findings<textarea rows={3} value={findings} onChange={(e) => setFindings(e.target.value)} /></label>
          {v.kind !== 'PREVENTIVE' && <label>Certificate or sticker number{needsCert ? '' : ' (optional)'}<input value={cert} onChange={(e) => setCert(e.target.value)} /></label>}
          <label>Hours worked<input inputMode="decimal" value={hours} onChange={(e) => setHours(e.target.value.replace(/[^0-9.]/g, ''))} placeholder="e.g. 2" /></label>
          <PhotoPicker files={photos} onChange={setPhotos} />
          {error && <p className="f-error">{error}</p>}
          <button type="submit" className="good">Complete visit</button>
        </form>
      )}
    </div>
  );
}

function Outbox({ local, onDismiss }: { local: Local; onDismiss: (id: string) => void }) {
  return (
    <div className="f-pad">
      <h2>Not sent yet</h2>
      {local.queue.length + local.photos.length === 0 && <p className="f-muted">Everything has been sent.</p>}
      {local.queue.map((q) => <div key={q.clientId} className="f-history"><span className="f-small f-muted">{when(q.occurredAt)}</span> {q.label}</div>)}
      {local.photos.map((p) => <div key={p.id} className="f-history"><span className="f-small f-muted">{when(p.takenAt)}</span> Photo for {p.label} ({Math.round(p.blob.size / 1024)} KB)</div>)}
      {local.problems.length > 0 && (
        <>
          <h2>Not accepted</h2>
          <p className="f-small f-muted">The ERP would not take these, usually because the office changed the job meanwhile. Tell your service manager, then clear them.</p>
          {local.problems.map((p) => (
            <div key={p.id} className="f-card f-warn">
              <strong>{p.label}</strong>
              <div className="f-small">{p.message}</div>
              <button className="f-link" onClick={() => onDismiss(p.id)}>Clear</button>
            </div>
          ))}
        </>
      )}
    </div>
  );
}
