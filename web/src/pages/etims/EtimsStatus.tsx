import { useState } from 'react';
import { ApiError } from '../../api';
import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import { ErrorText, StatusTag } from '../../components/ui';
import type { Submission } from './types';

/** The eTIMS state of one posted invoice, shown on the invoice. */
export function EtimsStatus({ invoiceId }: { invoiceId: string }) {
  const { api, can } = useSession();
  const s = useLoad(
    () => api.get<Submission>(`/api/v1/etims/invoices/${invoiceId}`).catch((e) => {
      if (e instanceof ApiError && e.status === 404) return null;
      throw e;
    }),
    [invoiceId],
  );
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (!s.data) return null;
  const d = s.data;

  async function resend() {
    setBusy(true);
    setError(null);
    try {
      await api.post(`/api/v1/etims/submissions/${d.id}/send`);
      s.reload();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="etims-box">
      <div className="detail-grid">
        <div><span>KRA eTIMS</span><StatusTag status={d.status} />{d.mode === 'SIMULATOR' && <span className="tag tone-neutral">simulated</span>}</div>
        <div><span>eTIMS invoice no.</span>{d.etimsNumber}</div>
        {d.receiptSignature && <div><span>Receipt signature</span><code>{d.receiptSignature}</code></div>}
        {d.sdcId && <div><span>Control unit</span>{d.sdcId}</div>}
        {d.internalData && <div><span>Internal data</span><code>{d.internalData}</code></div>}
        {d.verificationUrl && <div><span>Verify</span><a href={d.verificationUrl} target="_blank" rel="noreferrer">KRA receipt link</a></div>}
      </div>
      {d.lastError && <p className="error">{d.lastError}</p>}
      <ErrorText error={error ?? s.error} />
      {d.status !== 'SUBMITTED' && can('sales.post') && (
        <button className="secondary" disabled={busy} onClick={resend}>{busy ? 'Sending…' : 'Send to eTIMS again'}</button>
      )}
    </div>
  );
}
