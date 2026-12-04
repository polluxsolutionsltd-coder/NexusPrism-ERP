import { useState, type KeyboardEvent } from 'react';
import { useSession } from '../session';
import { ErrorText, Panel } from './ui';
import { PendingFiles, pendingTooBig, uploadPending, type PendingFile } from './Attachments';

export interface CreatedCustomer {
  id: string;
  code: string;
  name: string;
  isActive: boolean;
}

/** A short code from the name, e.g. "Kenya Ports Authority" → "KPA". */
export function suggestCode(name: string) {
  const words = name.toUpperCase().replace(/[^A-Z0-9 ]/g, ' ').split(/\s+/).filter((w) => w && !['LTD', 'LIMITED', 'THE', 'OF', 'AND', 'PLC'].includes(w));
  const code = words.length > 1 ? words.map((w) => w[0]).join('') : (words[0] ?? '').slice(0, 8);
  return code.length >= 2 ? code.slice(0, 20) : '';
}

/**
 * Adds a customer without leaving the project or tender being entered, with its KYC
 * documents. Not a <form>, because it sits inside the project or tender form.
 */
export function NewCustomerPanel({ initialName, onClose, onCreated }: {
  initialName?: string;
  onClose: () => void;
  onCreated: (c: CreatedCustomer) => void;
}) {
  const { api } = useSession();
  const [f, setF] = useState({
    name: initialName ?? '', code: suggestCode(initialName ?? ''), kraPin: '', email: '', phone: '', address: '',
    currency: 'KES', paymentTermsDays: '30',
  });
  const [codeTouched, setCodeTouched] = useState(false);
  const [files, setFiles] = useState<PendingFile[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const set = (p: Partial<typeof f>) => setF({ ...f, ...p });

  async function save() {
    if (!f.name.trim() || !f.code.trim()) {
      setError('Give the customer a name and a code');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const c = await api.post<CreatedCustomer>('/api/v1/sales/customers', {
        ...f, paymentTermsDays: Number(f.paymentTermsDays), email: f.email || null,
      });
      const problem = files.length ? await uploadPending(api, 'CUSTOMER', c.id, files) : null;
      if (problem) alert(problem);
      onCreated(c);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  // Enter saves this customer instead of submitting the form around it.
  const onKey = (e: KeyboardEvent) => {
    if (e.key === 'Enter' && (e.target as HTMLElement).tagName === 'INPUT') {
      e.preventDefault();
      save();
    }
  };

  return (
    <Panel title="New customer" onClose={onClose}>
      <div className="grid-form" onKeyDown={onKey}>
        <label className="wide">Name<input value={f.name} autoFocus onChange={(e) => set({ name: e.target.value, ...(codeTouched ? {} : { code: suggestCode(e.target.value) }) })} placeholder="e.g. Kenya Ports Authority" /></label>
        <label>Code<input value={f.code} onChange={(e) => { setCodeTouched(true); set({ code: e.target.value.toUpperCase() }); }} placeholder="e.g. KPA" /></label>
        <label>KRA PIN<input value={f.kraPin} onChange={(e) => set({ kraPin: e.target.value.toUpperCase() })} placeholder="P051234567X" /></label>
        <label>Email<input type="email" value={f.email} onChange={(e) => set({ email: e.target.value })} /></label>
        <label>Phone<input value={f.phone} onChange={(e) => set({ phone: e.target.value })} /></label>
        <label>Currency<input value={f.currency} maxLength={3} onChange={(e) => set({ currency: e.target.value.toUpperCase() })} /></label>
        <label>Payment terms (days)<input type="number" min={0} max={365} value={f.paymentTermsDays} onChange={(e) => set({ paymentTermsDays: e.target.value })} /></label>
        <label className="full">Address<input value={f.address} onChange={(e) => set({ address: e.target.value })} /></label>
        <PendingFiles files={files} onChange={setFiles} defaultKind="KYC_INCORPORATION" label="KYC documents"
          hint="Certificate of incorporation, CR12, KRA PIN and tax compliance certificates, director IDs, bank letter." />
        <ErrorText error={error} />
        <div className="form-actions">
          <button type="button" onClick={save} disabled={busy || pendingTooBig(files)}>{busy ? 'Saving…' : 'Save customer'}</button>
        </div>
      </div>
    </Panel>
  );
}
