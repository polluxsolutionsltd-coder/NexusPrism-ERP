import { AmountInput } from '../../components/AmountInput';
import { useState, type FormEvent } from 'react';
import { useSession } from '../../session';
import { qs } from '../../api';
import { useLoad } from '../../hooks';
import { money, round2, today, num } from '../../format';
import { Empty, ErrorText, Loading, PageHeader, Panel } from '../../components/ui';
import { AccountSelect, BusinessLineSelect } from '../../components/pickers';
import { useAccountingLookups } from './lookups';
import type { EntryDetail, EntrySummary } from './types';

export function Journals() {
  const { api, entity, can } = useSession();
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [creating, setCreating] = useState(false);
  const [openId, setOpenId] = useState<string | null>(null);
  const entries = useLoad(
    () => api.get<EntrySummary[]>(`/api/v1/accounting/journals${qs({ entityId: entity!.id, from, to })}`),
    [entity!.id, from, to],
  );

  return (
    <>
      <PageHeader title={`Journals · ${entity!.name}`}>
        <label className="inline">From<input type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></label>
        <label className="inline">To<input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></label>
        {can('accounting.post') && !creating && <button onClick={() => setCreating(true)}>New journal</button>}
      </PageHeader>
      {creating && (
        <NewJournal
          onClose={() => setCreating(false)}
          onPosted={(id) => {
            setCreating(false);
            setOpenId(id);
            entries.reload();
          }}
        />
      )}
      {openId && <JournalDetail id={openId} onClose={() => setOpenId(null)} onChanged={(id) => { setOpenId(id); entries.reload(); }} />}
      <ErrorText error={entries.error} />
      {!entries.data ? (
        <Loading what="journals" />
      ) : entries.data.length === 0 ? (
        <Empty>No journal entries yet.</Empty>
      ) : (
        <table className="clickable">
          <thead>
            <tr><th>Number</th><th>Date</th><th>Memo</th><th>Source</th><th className="num">Amount</th></tr>
          </thead>
          <tbody>
            {entries.data.map((e) => (
              <tr key={e.id} onClick={() => setOpenId(e.id)}>
                <td>{e.number}</td>
                <td>{e.entryDate}</td>
                <td>
                  {e.memo}
                  {e.reversedBy && <span className="tag tone-bad">reversed by {e.reversedBy}</span>}
                </td>
                <td className="muted">{e.sourceType.replaceAll('_', ' ').toLowerCase()}</td>
                <td className="num">{money(e.total)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </>
  );
}

function JournalDetail({ id, onClose, onChanged }: { id: string; onClose: () => void; onChanged: (id: string) => void }) {
  const { api, can } = useSession();
  const detail = useLoad(() => api.get<EntryDetail>(`/api/v1/accounting/journals/${id}`), [id]);
  const [error, setError] = useState<string | null>(null);

  async function reverse() {
    if (!confirm('Post a reversing entry dated today?')) return;
    try {
      const reversed = await api.post<EntryDetail>(`/api/v1/accounting/journals/${id}/reverse`, { date: today() });
      onChanged(reversed.entry.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const d = detail.data;
  return (
    <Panel title={d ? `${d.entry.number} · ${d.entry.entryDate}` : 'Journal entry'} onClose={onClose}>
      <ErrorText error={error ?? detail.error} />
      {d && (
        <>
          <p>{d.entry.memo}</p>
          <table>
            <thead>
              <tr><th>Account</th><th>Business line</th><th>Description</th><th className="num">Debit</th><th className="num">Credit</th></tr>
            </thead>
            <tbody>
              {d.lines.map((l) => (
                <tr key={l.lineNo}>
                  <td>{l.accountCode} · {l.accountName}</td>
                  <td>{l.businessLineCode ?? ''}</td>
                  <td>{l.description ?? ''}</td>
                  <td className="num">{Number(l.debit) ? money(l.debit) : ''}</td>
                  <td className="num">{Number(l.credit) ? money(l.credit) : ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
          {d.entry.sourceType === 'MANUAL' && !d.entry.reversedBy && can('accounting.post') && (
            <div className="form-actions"><button className="secondary" onClick={reverse}>Reverse entry</button></div>
          )}
        </>
      )}
    </Panel>
  );
}

interface LineInput {
  accountId: string;
  businessLineId: string;
  description: string;
  debit: string;
  credit: string;
}

const blankLine = (): LineInput => ({ accountId: '', businessLineId: '', description: '', debit: '', credit: '' });

function NewJournal({ onClose, onPosted }: { onClose: () => void; onPosted: (id: string) => void }) {
  const { api, entity } = useSession();
  const { accounts, businessLines } = useAccountingLookups();
  const [date, setDate] = useState(today());
  const [memo, setMemo] = useState('');
  const [lines, setLines] = useState<LineInput[]>([blankLine(), blankLine()]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const debits = round2(lines.reduce((s, l) => s + (num(l.debit) || 0), 0));
  const credits = round2(lines.reduce((s, l) => s + (num(l.credit) || 0), 0));
  const update = (i: number, patch: Partial<LineInput>) => setLines(lines.map((l, j) => (j === i ? { ...l, ...patch } : l)));

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const posted = await api.post<EntryDetail>('/api/v1/accounting/journals', {
        entityId: entity!.id,
        date,
        memo,
        lines: lines
          .filter((l) => l.accountId)
          .map((l) => ({
            accountId: l.accountId,
            businessLineId: l.businessLineId || null,
            description: l.description || null,
            debit: l.debit || '0',
            credit: l.credit || '0',
          })),
      });
      onPosted(posted.entry.id);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <Panel title="New journal entry" onClose={onClose}>
      <form onSubmit={submit} className="stack">
        <div className="grid-form">
          <label>Date<input type="date" value={date} onChange={(e) => setDate(e.target.value)} required /></label>
          <label className="wide">Memo<input value={memo} onChange={(e) => setMemo(e.target.value)} required /></label>
        </div>
        <table className="lines">
          <thead>
            <tr><th>Account</th><th>Business line</th><th>Description</th><th className="num">Debit</th><th className="num">Credit</th><th /></tr>
          </thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={i}>
                <td><AccountSelect accounts={accounts.data ?? []} value={l.accountId} onChange={(v) => update(i, { accountId: v })} /></td>
                <td><BusinessLineSelect lines={businessLines.data ?? []} value={l.businessLineId} onChange={(v) => update(i, { businessLineId: v })} /></td>
                <td><input value={l.description} onChange={(e) => update(i, { description: e.target.value })} /></td>
                <td><AmountInput className="num" value={l.debit} onChange={(e) => update(i, { debit: e.target.value, credit: e.target.value ? '' : l.credit })} /></td>
                <td><AmountInput className="num" value={l.credit} onChange={(e) => update(i, { credit: e.target.value, debit: e.target.value ? '' : l.debit })} /></td>
                <td>{lines.length > 2 && <button type="button" className="link" onClick={() => setLines(lines.filter((_, j) => j !== i))}>Remove</button>}</td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr>
              <td colSpan={3}><button type="button" className="link" onClick={() => setLines([...lines, blankLine()])}>Add line</button></td>
              <td className="num"><strong>{money(debits)}</strong></td>
              <td className="num"><strong>{money(credits)}</strong></td>
              <td />
            </tr>
          </tfoot>
        </table>
        {debits !== credits && <p className="muted">Out of balance by {money(Math.abs(round2(debits - credits)))}</p>}
        <ErrorText error={error} />
        <div className="form-actions">
          <button type="submit" disabled={busy || debits === 0 || debits !== credits}>{busy ? 'Posting…' : 'Post journal'}</button>
        </div>
      </form>
    </Panel>
  );
}
