import { useState, type MouseEvent } from 'react';
import { useSession } from '../session';

type Action = 'view' | 'download' | 'print';

/**
 * View, download and print buttons for a document's PDF, which the server renders with the
 * company's logo. The PDF is fetched with the user's token and handed to the browser as a
 * local blob, so the token never appears in a URL.
 */
export function DocumentActions({ path, number, compact = false }: { path: string; number: string; compact?: boolean }) {
  const { api, entity } = useSession();
  const filename = pdfName(entity?.code ?? 'document', number);
  const [busy, setBusy] = useState<Action | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function run(action: Action, e: MouseEvent) {
    e.stopPropagation();
    setError(null);
    setBusy(action);
    // Open the tab before the request finishes, so pop-up blockers allow it.
    const tab = action === 'view' ? window.open('', '_blank') : null;
    try {
      const blob = await api.blob(path);
      const url = URL.createObjectURL(blob);
      window.setTimeout(() => URL.revokeObjectURL(url), 5 * 60 * 1000);
      if (action === 'view') {
        if (tab) tab.location.href = url;
        else save(url, filename);
      } else if (action === 'download') {
        save(url, filename);
      } else {
        print(url);
      }
    } catch (err) {
      tab?.close();
      setError((err as Error).message);
    } finally {
      setBusy(null);
    }
  }

  const cls = compact ? 'link' : 'secondary';
  return (
    <span className={compact ? 'doc-actions compact' : 'doc-actions'}>
      <button type="button" className={cls} disabled={busy !== null} onClick={(e) => run('view', e)} title="Open the PDF in a new tab">
        {busy === 'view' ? 'Opening…' : compact ? 'View' : 'View PDF'}
      </button>
      <button type="button" className={cls} disabled={busy !== null} onClick={(e) => run('download', e)} title="Save the PDF">
        {busy === 'download' ? 'Preparing…' : 'Download'}
      </button>
      <button type="button" className={cls} disabled={busy !== null} onClick={(e) => run('print', e)} title="Print the document">
        {busy === 'print' ? 'Preparing…' : 'Print'}
      </button>
      {error && <span className="error">{error}</span>}
    </span>
  );
}

function save(url: string, filename: string) {
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
}

/** Prints the PDF from a hidden frame; where a browser cannot, it opens the PDF instead. */
function print(url: string) {
  const frame = document.createElement('iframe');
  frame.style.position = 'fixed';
  frame.style.right = '0';
  frame.style.bottom = '0';
  frame.style.width = '0';
  frame.style.height = '0';
  frame.style.border = '0';
  frame.src = url;
  frame.onload = () => {
    try {
      frame.contentWindow?.focus();
      frame.contentWindow?.print();
    } catch {
      window.open(url, '_blank');
    }
    window.setTimeout(() => frame.remove(), 60 * 1000);
  };
  document.body.appendChild(frame);
}

/** The file name the server also suggests, e.g. POLLUX-INV-000001.pdf. */
export function pdfName(entityCode: string, number: string) {
  return `${entityCode}-${number}.pdf`.replace(/[^A-Za-z0-9._-]/g, '_');
}
