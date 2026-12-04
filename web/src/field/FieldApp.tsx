import { useCallback, useEffect, useMemo, useState, type FormEvent, type ReactNode } from 'react';
import { api, client } from '../api';
import { store } from './store';
import { shrinkPhoto, SignInNeeded, syncAll } from './sync';
import { Icon, type IconName } from './icons';
import { applyTheme, logoUrl, PoweredBy, rememberWorkspace, usePublicBranding, type Branding } from '../branding';
import type { Company, Jobs, Problem, QueuedAction, QueuedPhoto, Session, Site, TicketJob, VisitJob } from './types';

const STATUS_LABEL: Record<string, string> = {
  NEW: 'New', IN_PROGRESS: 'In progress', WAITING: 'On hold', RESOLVED: 'Resolved', CLOSED: 'Closed', CANCELLED: 'Cancelled',
  SCHEDULED: 'Scheduled', DONE: 'Done',
};
const KIND_LABEL: Record<string, string> = { PREVENTIVE: 'Preventive maintenance', CALIBRATION: 'Calibration', VERIFICATION: 'Verification' };

const PRIORITY_LABEL: Record<string, string> = { CRITICAL: 'Critical', HIGH: 'High', NORMAL: 'Normal', LOW: 'Low' };

/** "due in 3 h" or "7 h late", for a deadline. */
function countdown(iso: string | null | undefined): { text: string; late: boolean } | null {
  if (!iso) return null;
  const ms = new Date(iso).getTime() - Date.now();
  const h = Math.abs(ms) / 3_600_000;
  const span = h < 1 ? `${Math.max(1, Math.round(h * 60))} min` : h < 48 ? `${Math.round(h)} h` : `${Math.round(h / 24)} days`;
  return ms < 0 ? { text: `${span} late`, late: true } : { text: `due in ${span}`, late: false };
}

/** "today", "in 2 days" or "3 days overdue", for a visit date. */
function dayCountdown(date: string): { text: string; late: boolean } {
  const days = Math.round((new Date(`${date}T00:00:00`).getTime() - new Date(new Date().toDateString()).getTime()) / 86_400_000);
  if (days === 0) return { text: 'today', late: false };
  if (days === 1) return { text: 'tomorrow', late: false };
  return days > 0 ? { text: `in ${days} days`, late: false } : { text: `${-days} day${days === -1 ? '' : 's'} overdue`, late: true };
}

function greeting() {
  const h = new Date().getHours();
  return h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening';
}

function initials(name: string | null) {
  return (name ?? '?').split(/\s+/).filter(Boolean).slice(0, 2).map((w) => w[0]!.toUpperCase()).join('');
}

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

const BRAND_KEY = 'nexusprism.field.branding';

/** The workspace's look as last downloaded, so the app keeps it without signal. */
function cachedBrand(): Branding | null {
  try {
    return JSON.parse(localStorage.getItem(BRAND_KEY) ?? 'null') as Branding | null;
  } catch {
    return null;
  }
}

function keepBrand(b: Branding | null) {
  if (b) localStorage.setItem(BRAND_KEY, JSON.stringify(b));
  else localStorage.removeItem(BRAND_KEY);
  applyTheme(b?.primaryColor);
  document.title = b?.appName ? `${b.appName} Field` : 'NexusPrism Field';
}

/** The technician's app: sign in once, then work from the phone's own copy of the jobs. */
export function FieldApp() {
  const [session, setSession] = useState<Session | null | undefined>(undefined);
  const [needSignIn, setNeedSignIn] = useState<string | null>(null);
  const [brand, setBrand] = useState<Branding | null>(cachedBrand);
  useEffect(() => { store.session().then((s) => setSession(s ?? null)); }, []);
  useEffect(() => { if (session) keepBrand(brand); }, [session, brand]);
  // Pick up branding changes made in the office whenever there is signal.
  useEffect(() => {
    if (!session || !navigator.onLine) return;
    client(session.token).get<Branding>('/api/v1/branding').then(setBrand, () => undefined);
  }, [session]);
  if (session === undefined) return <p className="f-muted f-pad">Opening…</p>;
  if (!session || needSignIn) {
    return (
      <SignIn
        previous={session ?? null}
        notice={needSignIn}
        onSignedIn={(s, b) => { setBrand(b); setSession(s); setNeedSignIn(null); }}
      />
    );
  }
  return (
    <Work
      session={session}
      brand={brand}
      onSignInNeeded={(why) => setNeedSignIn(why)}
      onSignOut={async () => { await store.clearSession(); setSession(null); }}
    />
  );
}

function SignIn({ previous, notice, onSignedIn }: {
  previous: Session | null; notice: string | null; onSignedIn: (s: Session, b: Branding | null) => void;
}) {
  const [branding, forget] = usePublicBranding();
  const [tenant, setTenant] = useState(previous?.tenant ?? '');
  useEffect(() => { if (branding && !tenant) setTenant(branding.slug); }, [branding]); // eslint-disable-line react-hooks/exhaustive-deps
  const branded = branding && (branding.appName || branding.hasLogo) && tenant.trim().toLowerCase() === branding.slug ? branding : null;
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
      const [me, companies, look] = await Promise.all([
        http.get<{ user: { fullName: string } }>('/api/v1/me'),
        http.get<Company[]>('/api/v1/legal-entities'),
        http.get<Branding>('/api/v1/branding').catch(() => null),
      ]);
      rememberWorkspace(tenant.trim().toLowerCase());
      await store.saveCompanies(companies.map(({ id, code, name }) => ({ id, code, name })));
      const s: Session = { token: res.accessToken, expiresAt: res.expiresAt, tenant: tenant.trim(), email: email.trim(), name: me.user.fullName };
      await store.saveSession(s);
      onSignedIn(s, look);
    } catch (err) {
      setError(navigator.onLine ? (err as Error).message : 'You are offline. Signing in needs signal; your saved work stays on this phone.');
    } finally {
      setBusy(false);
    }
  }
  return (
    <main className="f-signin">
      <div className="f-signin-hero">
        {branded?.hasLogo
          ? <img src={logoUrl(branded)} alt={branded.appName ?? branded.name} className="f-signin-mark f-signin-logo" />
          : <img src="/logo-mark.png" alt="" className="f-signin-mark" />}
        <h1>{branded ? `${branded.appName ?? branded.name} Field` : 'NexusPrism Field'}</h1>
        <p>Your jobs, on site, with or without signal.</p>
      </div>
      <form onSubmit={submit} className="f-stack f-signin-card">
        {notice && <p className="f-note"><Icon name="alert" size={18} /> {notice}. Sign in again to send your saved work.</p>}
        {branded
          ? <p className="f-muted f-small">Signing in to <strong>{branded.name}</strong>. <button type="button" className="f-link" onClick={() => { forget(); setTenant(''); }}>Not your organisation?</button></p>
          : <label>Organisation<input value={tenant} onChange={(e) => setTenant(e.target.value)} autoCapitalize="none" placeholder="Your organisation's workspace address" required /></label>}
        <label>Email<input type="email" value={email} onChange={(e) => setEmail(e.target.value)} autoCapitalize="none" required /></label>
        <label>Password<input type="password" value={password} onChange={(e) => setPassword(e.target.value)} required /></label>
        {error && <p className="f-error">{error}</p>}
        <button type="submit" className="f-primary" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
        <p className="f-muted f-small f-center">Sign in once with signal. After that the app opens and saves your work without signal, and sends it when you are back in coverage.</p>
        <PoweredBy branding={branded} />
      </form>
    </main>
  );
}

interface Local { queue: QueuedAction[]; photos: QueuedPhoto[]; problems: Problem[] }

function Work({ session, brand, onSignInNeeded, onSignOut }: { session: Session; brand: Branding | null; onSignInNeeded: (why: string) => void; onSignOut: () => void }) {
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
  const tab = route[0] === 'outbox' ? 'outbox' : route[0] === 'account' ? 'account' : 'jobs';

  // Messages show for a few seconds, like a toast.
  useEffect(() => {
    if (!message) return;
    const t = setTimeout(() => setMessage(null), 4500);
    return () => clearTimeout(t);
  }, [message]);

  const changeCompany = async (id: string) => {
    setCompanyId(id);
    await store.saveCompanyId(id);
    await reload(id);
    if (navigator.onLine) sync(true);
  };

  let body: ReactNode;
  let title: string | null = null;
  if (ticket) {
    title = 'Ticket';
    body = <TicketScreen job={ticket} queued={local.queue.filter((q) => q.targetId === ticket.ticket.id)} onSave={save} />;
  } else if (visit) {
    title = 'Maintenance visit';
    body = <VisitScreen job={visit} queued={local.queue.filter((q) => q.targetId === visit.visit.id)} onSave={save} />;
  } else if (route[0] === 'outbox') {
    title = 'To send';
    body = <Outbox local={local} online={online} onDismiss={async (id) => { await store.dismissProblem(id); reload(); }} />;
  } else if (route[0] === 'account') {
    title = 'Account';
    body = (
      <Account session={session} companies={companies} companyId={companyId} onCompany={changeCompany} pending={pending}
        onSignOut={() => {
          if (pending && !confirm(`${pending} item(s) have not been sent yet. They stay on this phone and are sent after you sign in again. Sign out?`)) return;
          onSignOut();
        }} />
    );
  } else {
    body = <JobList jobs={jobs} queue={local.queue} problems={local.problems.length} filter={route[0] === 'visits' ? 'visits' : route[0] === 'tickets' ? 'tickets' : 'all'} />;
  }

  const urgent = jobs?.tickets.filter((t) => t.ticket.resolveBreached || t.ticket.priority === 'CRITICAL').length ?? 0;
  const overdue = jobs?.visits.filter((v) => v.visit.overdue).length ?? 0;
  const company = companies.find((c) => c.id === companyId);

  return (
    <div className="f-app">
      {title === null ? (
        <header className="f-hero">
          <div className="f-hero-top">
            <a href="#/account" className="f-avatar" aria-label="Account">{initials(session.name)}</a>
            <div className="f-hello">
              <span>{greeting()},</span>
              <strong>{session.name?.split(' ')[0] ?? 'there'}</strong>
            </div>
            <span className={`f-signal ${online ? 'on' : 'off'}`}><Icon name={online ? 'wifi' : 'wifiOff'} size={15} />{online ? 'Online' : 'Offline'}</span>
          </div>
          {(brand?.hasLogo || brand?.appName) && (
            <div className="f-brand">
              {brand.hasLogo ? <img src={logoUrl(brand)} alt={brand.appName ?? brand.name} /> : <strong>{brand.appName}</strong>}
            </div>
          )}
          <div className="f-stats">
            <a href="#/tickets" className="f-stat"><strong>{jobs?.tickets.length ?? 0}</strong><span>Tickets</span></a>
            <a href="#/tickets" className={`f-stat ${urgent ? 'hot' : ''}`}><strong>{urgent}</strong><span>Urgent</span></a>
            <a href="#/visits" className={`f-stat ${overdue ? 'warm' : ''}`}><strong>{jobs?.visits.length ?? 0}</strong><span>{overdue ? `Visits · ${overdue} late` : 'Visits'}</span></a>
            <a href="#/outbox" className={`f-stat ${pending ? 'warm' : ''}`}><strong>{pending}</strong><span>To send</span></a>
          </div>
          <div className="f-hero-foot">
            <span>{company?.name}{jobs ? ` · updated ${new Date(jobs.downloadedAt).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}` : ''}</span>
            <button className="f-chip" onClick={() => sync()} disabled={!online || syncing}>
              <Icon name="sync" size={16} className={syncing ? 'spin' : ''} />{syncing ? 'Syncing' : 'Sync'}
            </button>
          </div>
        </header>
      ) : (
        <header className="f-bar">
          <a href="#/" className="f-back" aria-label="Back to jobs"><Icon name="back" size={22} /></a>
          <strong>{title}</strong>
          <span className={`f-dot ${online ? 'on' : 'off'}`} title={online ? 'Online' : 'Offline'} />
        </header>
      )}
      {!online && title === null && <p className="f-offline"><Icon name="wifiOff" size={16} /> No signal. Work is saved on this phone and sent when you are back in coverage.</p>}
      <main className="f-main">{body}</main>
      {message && <div className="f-toast" role="status">{message}</div>}
      <nav className="f-nav">
        <a href="#/" className={tab === 'jobs' ? 'active' : ''}><Icon name="list" /><span>Jobs</span></a>
        <a href="#/outbox" className={tab === 'outbox' ? 'active' : ''}>
          <Icon name="outbox" /><span>To send</span>
          {(pending > 0 || local.problems.length > 0) && <b className={`f-badge ${local.problems.length ? 'bad' : ''}`}>{local.problems.length ? '!' : pending}</b>}
        </a>
        <button type="button" onClick={() => sync()} disabled={!online || syncing}><Icon name="sync" className={syncing ? 'spin' : ''} /><span>{syncing ? 'Syncing' : 'Sync'}</span></button>
        <a href="#/account" className={tab === 'account' ? 'active' : ''}><Icon name="user" /><span>Account</span></a>
      </nav>
    </div>
  );
}

/** The status a ticket will have once the saved work is sent. */
function localStatus(status: string, queued: QueuedAction[]) {
  return [...queued].reverse().find((q) => q.status)?.status ?? status;
}

function Empty({ icon, children }: { icon: IconName; children: ReactNode }) {
  return <div className="f-empty"><span><Icon name={icon} size={28} /></span><p>{children}</p></div>;
}

function JobList({ jobs, queue, problems, filter }: { jobs: Jobs | null; queue: QueuedAction[]; problems: number; filter: 'all' | 'tickets' | 'visits' }) {
  if (!jobs) return <Empty icon="sync">No job list on this phone yet. Connect to the internet and tap Sync.</Empty>;
  if (!jobs.technician) {
    return <Empty icon="user">Your sign-in is not linked to an employee record in this company, so no jobs can be assigned to you. Ask HR to pick your sign-in on your employee record.</Empty>;
  }
  const doneVisits = new Set(queue.filter((q) => q.kind === 'VISIT_COMPLETE').map((q) => q.targetId));
  const showTickets = filter !== 'visits';
  const showVisits = filter !== 'tickets';
  return (
    <>
      {problems > 0 && <a href="#/outbox" className="f-alert"><Icon name="alert" /> {problems} item{problems === 1 ? '' : 's'} could not be saved in the ERP. Tap to see why.</a>}
      <div className="f-seg" role="tablist">
        <a href="#/" className={filter === 'all' ? 'active' : ''}>All <b>{jobs.tickets.length + jobs.visits.length}</b></a>
        <a href="#/tickets" className={filter === 'tickets' ? 'active' : ''}>Tickets <b>{jobs.tickets.length}</b></a>
        <a href="#/visits" className={filter === 'visits' ? 'active' : ''}>Visits <b>{jobs.visits.length}</b></a>
      </div>
      {showTickets && (
        <>
          <h2 className="f-h">Tickets</h2>
          {jobs.tickets.length === 0 && <Empty icon="check">No open tickets assigned to you. Nice work.</Empty>}
          {jobs.tickets.map(({ ticket: t, site }) => {
            const q = queue.filter((x) => x.targetId === t.id);
            const st = localStatus(t.status, q);
            const due = countdown(t.resolveDueAt);
            return (
              <a key={t.id} href={`#/ticket/${t.id}`} className={`f-job prio-${t.priority.toLowerCase()}`}>
                <span className="f-job-icon"><Icon name="wrench" /></span>
                <span className="f-job-main">
                  <span className="f-job-top">
                    <span className="f-job-no">{t.number}</span>
                    <span className={`f-pill p-${t.priority.toLowerCase()}`}>{PRIORITY_LABEL[t.priority] ?? t.priority}</span>
                    <span className={`f-tag st-${st.toLowerCase()}`}>{STATUS_LABEL[st] ?? st}</span>
                  </span>
                  <span className="f-job-title">{t.subject}</span>
                  <span className="f-job-meta"><Icon name="pin" size={14} />{t.customerName}{site?.site ? ` · ${site.site}` : ''}</span>
                  {due && <span className={`f-due ${due.late || t.resolveBreached ? 'late' : ''}`}><Icon name="clock" size={14} />Fix {due.text}</span>}
                  {q.length > 0 && <span className="f-due pend"><Icon name="outbox" size={14} />{q.length} change{q.length === 1 ? '' : 's'} waiting to send</span>}
                </span>
                <Icon name="chevron" className="f-chev" />
              </a>
            );
          })}
        </>
      )}
      {showVisits && (
        <>
          <h2 className="f-h">Maintenance visits</h2>
          {jobs.visits.length === 0 && <Empty icon="calendar">No visits scheduled for you in the next 60 days.</Empty>}
          {jobs.visits.map(({ visit: v, site }) => {
            const done = doneVisits.has(v.id);
            const day = dayCountdown(v.scheduledFor);
            return (
              <a key={v.id} href={`#/visit/${v.id}`} className={`f-job kind-${v.kind.toLowerCase()}`}>
                <span className="f-job-icon"><Icon name={v.kind === 'PREVENTIVE' ? 'wrench' : 'gauge'} /></span>
                <span className="f-job-main">
                  <span className="f-job-top">
                    <span className="f-job-no">{v.number}</span>
                    <span className={`f-pill k-${v.kind.toLowerCase()}`}>{KIND_LABEL[v.kind]?.split(' ')[0] ?? v.kind}</span>
                    {done && <span className="f-tag st-done">Done, to send</span>}
                  </span>
                  <span className="f-job-title">{v.title}</span>
                  <span className="f-job-meta"><Icon name="pin" size={14} />{v.assetName} · {site?.customerName ?? v.customerName}{v.site ? ` · ${v.site}` : ''}</span>
                  {!done && <span className={`f-due ${v.overdue || day.late ? 'late' : ''}`}><Icon name="calendar" size={14} />{day.late ? day.text : `Due ${day.text}`}</span>}
                </span>
                <Icon name="chevron" className="f-chev" />
              </a>
            );
          })}
        </>
      )}
    </>
  );
}

function SiteCard({ site }: { site: Site | null }) {
  if (!site) return null;
  return (
    <section className="f-card">
      <h3 className="f-card-h">Customer and equipment</h3>
      <div className="f-cust"><strong>{site.customerName}</strong>{site.customerAddress && <span className="f-muted f-small">{site.customerAddress}</span>}</div>
      {site.assetName && (
        <dl className="f-dl">
          <dt>Equipment</dt><dd>{site.assetNumber} {site.assetName}</dd>
          {(site.manufacturer || site.model) && <><dt>Make / model</dt><dd>{[site.manufacturer, site.model].filter(Boolean).join(' ')}</dd></>}
          {site.serial && <><dt>Serial</dt><dd className="f-mono">{site.serial}</dd></>}
          {site.site && <><dt>Site</dt><dd>{site.site}{site.location ? `, ${site.location}` : ''}</dd></>}
          {site.warrantyUntil && <><dt>Warranty</dt><dd>until {site.warrantyUntil}</dd></>}
        </dl>
      )}
    </section>
  );
}

/** Call, directions and the reporter's number, as big round buttons. */
function QuickActions({ site, reporter }: { site: Site | null; reporter?: string | null }) {
  const maps = site?.site ? `https://maps.google.com/?q=${encodeURIComponent(`${site.site} ${site.customerAddress ?? ''}`)}` : null;
  if (!site?.customerPhone && !maps && !reporter) return null;
  return (
    <div className="f-quick">
      {site?.customerPhone && <a href={`tel:${site.customerPhone}`}><span className="q-green"><Icon name="phone" /></span>Call customer</a>}
      {reporter && <a href={`tel:${reporter}`}><span className="q-blue"><Icon name="user" /></span>Call reporter</a>}
      {maps && <a href={maps} target="_blank" rel="noreferrer"><span className="q-orange"><Icon name="pin" /></span>Directions</a>}
    </div>
  );
}

function PhotoPicker({ files, onChange }: { files: File[]; onChange: (f: File[]) => void }) {
  const urls = useMemo(() => files.map((f) => URL.createObjectURL(f)), [files]);
  useEffect(() => () => urls.forEach((u) => URL.revokeObjectURL(u)), [urls]);
  return (
    <div className="f-photos">
      {urls.map((u, i) => (
        <span key={u} className="f-thumb">
          <img src={u} alt={`Photo ${i + 1}`} />
          <button type="button" aria-label="Remove photo" onClick={() => onChange(files.filter((_, j) => j !== i))}>×</button>
        </span>
      ))}
      <label className="f-addphoto">
        <Icon name="camera" size={26} />
        <span>{files.length ? 'Add another' : 'Add photos'}</span>
        <input type="file" accept="image/*" capture="environment" multiple onChange={(e) => onChange([...files, ...Array.from(e.target.files ?? [])])} />
      </label>
    </div>
  );
}

type SaveFn = (a: Omit<QueuedAction, 'clientId' | 'entityId' | 'occurredAt'>, photos: File[]) => Promise<void>;

function TicketScreen({ job, queued, onSave }: { job: TicketJob; queued: QueuedAction[]; onSave: SaveFn }) {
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
  const fix = countdown(t.resolveDueAt);
  const prio = t.priority.toLowerCase();
  return (
    <div className="f-screen">
      <section className={`f-banner b-${prio}`}>
        <div className="f-row">
          <span className="f-banner-no">{t.number}</span>
          <span className={`f-tag st-${status.toLowerCase()} on-dark`}>{STATUS_LABEL[status] ?? status}</span>
        </div>
        <h2>{t.subject}</h2>
        <div className="f-banner-chips">
          <span>{PRIORITY_LABEL[t.priority] ?? t.priority} priority</span>
          {fix && <span className={fix.late || t.resolveBreached ? 'late' : ''}><Icon name="clock" size={14} />Fix {fix.text}</span>}
          {t.contractNumber ? <span>Contract {t.contractNumber}</span> : t.chargeable ? <span>Chargeable</span> : null}
        </div>
      </section>
      <QuickActions site={job.site} reporter={t.reporterContact} />
      {saved && <p className="f-note ok"><Icon name="check" size={18} /> {saved}</p>}

      {!mode && (
        <div className="f-actions">
          {(status === 'NEW' || status === 'WAITING') && (
            <button className="f-primary" onClick={() => commit('IN_PROGRESS', status === 'WAITING' ? 'back at work' : 'started')}>
              <Icon name="play" />{status === 'WAITING' ? 'Resume work' : 'Start work'}
            </button>
          )}
          {status !== 'RESOLVED' && <button className="f-good" onClick={() => setMode('RESOLVED')}><Icon name="check" />Resolve</button>}
          <div className="f-actions-2">
            <button className="f-soft" onClick={() => setMode('note')}><Icon name="camera" />Add note</button>
            {status !== 'WAITING' && status !== 'RESOLVED' && <button className="f-soft amber" onClick={() => setMode('WAITING')}><Icon name="pause" />Put on hold</button>}
          </div>
        </div>
      )}
      {mode && (
        <form className={`f-card f-form m-${mode.toLowerCase()}`} onSubmit={(e) => { e.preventDefault(); commit(mode === 'note' ? null : mode, mode === 'note' ? 'note' : mode === 'WAITING' ? 'on hold' : 'resolved'); }}>
          <h3 className="f-card-h">{mode === 'note' ? 'Add to the ticket' : mode === 'WAITING' ? 'Put on hold' : 'Resolve the ticket'}</h3>
          <label>{mode === 'RESOLVED' ? 'What you did to fix it' : mode === 'WAITING' ? 'What you are waiting for' : 'Note'}
            <textarea rows={4} value={note} onChange={(e) => setNote(e.target.value)} required={mode === 'RESOLVED'} />
          </label>
          <label>Hours worked<input inputMode="decimal" value={hours} onChange={(e) => setHours(e.target.value.replace(/[^0-9.]/g, ''))} placeholder="e.g. 1.5" /></label>
          <PhotoPicker files={photos} onChange={setPhotos} />
          {error && <p className="f-error">{error}</p>}
          <div className="f-actions-2">
            <button type="button" className="f-soft" onClick={() => { setMode(null); setError(null); }}>Cancel</button>
            <button type="submit" className={mode === 'RESOLVED' ? 'f-good' : mode === 'WAITING' ? 'f-amber' : 'f-primary'}>Save</button>
          </div>
        </form>
      )}

      {t.description && (
        <section className="f-card">
          <h3 className="f-card-h">The problem</h3>
          <p className="f-pre">{t.description}</p>
          {t.reportedBy && <p className="f-muted f-small">Reported by {t.reportedBy}</p>}
        </section>
      )}
      <SiteCard site={job.site} />

      {queued.length > 0 && (
        <section className="f-card f-pendcard">
          <h3 className="f-card-h"><Icon name="outbox" size={18} /> Waiting to send</h3>
          {queued.map((q) => <div key={q.clientId} className="f-line"><span className="f-small f-muted">{when(q.occurredAt)}</span> {q.label.split(': ')[1]}{q.note ? `: ${q.note}` : ''}{q.hours ? ` (${q.hours} h)` : ''}</div>)}
        </section>
      )}
      <section className="f-card">
        <h3 className="f-card-h">History</h3>
        <ol className="f-timeline">
          {history.map((u) => (
            <li key={u.id} className={u.toStatus ? `to-${u.toStatus.toLowerCase()}` : ''}>
              <span className="f-small f-muted">{when(u.createdAt)} · {u.createdByName ?? 'System'}{u.fromField ? ' · field' : ''}</span>
              {u.toStatus && <div className="f-small"><strong>{STATUS_LABEL[u.fromStatus ?? ''] ?? u.fromStatus ?? 'Opened'} → {STATUS_LABEL[u.toStatus] ?? u.toStatus}</strong></div>}
              {u.note && <div className="f-pre">{u.note}</div>}
              {u.hours && <div className="f-small">{u.hours} h</div>}
              {!u.toStatus && !u.note && !u.hours && <div className="f-small">Ticket opened</div>}
            </li>
          ))}
        </ol>
      </section>
    </div>
  );
}

const TICK = '✓ ';

/** The visit checklist as tap-to-tick lines; the ticks are kept in the text as "✓ ". */
function Checklist({ text, onChange }: { text: string; onChange: (t: string) => void }) {
  const [editing, setEditing] = useState(!text.trim());
  const lines = text.split('\n').filter((l) => l.trim());
  const done = lines.filter((l) => l.startsWith(TICK)).length;
  if (editing) {
    return (
      <label>Checklist
        <textarea rows={Math.min(12, Math.max(4, text.split('\n').length + 1))} value={text} onChange={(e) => onChange(e.target.value)} placeholder="One step per line" />
        {lines.length > 0 && <button type="button" className="f-link" onClick={() => setEditing(false)}>Done editing</button>}
      </label>
    );
  }
  const toggle = (i: number) => onChange(lines.map((l, j) => (j !== i ? l : l.startsWith(TICK) ? l.slice(TICK.length) : TICK + l)).join('\n'));
  return (
    <div className="f-check">
      <div className="f-row"><span className="f-label">Checklist</span><span className="f-small f-muted">{done} of {lines.length} done</span></div>
      <div className="f-progress"><span style={{ width: `${lines.length ? (done / lines.length) * 100 : 0}%` }} /></div>
      {lines.map((l, i) => {
        const ticked = l.startsWith(TICK);
        return (
          <button type="button" key={i} className={`f-checkitem ${ticked ? 'on' : ''}`} onClick={() => toggle(i)}>
            <span className="box">{ticked && <Icon name="check" size={16} />}</span>{ticked ? l.slice(TICK.length) : l}
          </button>
        );
      })}
      <button type="button" className="f-link" onClick={() => setEditing(true)}>Edit the list</button>
    </div>
  );
}

function VisitScreen({ job, queued, onSave }: { job: VisitJob; queued: QueuedAction[]; onSave: SaveFn }) {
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
  const day = dayCountdown(v.scheduledFor);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    if (!result) { setError('Choose pass, adjusted or fail'); return; }
    if (needsCert && !cert.trim()) { setError(`Give the ${v.kind === 'CALIBRATION' ? 'calibration' : 'verification'} certificate or sticker number`); return; }
    if (hours && !(Number(hours) > 0)) { setError('Hours must be more than 0'); return; }
    await onSave({
      kind: 'VISIT_COMPLETE', targetId: v.id, label: `${v.number}: ${result.toLowerCase()}`, result,
      findings: findings.trim() || null, certificateRef: cert.trim() || null, hours: hours || null,
      checklist: checklist.trim() !== (v.checklist ?? '').trim() ? checklist.trim() : null,
    }, photos);
  }

  return (
    <div className="f-screen">
      <section className={`f-banner k-${v.kind.toLowerCase()}`}>
        <div className="f-row">
          <span className="f-banner-no">{v.number}</span>
          <span className="f-tag on-dark">{KIND_LABEL[v.kind] ?? v.kind}</span>
        </div>
        <h2>{v.title}</h2>
        <div className="f-banner-chips">
          <span className={!done && (v.overdue || day.late) ? 'late' : ''}><Icon name="calendar" size={14} />{done ? 'Done, to send' : day.late ? day.text : `Due ${day.text}`}</span>
          {v.contractNumber && <span>Contract {v.contractNumber}</span>}
        </div>
      </section>
      <QuickActions site={job.site} />
      {done ? (
        <p className="f-note ok"><Icon name="check" size={18} /> Recorded as {done.result?.toLowerCase()} on {when(done.occurredAt)}. {navigator.onLine ? 'Sending now.' : 'It will be sent when you have signal.'}</p>
      ) : (
        <form className="f-card f-form" onSubmit={submit}>
          <Checklist text={checklist} onChange={setChecklist} />
          <div>
            <span className="f-label">Result</span>
            <div className="f-results">
              {([['PASS', 'Pass', 'check'], ['ADJUSTED', 'Adjusted', 'wrench'], ['FAIL', 'Fail', 'alert']] as const).map(([k, l, icon]) => (
                <button type="button" key={k} className={`r-${k.toLowerCase()} ${result === k ? 'on' : ''}`} onClick={() => setResult(k)} aria-pressed={result === k}>
                  <Icon name={icon} size={24} />{l}
                </button>
              ))}
            </div>
            <p className="f-small f-muted">{result === 'ADJUSTED' ? 'Put right on this visit.' : result === 'FAIL' ? 'Needs a follow-up; the office is told.' : result === 'PASS' ? 'Working within tolerance.' : ' '}</p>
          </div>
          <label>Findings<textarea rows={3} value={findings} onChange={(e) => setFindings(e.target.value)} /></label>
          {v.kind !== 'PREVENTIVE' && <label>Certificate or sticker number{needsCert ? '' : ' (optional)'}<input value={cert} onChange={(e) => setCert(e.target.value)} /></label>}
          <label>Hours worked<input inputMode="decimal" value={hours} onChange={(e) => setHours(e.target.value.replace(/[^0-9.]/g, ''))} placeholder="e.g. 2" /></label>
          <PhotoPicker files={photos} onChange={setPhotos} />
          {error && <p className="f-error">{error}</p>}
          <button type="submit" className="f-good"><Icon name="check" />Complete visit</button>
        </form>
      )}
      <SiteCard site={job.site} />
    </div>
  );
}

function Outbox({ local, online, onDismiss }: { local: Local; online: boolean; onDismiss: (id: string) => void }) {
  const count = local.queue.length + local.photos.length;
  return (
    <div className="f-screen">
      {count === 0 && local.problems.length === 0 && <Empty icon="check">Everything has been sent.</Empty>}
      {count > 0 && (
        <section className="f-card f-pendcard">
          <h3 className="f-card-h"><Icon name="outbox" size={18} /> {count} waiting to send</h3>
          <p className="f-small f-muted">{online ? 'Sending as you work.' : 'They go as soon as the phone has signal.'}</p>
          {local.queue.map((q) => <div key={q.clientId} className="f-line"><span className="f-small f-muted">{when(q.occurredAt)}</span> {q.label}</div>)}
          {local.photos.map((p) => <div key={p.id} className="f-line"><Icon name="camera" size={14} /> <span className="f-small f-muted">{when(p.takenAt)}</span> Photo for {p.label} ({Math.round(p.blob.size / 1024)} KB)</div>)}
        </section>
      )}
      {local.problems.length > 0 && (
        <>
          <h2 className="f-h">Not accepted</h2>
          <p className="f-small f-muted f-padx">The ERP would not take these, usually because the office changed the job meanwhile. Tell your service manager, then clear them.</p>
          {local.problems.map((p) => (
            <div key={p.id} className="f-card f-problem">
              <strong><Icon name="alert" size={16} /> {p.label}</strong>
              <div className="f-small">{p.message}</div>
              <button className="f-link" onClick={() => onDismiss(p.id)}>Clear</button>
            </div>
          ))}
        </>
      )}
    </div>
  );
}

function Account({ session, companies, companyId, onCompany, pending, onSignOut }: {
  session: Session; companies: Company[]; companyId?: string; onCompany: (id: string) => void; pending: number; onSignOut: () => void;
}) {
  return (
    <div className="f-screen">
      <section className="f-card f-me">
        <span className="f-avatar big">{initials(session.name)}</span>
        <div><strong>{session.name}</strong><span className="f-muted f-small">{session.email}</span><span className="f-muted f-small">{session.tenant}</span></div>
      </section>
      {companies.length > 1 && (
        <section className="f-card">
          <label>Company<select value={companyId} onChange={(e) => onCompany(e.target.value)}>{companies.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}</select></label>
        </section>
      )}
      <a className="f-card f-menu" href="/"><Icon name="external" /> Open the full ERP</a>
      <button className="f-card f-menu danger" onClick={onSignOut}><Icon name="logout" /> Sign out{pending ? ` (${pending} not sent)` : ''}</button>
    </div>
  );
}
