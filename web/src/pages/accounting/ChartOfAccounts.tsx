import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { useAccountingLookups } from './lookups';
import type { Account } from './types';

const TYPES = ['ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE'] as const;

export function ChartOfAccounts() {
  const { api, entity, can } = useSession();
  const { accounts } = useAccountingLookups();
  const [adding, setAdding] = useState(false);
  const [form, setForm] = useState({ code: '', name: '', type: 'EXPENSE', isBank: false });
  const [error, setError] = useState<string | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.post('/api/v1/accounting/accounts', { ...form, entityId: entity!.id });
      setForm({ code: '', name: '', type: 'EXPENSE', isBank: false });
      setAdding(false);
      accounts.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function toggle(a: Account) {
    try {
      await api.put(`/api/v1/accounting/accounts/${a.id}`, { name: a.name, isActive: !a.isActive });
      accounts.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`Chart of accounts · ${entity!.name}`}>
        {can('accounting.manage') && !adding && <button onClick={() => setAdding(true)}>Add account</button>}
      </PageHeader>
      {adding && (
        <Panel title="New account" onClose={() => setAdding(false)}>
          <form onSubmit={submit} className="grid-form">
            <label>Code<input value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value })} required /></label>
            <label className="wide">Name<input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required /></label>
            <label>
              Type
              <select value={form.type} onChange={(e) => setForm({ ...form, type: e.target.value })}>
                {TYPES.map((t) => <option key={t}>{t}</option>)}
              </select>
            </label>
            {form.type === 'ASSET' && (
              <label className="check">
                <input type="checkbox" checked={form.isBank} onChange={(e) => setForm({ ...form, isBank: e.target.checked })} />
                Bank, cash or M-PESA account
              </label>
            )}
            <div className="form-actions"><button type="submit">Save account</button></div>
          </form>
        </Panel>
      )}
      <ErrorText error={error ?? accounts.error} />
      {!accounts.data ? (
        <Loading what="accounts" />
      ) : (
        TYPES.map((type) => (
          <section key={type}>
            <h3 className="group-title">{type.charAt(0) + type.slice(1).toLowerCase()}</h3>
            <table>
              <thead>
                <tr><th style={{ width: '6rem' }}>Code</th><th>Name</th><th>Used for</th><th>Status</th>{can('accounting.manage') && <th />}</tr>
              </thead>
              <tbody>
                {accounts.data!.filter((a) => a.type === type).map((a) => (
                  <tr key={a.id} className={a.isActive ? '' : 'inactive'}>
                    <td>{a.code}</td>
                    <td>{a.name}</td>
                    <td className="muted">{[a.systemKey, a.isBank ? 'BANK' : null].filter(Boolean).join(', ').replaceAll('_', ' ')}</td>
                    <td><StatusTag status={a.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
                    {can('accounting.manage') && (
                      <td className="num">
                        <button type="button" className="link" onClick={() => toggle(a)}>{a.isActive ? 'Deactivate' : 'Activate'}</button>
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
        ))
      )}
    </>
  );
}
