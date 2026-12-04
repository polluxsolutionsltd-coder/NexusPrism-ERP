import { useRef, useState, type FormEvent } from 'react';
import type { LegalEntity } from '../api';
import { useSession } from '../session';
import { CompanyLogo } from '../components/CompanyLogo';
import { ErrorText, Panel } from '../components/ui';

/** A company's profile: the logo and details printed on every document it issues. */
export function CompanyProfile({ entity, onClose }: { entity: LegalEntity; onClose: () => void }) {
  const { api, can, refreshEntities } = useSession();
  const canEdit = can('entities.manage');
  const [form, setForm] = useState({
    name: entity.name,
    taxPin: entity.taxPin ?? '',
    address: entity.address ?? '',
    phone: entity.phone ?? '',
    email: entity.email ?? '',
    website: entity.website ?? '',
    paymentDetails: entity.paymentDetails ?? '',
  });
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const fileInput = useRef<HTMLInputElement>(null);

  const set = (key: keyof typeof form) => (e: { target: { value: string } }) => setForm({ ...form, [key]: e.target.value });

  async function run(fn: () => Promise<unknown>, done: string) {
    setBusy(true);
    setError(null);
    setSaved(null);
    try {
      await fn();
      refreshEntities();
      setSaved(done);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  function save(e: FormEvent) {
    e.preventDefault();
    void run(() => api.put(`/api/v1/legal-entities/${entity.id}`, form), 'Profile saved.');
  }

  function upload(file: File | undefined) {
    if (!file) return;
    if (file.size > 5 * 1024 * 1024) {
      setError('The logo must be 5 MB or smaller.');
      return;
    }
    void run(() => api.putFile(`/api/v1/legal-entities/${entity.id}/logo`, file), 'Logo updated.');
    if (fileInput.current) fileInput.current.value = '';
  }

  return (
    <Panel title={`Company profile · ${entity.name}`} onClose={onClose}>
      <div className="profile">
        <div className="profile-logo">
          <div className="logo-frame">
            <CompanyLogo entity={entity} />
          </div>
          {canEdit && (
            <div className="actions">
              <input
                ref={fileInput}
                type="file"
                accept="image/png,image/jpeg"
                hidden
                onChange={(e) => upload(e.target.files?.[0])}
              />
              <button type="button" className="secondary" disabled={busy} onClick={() => fileInput.current?.click()}>
                {entity.logoUpdatedAt ? 'Replace logo' : 'Upload logo'}
              </button>
              {entity.logoUpdatedAt && (
                <button type="button" className="link" disabled={busy}
                  onClick={() => run(() => api.del(`/api/v1/legal-entities/${entity.id}/logo`), 'Logo removed.')}>
                  Remove
                </button>
              )}
            </div>
          )}
          <p className="muted small">The logo and these details appear on this company's quotations, invoices, orders and other documents. PNG or JPEG, up to 5 MB.</p>
        </div>

        <form className="grid-form" onSubmit={save}>
          <label>Company name<input value={form.name} onChange={set('name')} required disabled={!canEdit} /></label>
          <label>{entity.countryPack?.taxIdLabel ?? 'Tax number'}<input value={form.taxPin} onChange={set('taxPin')} placeholder={entity.countryCode === 'KE' ? 'e.g. P051234567X' : undefined} disabled={!canEdit} /></label>
          <label className="wide">Address<textarea rows={2} value={form.address} onChange={set('address')} placeholder="Building, street, P.O. Box, town" disabled={!canEdit} /></label>
          <label>Phone<input value={form.phone} onChange={set('phone')} disabled={!canEdit} /></label>
          <label>Email<input type="email" value={form.email} onChange={set('email')} disabled={!canEdit} /></label>
          <label>Website<input value={form.website} onChange={set('website')} disabled={!canEdit} /></label>
          <label className="wide">
            Payment details (printed on quotations and invoices)
            <textarea rows={3} value={form.paymentDetails} onChange={set('paymentDetails')} placeholder="Bank, branch, account name and number; M-PESA paybill" disabled={!canEdit} />
          </label>
          <ErrorText error={error} />
          {saved && <p className="success">{saved}</p>}
          {canEdit && <div className="form-actions"><button type="submit" disabled={busy}>Save profile</button></div>}
        </form>
      </div>
    </Panel>
  );
}
