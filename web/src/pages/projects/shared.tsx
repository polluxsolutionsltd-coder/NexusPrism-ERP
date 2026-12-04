import { useSession } from '../../session';
import { useLoad } from '../../hooks';
import type { HistoryEvent } from './types';

/** The stages of a tender or project as a row of steps, with the current one marked. */
export function StageSteps({ stages, path, current, closed, onPick }: {
  stages: [string, string][];
  path: string[];
  current: string;
  closed?: boolean;
  /** When given, clicking another stage offers to move there. */
  onPick?: (stage: string) => void;
}) {
  const steps = path.includes(current) ? path : [...path, current].sort((a, b) => index(stages, a) - index(stages, b));
  const at = steps.indexOf(current);
  return (
    <ol className="stage-steps">
      {steps.map((s, i) => (
        <li
          key={s}
          className={`${i < at ? 'done' : i === at ? (closed ? 'current closed' : 'current') : ''}${onPick && s !== current ? ' pickable' : ''}`}
          onClick={onPick && s !== current ? () => onPick(s) : undefined}
          title={onPick && s !== current ? 'Move to this stage' : undefined}
        >
          <span>{i + 1}</span>
          {stages.find(([k]) => k === s)?.[1] ?? s}
        </li>
      ))}
    </ol>
  );
}

function index(stages: [string, string][], key: string) {
  return stages.findIndex(([k]) => k === key);
}

/** What happened, newest first. */
export function History({ events, stages, statuses }: { events: HistoryEvent[]; stages: [string, string][]; statuses: [string, string][] }) {
  const name = (list: [string, string][], k: string | null) => (k ? list.find(([x]) => x === k)?.[1] ?? k : '');
  function describe(e: HistoryEvent) {
    switch (e.kind) {
      case 'CREATED': return `Created at ${name(stages, e.toStage)}`;
      case 'STAGE': return `${name(stages, e.fromStage)} → ${name(stages, e.toStage)}`;
      case 'RESULT': return `Result: ${name(statuses, e.status)}${e.fromStage ? ` (at ${name(stages, e.fromStage)})` : ''}`;
      case 'STATUS': return `${name(statuses, e.status)}${e.fromStage ? ` at ${name(stages, e.fromStage)}` : ''}`;
      case 'REOPENED': return 'Reopened';
      default: return 'Note';
    }
  }
  return (
    <ul className="history">
      {events.map((e) => (
        <li key={e.id}>
          <div><strong>{describe(e)}</strong> <span className="muted">{new Date(e.createdAt).toLocaleString('en-KE')}{e.createdByName ? ` · ${e.createdByName}` : ''}</span></div>
          {e.note && <div className="history-note">{e.note}</div>}
        </li>
      ))}
    </ul>
  );
}

export interface CustomerOption {
  id: string;
  name: string;
  code: string;
  isActive: boolean;
}

/** The group's customers, for buyer and project pickers. */
export function useCustomers() {
  const { api, can } = useSession();
  return useLoad(
    () =>
      can('sales.read')
        ? api.get<Record<string, unknown>[]>('/api/v1/sales/customers').then((rows) => rows.map((r) => (r.customer ?? r) as unknown as CustomerOption))
        : undefined,
    [],
  );
}

export function CustomerSelect({ customers, value, onChange, emptyLabel, required, onAddNew }: {
  customers: CustomerOption[];
  value: string;
  onChange: (id: string) => void;
  emptyLabel: string;
  required?: boolean;
  /** When given, offers "Add a new customer…", which calls this instead of choosing. */
  onAddNew?: () => void;
}) {
  return (
    <select value={value} onChange={(e) => (e.target.value === '__new' ? onAddNew?.() : onChange(e.target.value))} required={required}>
      <option value="">{emptyLabel}</option>
      {onAddNew && <option value="__new">+ Add a new customer…</option>}
      {customers.filter((c) => c.isActive || c.id === value).map((c) => (
        <option key={c.id} value={c.id}>{c.name} ({c.code})</option>
      ))}
    </select>
  );
}

/** Empty strings become null, so the API sees "not set". */
export function nulls<T extends Record<string, unknown>>(o: T): T {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(o)) out[k] = v === '' ? null : v;
  return out as T;
}
