import { useState, type FormEvent } from 'react';
import type { CountryPack } from '../api';
import { useLoad } from '../hooks';
import { useSession } from '../session';
import { ErrorText, Panel, StatusTag } from '../components/ui';
import { CompanyLogo } from '../components/CompanyLogo';
import { CompanyProfile } from './CompanyProfile';
import { Users } from './Users';
import { RolesAndPermissions } from './Roles';
import { MyProfile } from './Profile';
import { BrandingSettings } from './BrandingSettings';

export function Overview() {
  const { entities, can } = useSession();
  const [profileId, setProfileId] = useState<string | null>(null);
  const profile = entities.find((e) => e.id === profileId) ?? null;
  const [adding, setAdding] = useState(false);

  // Company details (tax PIN, locked books) are for administrators and finance; everyone else
  // sees their own profile and the parts of the ERP their roles open.
  const companies = can('entities.manage') || can('accounting.read');
  return (
    <>
      {can('entities.manage') && <GettingStarted />}
      <MyProfile />
      {companies && <section>
        <h2>Companies</h2>
        {profile && <CompanyProfile key={profile.id} entity={profile} onClose={() => setProfileId(null)} />}
        <p className="muted small">Select a company to see its profile, logo and the details printed on its documents.</p>
        {can('entities.manage') && (adding
          ? <NewCompany onClose={() => setAdding(false)} />
          : <p><button onClick={() => setAdding(true)}>Add a company</button></p>)}
        <table className="clickable">
          <thead>
            <tr><th>Logo</th><th>Code</th><th>Name</th><th>Tax PIN</th><th>Currency</th><th>Country</th><th>Books locked to</th><th>Status</th></tr>
          </thead>
          <tbody>
            {entities.map((e) => (
              <tr key={e.id} onClick={() => setProfileId(e.id)}>
                <td><CompanyLogo entity={e} className="company-logo" /></td>
                <td>{e.code}</td><td>{e.name}</td><td>{e.taxPin ?? '—'}</td><td>{e.baseCurrency}</td><td>{e.countryPack?.name ?? e.countryCode}</td>
                <td>{e.booksLockedUntil ?? '—'}</td><td><StatusTag status={e.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </section>}

      {can('entities.manage') && <BrandingSettings />}
      {can('users.read') && <Users />}
      {can('roles.read') && <RolesAndPermissions />}
    </>
  );
}

/** Adds a company to the group, in one of the countries the ERP has a tax pack for. */
function NewCompany({ onClose }: { onClose: () => void }) {
  const { api, refreshEntities } = useSession();
  const packs = useLoad(() => api.get<CountryPack[]>('/api/v1/country-packs'), []);
  const [f, setF] = useState({ code: '', name: '', taxPin: '', countryCode: 'KE', baseCurrency: 'KES' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const pack = packs.data?.find((p) => p.code === f.countryCode);

  async function save(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await api.post('/api/v1/legal-entities', { ...f, taxPin: f.taxPin || null });
      refreshEntities();
      onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title="Add a company" onClose={onClose}>
      <form className="grid-form" onSubmit={save}>
        <label>Country
          <select value={f.countryCode} onChange={(e) => {
            const p = packs.data?.find((x) => x.code === e.target.value);
            setF({ ...f, countryCode: e.target.value, baseCurrency: p?.defaultCurrency ?? f.baseCurrency });
          }}>
            {(packs.data ?? []).map((p) => <option key={p.code} value={p.code}>{p.name}</option>)}
          </select>
        </label>
        <label>Currency of its books<input value={f.baseCurrency} maxLength={3} required onChange={(e) => setF({ ...f, baseCurrency: e.target.value.toUpperCase() })} /></label>
        <label>Code<input value={f.code} maxLength={10} required placeholder="e.g. PUG" onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} /></label>
        <label>Company name<input value={f.name} required onChange={(e) => setF({ ...f, name: e.target.value })} /></label>
        <label>{pack?.taxIdLabel ?? 'Tax number'}<input value={f.taxPin} onChange={(e) => setF({ ...f, taxPin: e.target.value.toUpperCase() })} /></label>
        {pack && (
          <p className="muted small wide">
            {pack.taxName} is collected by {pack.taxAuthority}. {pack.notes}
            {!pack.payroll && ' Payroll is not available for this country yet.'}
          </p>
        )}
        <div className="wide"><button disabled={busy}>Add company</button></div>
        <ErrorText error={error} />
      </form>
    </Panel>
  );
}

interface Onboarding {
  signupSource: string;
  trialEndsAt: string | null;
  steps: { key: string; label: string; hint: string; link: string; done: boolean }[];
  complete: boolean;
}

/** The first steps in a new workspace, until they are done or the checklist is hidden. */
function GettingStarted() {
  const { api, can } = useSession();
  const d = useLoad(() => api.get<Onboarding>('/api/v1/onboarding'), []);
  const [hidden, setHidden] = useState(() => localStorage.getItem('nexusprism.onboarding.hidden') === '1');
  if (!d.data || hidden) return null;
  const o = d.data;
  const daysLeft = o.trialEndsAt ? Math.ceil((new Date(o.trialEndsAt).getTime() - Date.now()) / 86400000) : null;
  if (o.complete && daysLeft === null) return null;
  const done = o.steps.filter((s) => s.done).length;
  return (
    <section className="panel onboarding">
      <div className="panel-head">
        <h3>Getting started · {done} of {o.steps.length} done</h3>
        <button className="link" onClick={() => { localStorage.setItem('nexusprism.onboarding.hidden', '1'); setHidden(true); }}>Hide</button>
      </div>
      {daysLeft !== null && daysLeft > 0 && <p className="inline-note">Your free trial has {daysLeft} day{daysLeft === 1 ? '' : 's'} left.{can('billing.manage') && <> <a href="#/billing">See plans</a></>}</p>}
      <ol>
        {o.steps.map((s) => (
          <li key={s.key} className={s.done ? 'done' : undefined}>
            {s.done ? s.label : <a href={s.link}>{s.label}</a>} <span className="muted small">{s.hint}</span>
          </li>
        ))}
      </ol>
    </section>
  );
}
