import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { money } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel, StatusTag } from '../../components/ui';
import { WAREHOUSE_KINDS, type ProjectOption, type Warehouse } from './types';

const blank = { code: '', name: '', kind: 'STORE', projectId: '', custodian: '', isActive: true };

export function Warehouses() {
  const { api, entity, can } = useSession();
  const list = useLoad(() => api.get<Warehouse[]>(`/api/v1/inventory/warehouses?entityId=${entity!.id}`), [entity!.id]);
  const projects = useLoad(() => (can('projects.read') ? api.get<ProjectOption[]>(`/api/v1/projects?entityId=${entity!.id}`) : undefined), [entity!.id]);
  const [editing, setEditing] = useState<Warehouse | 'new' | null>(null);
  const [form, setForm] = useState(blank);
  const [error, setError] = useState<string | null>(null);

  function open(w: Warehouse | 'new') {
    setEditing(w);
    setError(null);
    setForm(w === 'new' ? blank : { code: w.code, name: w.name, kind: w.kind, projectId: w.projectId ?? '', custodian: w.custodian ?? '', isActive: w.isActive });
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    const body = { ...form, entityId: entity!.id, projectId: form.projectId || null, custodian: form.custodian || null };
    try {
      if (editing === 'new') await api.post('/api/v1/inventory/warehouses', body);
      else await api.put(`/api/v1/inventory/warehouses/${(editing as Warehouse).id}`, body);
      setEditing(null);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <>
      <PageHeader title={`Warehouses and vans · ${entity!.name}`}>
        {can('inventory.manage') && !editing && <button onClick={() => open('new')}>Add warehouse</button>}
      </PageHeader>
      {editing && (
        <Panel title={editing === 'new' ? 'New warehouse' : `Edit ${form.code}`} onClose={() => setEditing(null)}>
          <form onSubmit={submit} className="grid-form">
            <label>Code<input value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} disabled={editing !== 'new'} required /></label>
            <label className="wide">Name<input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} required /></label>
            <label>Kind
              <select value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value })}>
                {WAREHOUSE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
              </select>
            </label>
            {form.kind === 'SITE' && (
              <label className="wide">Project
                <select value={form.projectId} onChange={(e) => setForm({ ...form, projectId: e.target.value })}>
                  <option value="">None</option>
                  {(projects.data ?? []).map((p) => <option key={p.id} value={p.id}>{p.number} · {p.name}</option>)}
                </select>
              </label>
            )}
            <label>{form.kind === 'VAN' ? 'Driver or technician' : 'Storekeeper'}<input value={form.custodian} onChange={(e) => setForm({ ...form, custodian: e.target.value })} /></label>
            {editing !== 'new' && <label className="check"><input type="checkbox" checked={form.isActive} onChange={(e) => setForm({ ...form, isActive: e.target.checked })} />Open</label>}
            <ErrorText error={error} />
            <div className="form-actions"><button type="submit">Save warehouse</button></div>
          </form>
        </Panel>
      )}
      <ErrorText error={list.error} />
      {!list.data ? <Loading /> : list.data.length === 0 ? <Empty>No warehouses yet. Add the main store first, then any vans and project sites.</Empty> : (
        <table className={can('inventory.manage') ? 'clickable' : ''}>
          <thead><tr><th>Code</th><th>Name</th><th>Kind</th><th>Project</th><th>Custodian</th><th className="num">Stock value</th><th>Status</th></tr></thead>
          <tbody>
            {list.data.map((w) => (
              <tr key={w.id} onClick={() => can('inventory.manage') && open(w)}>
                <td>{w.code}</td><td>{w.name}</td><td>{WAREHOUSE_KINDS.find((k) => k[0] === w.kind)?.[1]}</td>
                <td>{w.projectNumber ?? ''}</td><td>{w.custodian ?? ''}</td>
                <td className="num">{money(w.value)}</td>
                <td><StatusTag status={w.isActive ? 'ACTIVE' : 'CLOSED'} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}
