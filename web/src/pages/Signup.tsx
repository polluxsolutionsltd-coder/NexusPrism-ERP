import { useEffect, useState, type FormEvent } from 'react';
import { api, type CountryPack } from '../api';

interface SignupStatus {
  enabled: boolean;
  trialDays: number;
  countries: CountryPack[];
}

/** Whether firms may create their own workspace; false until the server says so. */
export function useSignupOpen() {
  const [open, setOpen] = useState(false);
  useEffect(() => {
    api.get<SignupStatus>('/api/v1/signup').then((s) => setOpen(s.enabled), () => setOpen(false));
  }, []);
  return open;
}

/** "Acme Weighing Ltd" becomes "acme-weighing". */
function slugFrom(name: string) {
  return name.toLowerCase().replace(/\b(ltd|limited|plc|llc|inc|co)\b\.?/g, '').replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '').slice(0, 40);
}

/** A firm creates its own workspace: its company, its administrator, and a free trial. */
export function Signup({ onBack, onSignedIn }: { onBack: () => void; onSignedIn: (token: string) => void }) {
  const [status, setStatus] = useState<SignupStatus | null>(null);
  const [f, setF] = useState({ companyName: '', slug: '', countryCode: 'KE', baseCurrency: 'KES', taxPin: '', fullName: '',
    email: '', password: '', acceptTerms: false, website: '' });
  const [slugEdited, setSlugEdited] = useState(false);
  const [slugCheck, setSlugCheck] = useState<{ slug: string; available: boolean; reason: string | null } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.get<SignupStatus>('/api/v1/signup').then(setStatus, (e) => setError((e as Error).message));
  }, []);

  // Check the workspace address a moment after typing stops.
  useEffect(() => {
    if (!status?.enabled || f.slug.length < 3) {
      setSlugCheck(null);
      return;
    }
    const t = setTimeout(() => {
      api.get<{ slug: string; available: boolean; reason: string | null }>(`/api/v1/signup/check?slug=${encodeURIComponent(f.slug)}`)
        .then(setSlugCheck, () => setSlugCheck(null));
    }, 400);
    return () => clearTimeout(t);
  }, [f.slug, status?.enabled]);

  const pack = status?.countries.find((c) => c.code === f.countryCode);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const done = await api.post<{ slug: string; email: string }>('/api/v1/signup', f);
      const res = await api.login(done.slug, done.email, f.password);
      onSignedIn(res.accessToken);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  if (status && !status.enabled) {
    return (
      <main className="card narrow">
        <img className="login-logo" src="/logo-full.png" alt="NexusPrism ERP" />
        <p>Sign-up is not open at the moment. Ask your NexusPrism contact for a workspace.</p>
        <button className="link" onClick={onBack}>Back to sign in</button>
      </main>
    );
  }

  return (
    <main className="card signup">
      <img className="login-logo" src="/logo-full.png" alt="NexusPrism ERP — Manage your enterprise" />
      <h2>Start your free trial</h2>
      <p className="muted small">
        {status ? `${status.trialDays} days, everything included.` : ''} Your own workspace for sales, purchasing, projects,
        stock, payroll and the books, set up for your country&apos;s taxes.
      </p>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Company name
          <input value={f.companyName} required autoFocus onChange={(e) => setF({ ...f, companyName: e.target.value,
            slug: slugEdited ? f.slug : slugFrom(e.target.value) })} />
        </label>
        <label className="wide">Workspace address (you sign in with it)
          <input value={f.slug} required onChange={(e) => { setSlugEdited(true); setF({ ...f, slug: e.target.value.toLowerCase().replace(/[^a-z0-9-]/g, '') }); }} />
          {slugCheck && slugCheck.slug === f.slug && (
            <span className={slugCheck.available ? 'ok-text small' : 'error small'}>{slugCheck.available ? 'Available' : slugCheck.reason}</span>
          )}
        </label>
        <label>Country
          <select value={f.countryCode} onChange={(e) => {
            const p = status?.countries.find((c) => c.code === e.target.value);
            setF({ ...f, countryCode: e.target.value, baseCurrency: p?.defaultCurrency ?? f.baseCurrency });
          }}>
            {(status?.countries ?? []).map((c) => <option key={c.code} value={c.code}>{c.name}</option>)}
          </select>
        </label>
        <label>Currency of the books<input value={f.baseCurrency} maxLength={3} required onChange={(e) => setF({ ...f, baseCurrency: e.target.value.toUpperCase() })} /></label>
        <label className="wide">{pack?.taxIdLabel ?? 'Tax number'} (optional)<input value={f.taxPin} onChange={(e) => setF({ ...f, taxPin: e.target.value.toUpperCase() })} /></label>
        <label className="wide">Your name<input value={f.fullName} required onChange={(e) => setF({ ...f, fullName: e.target.value })} /></label>
        <label className="wide">Work email<input type="email" value={f.email} required onChange={(e) => setF({ ...f, email: e.target.value })} /></label>
        <label className="wide">Password
          <input type="password" value={f.password} required minLength={12} onChange={(e) => setF({ ...f, password: e.target.value })} />
          <span className="muted small">At least 12 characters, with letters and digits or symbols.</span>
        </label>
        {/* Left empty by people; robots fill it in. */}
        <label className="hp" aria-hidden="true">Website<input tabIndex={-1} autoComplete="off" value={f.website} onChange={(e) => setF({ ...f, website: e.target.value })} /></label>
        <label className="check wide"><input type="checkbox" checked={f.acceptTerms} onChange={(e) => setF({ ...f, acceptTerms: e.target.checked })} required /> I accept the terms of service and the privacy policy</label>
        {error && <p className="error wide">{error}</p>}
        <div className="wide"><button type="submit" disabled={busy || (slugCheck !== null && slugCheck.slug === f.slug && !slugCheck.available)}>{busy ? 'Setting up your workspace…' : 'Create my workspace'}</button></div>
      </form>
      <p className="signup-link">Already have a workspace? <button className="link" onClick={onBack}>Sign in</button></p>
    </main>
  );
}
