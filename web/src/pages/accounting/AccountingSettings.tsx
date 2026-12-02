import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { ErrorText, PageHeader, StatusTag } from '../../components/ui';
import { useAccountingLookups } from './lookups';

export function AccountingSettings() {
  const { api, entity, can, refreshEntities } = useSession();
  const { businessLines } = useAccountingLookups();
  const [lockDate, setLockDate] = useState(entity!.booksLockedUntil ?? '');
  const [line, setLine] = useState({ code: '', name: '' });
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState<string | null>(null);
  const manage = can('accounting.manage');

  async function saveLock(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put('/api/v1/accounting/lock-date', { entityId: entity!.id, lockedUntil: lockDate || null });
      setSaved(lockDate ? `Books locked up to ${lockDate}.` : 'Books unlocked.');
      refreshEntities();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function addLine(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/accounting/business-lines', line);
      setLine({ code: '', name: '' });
      businessLines.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`Lock date · ${entity!.name}`} />
      <p className="muted">Journals and documents dated on or before the lock date are refused, so closed months cannot change.</p>
      <form onSubmit={saveLock} className="grid-form">
        <label>Locked up to<input type="date" value={lockDate} onChange={(e) => setLockDate(e.target.value)} disabled={!manage} /></label>
        {manage && <div className="form-actions"><button type="submit">Save lock date</button></div>}
      </form>
      {saved && <p className="muted">{saved}</p>}

      <PageHeader title="Business lines" />
      <p className="muted">Every journal line can carry a business line, so profit and loss can be split by line of business. They are shared by all companies.</p>
      <table>
        <thead><tr><th>Code</th><th>Name</th><th>Status</th></tr></thead>
        <tbody>
          {(businessLines.data ?? []).map((l) => (
            <tr key={l.id}><td>{l.code}</td><td>{l.name}</td><td><StatusTag status={l.isActive ? 'ACTIVE' : 'INACTIVE'} /></td></tr>
          ))}
        </tbody>
      </table>
      {manage && (
        <form onSubmit={addLine} className="grid-form">
          <label>Code<input value={line.code} onChange={(e) => setLine({ ...line, code: e.target.value })} placeholder="e.g. TELEMATICS" required /></label>
          <label className="wide">Name<input value={line.name} onChange={(e) => setLine({ ...line, name: e.target.value })} required /></label>
          <div className="form-actions"><button type="submit">Add business line</button></div>
        </form>
      )}
      <ErrorText error={error} />
    </>
  );
}
