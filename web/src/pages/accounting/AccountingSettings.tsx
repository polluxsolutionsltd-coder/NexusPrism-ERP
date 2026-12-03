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

  async function changeLine(l: { id: string; name: string; isActive: boolean }, patch: { name?: string; isActive?: boolean }) {
    setError(null);
    try {
      await api.put(`/api/v1/accounting/business-lines/${l.id}`, { name: l.name, isActive: l.isActive, ...patch });
      businessLines.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  function renameLine(l: { id: string; name: string; isActive: boolean }) {
    const name = prompt('New name for this business line', l.name);
    if (name && name.trim() && name !== l.name) changeLine(l, { name: name.trim() });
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
      <p className="muted">
        Every quotation, invoice, receipt, purchase order, bill and payment names the business line it belongs to, and it is
        printed on the document. Lines without their own business line take the document's, so profit and loss splits by line
        of business. Business lines are shared by all companies; one that is switched off can no longer be chosen.
      </p>
      <table>
        <thead><tr><th>Code</th><th>Name</th><th>Status</th>{manage && <th />}</tr></thead>
        <tbody>
          {(businessLines.data ?? []).map((l) => (
            <tr key={l.id}>
              <td>{l.code}</td><td>{l.name}</td><td><StatusTag status={l.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              {manage && (
                <td>
                  <button type="button" className="link" onClick={() => renameLine(l)}>Rename</button>{' '}
                  <button type="button" className="link" onClick={() => changeLine(l, { isActive: !l.isActive })}>{l.isActive ? 'Switch off' : 'Switch on'}</button>
                </td>
              )}
            </tr>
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
