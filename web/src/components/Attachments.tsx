import { useRef, useState, type FormEvent } from 'react';
import { useSession } from '../session';
import { useLoad } from '../hooks';
import { qs } from '../api';
import { Empty, ErrorText, Loading, Panel } from './ui';

export interface Attachment {
  id: string;
  recordType: string;
  recordId: string;
  stage: string | null;
  category: string;
  title: string;
  fileName: string;
  contentType: string;
  sizeBytes: number;
  notes: string | null;
  uploadedByName: string | null;
  createdAt: string;
}

export const FILE_KINDS: [string, string][] = [
  ['DESIGN', 'Design / architecture'],
  ['PROPOSAL', 'Proposal'],
  ['SCOPING', 'Scoping document'],
  ['SPECIFICATION', 'Specification / tender document'],
  ['DRAWING', 'Drawing / diagram'],
  ['CONTRACT', 'Contract / agreement'],
  ['REPORT', 'Report'],
  ['CERTIFICATE', 'Certificate'],
  ['PHOTO', 'Photo'],
  ['CORRESPONDENCE', 'Letter / email'],
  ['OTHER', 'Other'],
];

/** A sensible kind of file for each stage, so most uploads need no choosing. */
const KIND_FOR_STAGE: Record<string, string> = {
  PROPOSAL: 'PROPOSAL',
  DESIGN: 'DESIGN',
  TESTING: 'REPORT',
  HANDOVER: 'CERTIFICATE',
  DOCUMENTS: 'SPECIFICATION',
  PREPARATION: 'PROPOSAL',
  CLARIFICATION: 'CORRESPONDENCE',
};

const MAX_BYTES = 25 * 1024 * 1024;
const VIEWABLE = ['application/pdf', 'image/png', 'image/jpeg', 'image/gif', 'image/webp', 'text/plain'];

function kindLabel(k: string) {
  return FILE_KINDS.find(([x]) => x === k)?.[1] ?? k;
}

export function fileSize(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

/**
 * Files prepared elsewhere (designs, proposals, scoping documents, drawings, contracts...)
 * kept on a record. On projects and tenders each file can sit under a stage, and the list
 * is grouped by stage.
 */
export function Attachments({ recordType, recordId, manage, stages, path, currentStage, intro }: {
  recordType: 'PROJECT' | 'TENDER' | 'CUSTOMER' | 'SUPPLIER' | 'QUOTATION' | 'INVOICE' | 'PURCHASE_ORDER' | 'BILL' | 'EMPLOYEE';
  recordId: string;
  manage: boolean;
  /** All stages of the record, in order, with their names. */
  stages?: [string, string][];
  /** The stages this record normally goes through; these are always shown. */
  path?: string[];
  currentStage?: string;
  intro?: string;
}) {
  const { api } = useSession();
  const list = useLoad(() => api.get<Attachment[]>(`/api/v1/attachments${qs({ recordType, recordId })}`), [recordType, recordId]);
  const [adding, setAdding] = useState<string | null>(null);
  const [editing, setEditing] = useState<Attachment | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function remove(a: Attachment) {
    if (!confirm(`Remove "${a.title}"? The file will be deleted.`)) return;
    setError(null);
    try {
      await api.del(`/api/v1/attachments/${a.id}`);
      list.reload();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const files = list.data ?? [];
  const rows = (items: Attachment[]) => (
    <FileTable files={items} manage={manage} onEdit={setEditing} onRemove={remove} />
  );

  let body;
  if (!list.data) body = <Loading what="files" />;
  else if (stages) {
    // Every stage on the record's usual path, plus any other stage that has files.
    const shown = stages.filter(([k]) => (path ?? []).includes(k) || k === currentStage || files.some((f) => f.stage === k));
    const loose = files.filter((f) => !f.stage);
    body = (
      <>
        {shown.map(([k, l]) => {
          const here = files.filter((f) => f.stage === k);
          return (
            <section key={k} className="file-stage">
              <div className="file-stage-head">
                <h4>{l}{k === currentStage && <span className="tag tone-info">current stage</span>}</h4>
                {manage && adding !== k && <button type="button" className="link" onClick={() => setAdding(k)}>Add a file here</button>}
              </div>
              {adding === k && <UploadForm recordType={recordType} recordId={recordId} stages={stages} stage={k} onClose={() => setAdding(null)} onDone={() => { setAdding(null); list.reload(); }} />}
              {here.length ? rows(here) : adding !== k && <p className="muted file-none">No files.</p>}
            </section>
          );
        })}
        {loose.length > 0 && (
          <section className="file-stage">
            <div className="file-stage-head"><h4>Not under a stage</h4></div>
            {rows(loose)}
          </section>
        )}
      </>
    );
  } else {
    body = files.length ? rows(files) : <Empty>No files yet.</Empty>;
  }

  return (
    <div className="attachments">
      <div className="file-stage-head">
        <p className="inline-note">{intro ?? 'Designs, proposals, drawings, contracts and other files prepared elsewhere.'} Up to 25 MB each.</p>
        {manage && !stages && adding === null && <button type="button" onClick={() => setAdding('')}>Add a file</button>}
      </div>
      {!stages && adding === '' && <UploadForm recordType={recordType} recordId={recordId} onClose={() => setAdding(null)} onDone={() => { setAdding(null); list.reload(); }} />}
      {editing && <EditForm file={editing} stages={stages} onClose={() => setEditing(null)} onDone={() => { setEditing(null); list.reload(); }} />}
      <ErrorText error={list.error ?? error} />
      {body}
    </div>
  );
}

function FileTable({ files, manage, onEdit, onRemove }: {
  files: Attachment[];
  manage: boolean;
  onEdit: (a: Attachment) => void;
  onRemove: (a: Attachment) => void;
}) {
  return (
    <div className="scroll-x">
      <table>
        <thead><tr><th>File</th><th>Kind</th><th>Size</th><th>Added</th><th /></tr></thead>
        <tbody>
          {files.map((a) => (
            <tr key={a.id}>
              <td>
                <strong>{a.title}</strong>
                {a.title !== a.fileName && <div className="muted">{a.fileName}</div>}
                {a.notes && <div className="history-note">{a.notes}</div>}
              </td>
              <td>{kindLabel(a.category)}</td>
              <td>{fileSize(a.sizeBytes)}</td>
              <td>{new Date(a.createdAt).toLocaleDateString('en-KE')}{a.uploadedByName ? <div className="muted">{a.uploadedByName}</div> : null}</td>
              <td className="file-actions">
                <FileButtons file={a} />
                {manage && <button type="button" className="link" onClick={() => onEdit(a)}>Edit</button>}
                {manage && <button type="button" className="link" onClick={() => onRemove(a)}>Remove</button>}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Open and download, fetched with the user's token so it never appears in a link. */
function FileButtons({ file }: { file: Attachment }) {
  const { api } = useSession();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const viewable = VIEWABLE.includes(file.contentType);

  async function run(view: boolean) {
    setError(null);
    setBusy(true);
    const tab = view ? window.open('', '_blank') : null;
    try {
      const blob = await api.blob(`/api/v1/attachments/${file.id}/file${view ? '' : '?download=true'}`);
      const url = URL.createObjectURL(blob);
      window.setTimeout(() => URL.revokeObjectURL(url), 5 * 60 * 1000);
      if (tab) {
        tab.location.href = url;
      } else {
        const a = document.createElement('a');
        a.href = url;
        a.download = file.fileName;
        document.body.appendChild(a);
        a.click();
        a.remove();
      }
    } catch (err) {
      tab?.close();
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <>
      {viewable && <button type="button" className="link" disabled={busy} onClick={() => run(true)}>View</button>}
      <button type="button" className="link" disabled={busy} onClick={() => run(false)}>{busy ? 'Preparing…' : 'Download'}</button>
      {error && <span className="error">{error}</span>}
    </>
  );
}

function UploadForm({ recordType, recordId, stages, stage: initialStage, onClose, onDone }: {
  recordType: string;
  recordId: string;
  stages?: [string, string][];
  stage?: string;
  onClose: () => void;
  onDone: () => void;
}) {
  const { api } = useSession();
  const input = useRef<HTMLInputElement>(null);
  const [chosen, setChosen] = useState<File[]>([]);
  const [stage, setStage] = useState(initialStage ?? '');
  const [kind, setKind] = useState(KIND_FOR_STAGE[initialStage ?? ''] ?? 'OTHER');
  const [title, setTitle] = useState('');
  const [notes, setNotes] = useState('');
  const [progress, setProgress] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const tooBig = chosen.filter((f) => f.size > MAX_BYTES);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!chosen.length || tooBig.length) return;
    setError(null);
    try {
      for (const [i, file] of chosen.entries()) {
        setProgress(chosen.length > 1 ? `Uploading ${i + 1} of ${chosen.length}…` : 'Uploading…');
        await api.postFile(`/api/v1/attachments${qs({
          recordType, recordId, fileName: file.name, contentType: file.type,
          title: chosen.length === 1 ? title : '', category: kind, stage, notes,
        })}`, file);
      }
      onDone();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setProgress(null);
    }
  }

  return (
    <Panel title={stages && stage ? `Add a file to ${stages.find(([k]) => k === stage)?.[1]}` : 'Add a file'} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="full">Files
          <input ref={input} type="file" multiple onChange={(e) => setChosen(Array.from(e.target.files ?? []))} required />
        </label>
        {chosen.length === 1 && (
          <label className="wide">Title<input value={title} onChange={(e) => setTitle(e.target.value)} placeholder={chosen[0].name.replace(/\.[^.]+$/, '')} /></label>
        )}
        <label>Kind of file
          <select value={kind} onChange={(e) => setKind(e.target.value)}>
            {FILE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        {stages && (
          <label>Stage
            <select value={stage} onChange={(e) => setStage(e.target.value)}>
              <option value="">Not under a stage</option>
              {stages.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
        )}
        <label className="full">Notes<input value={notes} onChange={(e) => setNotes(e.target.value)} placeholder="e.g. Version agreed with the customer on 12 Nov" /></label>
        {tooBig.length > 0 && <p className="error full">{tooBig.map((f) => f.name).join(', ')} {tooBig.length === 1 ? 'is' : 'are'} over 25 MB. Compress or split {tooBig.length === 1 ? 'it' : 'them'} first.</p>}
        <ErrorText error={error} />
        <div className="form-actions">
          <button type="submit" disabled={!chosen.length || tooBig.length > 0 || progress !== null}>
            {progress ?? (chosen.length > 1 ? `Upload ${chosen.length} files` : 'Upload')}
          </button>
        </div>
      </form>
    </Panel>
  );
}

function EditForm({ file, stages, onClose, onDone }: {
  file: Attachment;
  stages?: [string, string][];
  onClose: () => void;
  onDone: () => void;
}) {
  const { api } = useSession();
  const [f, setF] = useState({ title: file.title, category: file.category, stage: file.stage ?? '', notes: file.notes ?? '' });
  const [error, setError] = useState<string | null>(null);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setError(null);
    try {
      await api.put(`/api/v1/attachments/${file.id}`, { ...f, stage: f.stage || null, notes: f.notes || null });
      onDone();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Panel title={`Edit ${file.fileName}`} onClose={onClose}>
      <form onSubmit={submit} className="grid-form">
        <label className="wide">Title<input value={f.title} onChange={(e) => setF({ ...f, title: e.target.value })} required /></label>
        <label>Kind of file
          <select value={f.category} onChange={(e) => setF({ ...f, category: e.target.value })}>
            {FILE_KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
          </select>
        </label>
        {stages && (
          <label>Stage
            <select value={f.stage} onChange={(e) => setF({ ...f, stage: e.target.value })}>
              <option value="">Not under a stage</option>
              {stages.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
            </select>
          </label>
        )}
        <label className="full">Notes<input value={f.notes} onChange={(e) => setF({ ...f, notes: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="form-actions"><button type="submit">Save</button></div>
      </form>
    </Panel>
  );
}
