import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Attachments } from '../../components/Attachments';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import type { Supplier } from './types';

const blank = { code: '', name: '', kraPin: '', email: '', phone: '', address: '', bankDetails: '', currency: 'KES', paymentTermsDays: '30', isActive: true };

export function Suppliers() {
  const { api, entity, entities, can } = useSession();
  const list = useLoad(() => api.get<{ supplier: Supplier; balance: number }[]>(`/api/v1/purchasing/suppliers?entityId=${entity!.id}`), [entity!.id]);
  const [editing, setEditing] = useState<Supplier | 'new' | null>(null);
  const [form, setForm] = useState(blank);
  const [error, setError] = useState<string | null>(null);

  function open(c: Supplier | 'new') {
    setEditing(c);
    setError(null);
    setForm(c === 'new' ? blank : {
      code: c.code, name: c.name, kraPin: c.kraPin ?? '', email: c.email ?? '', phone: c.phone ?? '', address: c.address ?? '', bankDetails: c.bankDetails ?? '',
      currency: c.currency, paymentTermsDays: String(c.paymentTermsDays), isActive: c.isActive,
    });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...form, paymentTermsDays: Number(form.paymentTermsDays), email: form.email || null };
    try {
      if (editing === 'new') await api.post('/api/v1/purchasing/suppliers', body);
      else await api.put(`/api/v1/purchasing/suppliers/${(editing as Supplier).id}`, body);
      setEditing(null);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const internalName = (id: string | null) => entities.find((e) => e.id === id)?.name;

  return (
    <>
      <PageHeader title="Suppliers">
        {can('purchasing.manage') && !editing && <button onClick={() => open('new')}>Add supplier</button>}
      </PageHeader>
      <p className="inline-note">Suppliers are shared by every company in the group. Balances are what {entity!.name} owes each.</p>
      {editing && (
        <Panel title={editing === 'new' ? 'New supplier' : `Edit ${form.name}`} onClose={() => setEditing(null)}>
          <form onSubmit={submit} className="grid-form">
            <label>Code<input value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value })} disabled={editing !== 'new'} required /></label>
            <label className="wide">Name<input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required /></label>
            <label>KRA PIN<input value={form.kraPin} onChange={(e) => setForm({ ...form, kraPin: e.target.value })} placeholder="P051234567X" /></label>
            <label>Email<input type="email" value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} /></label>
            <label>Phone<input value={form.phone} onChange={(e) => setForm({ ...form, phone: e.target.value })} /></label>
            <label>Currency<input value={form.currency} maxLength={3} onChange={(e) => setForm({ ...form, currency: e.target.value.toUpperCase() })} /></label>
            <label>Payment terms (days)<input type="number" min={0} max={365} value={form.paymentTermsDays} onChange={(e) => setForm({ ...form, paymentTermsDays: e.target.value })} /></label>
            <label className="full">Bank or M-PESA payment details<input value={form.bankDetails} onChange={(e) => setForm({ ...form, bankDetails: e.target.value })} placeholder="Bank, branch and account, or paybill and account" /></label>
            <label className="full">Address<input value={form.address} onChange={(e) => setForm({ ...form, address: e.target.value })} /></label>
            {editing !== 'new' && (
              <label className="check"><input type="checkbox" checked={form.isActive} onChange={(e) => setForm({ ...form, isActive: e.target.checked })} />Active</label>
            )}
            <ErrorText error={error} />
            <div className="form-actions"><button type="submit">Save supplier</button></div>
          </form>
          {editing !== 'new' && (
            <>
              <h4>Files</h4>
              <Attachments recordType="SUPPLIER" recordId={(editing as Supplier).id} manage
                intro="Contracts, framework agreements, registration documents and other files." />
            </>
          )}
        </Panel>
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading what="suppliers" /> : list.data.length === 0 ? <Empty>No suppliers yet.</Empty> : (
        <table className={can('purchasing.manage') ? 'clickable' : ''}>
          <thead><tr><th>Code</th><th>Name</th><th>KRA PIN</th><th>Currency</th><th>Terms</th><th className="num">Balance ({entity!.baseCurrency})</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map(({ supplier: c, balance }) => (
              <tr key={c.id} onClick={() => can('purchasing.manage') && open(c)}>
                <td>{c.code}</td>
                <td>{c.name}{c.internalEntityId && <span className="tag tone-info">group: {internalName(c.internalEntityId)}</span>}</td>
                <td>{c.kraPin ?? ''}</td><td>{c.currency}</td><td>{c.paymentTermsDays} days</td>
                <td className="num">{Number(balance) ? money(balance) : ''}</td>
                <td><StatusTag status={c.isActive ? 'ACTIVE' : 'INACTIVE'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
