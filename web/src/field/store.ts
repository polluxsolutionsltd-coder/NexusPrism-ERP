/**
 * The phone's own copy of the field app's data, in IndexedDB so it survives the app being
 * closed, the phone restarting and days without signal: the session, the companies, the
 * last downloaded job list per company, work waiting to be sent, photos, and problems.
 */
import type { Company, Jobs, Problem, QueuedAction, QueuedPhoto, Session } from './types';

const DB = 'nexusprism-field';
const STORES = ['kv', 'queue', 'photos', 'problems'] as const;
type Store = (typeof STORES)[number];

let opening: Promise<IDBDatabase> | null = null;

function db(): Promise<IDBDatabase> {
  opening ??= new Promise((resolve, reject) => {
    const req = indexedDB.open(DB, 1);
    req.onupgradeneeded = () => {
      const d = req.result;
      d.createObjectStore('kv');
      d.createObjectStore('queue', { keyPath: 'clientId' });
      d.createObjectStore('photos', { keyPath: 'id' });
      d.createObjectStore('problems', { keyPath: 'id' });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  return opening;
}

function run<T>(store: Store, mode: IDBTransactionMode, fn: (s: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  return db().then((d) => new Promise<T>((resolve, reject) => {
    const tx = d.transaction(store, mode);
    const req = fn(tx.objectStore(store));
    tx.oncomplete = () => resolve(req.result);
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error);
  }));
}

const get = <T>(key: string) => run<T | undefined>('kv', 'readonly', (s) => s.get(key) as IDBRequest<T | undefined>);
const put = (key: string, value: unknown) => run('kv', 'readwrite', (s) => s.put(value, key)).then(() => undefined);
const del = (key: string) => run('kv', 'readwrite', (s) => s.delete(key)).then(() => undefined);
const all = <T>(store: Store) => run<T[]>(store, 'readonly', (s) => s.getAll() as IDBRequest<T[]>);

export const store = {
  session: () => get<Session>('session'),
  saveSession: (s: Session) => put('session', s),
  /** Signing out keeps queued work, so nothing done on the phone is lost. */
  clearSession: () => del('session'),
  companies: () => get<Company[]>('companies'),
  saveCompanies: (c: Company[]) => put('companies', c),
  companyId: () => get<string>('company'),
  saveCompanyId: (id: string) => put('company', id),
  jobs: (entityId: string) => get<Jobs>(`jobs:${entityId}`),
  saveJobs: (entityId: string, jobs: Jobs) => put(`jobs:${entityId}`, jobs),

  queue: async () => (await all<QueuedAction>('queue')).sort((a, b) => a.occurredAt.localeCompare(b.occurredAt)),
  enqueue: (a: QueuedAction) => run('queue', 'readwrite', (s) => s.put(a)).then(() => undefined),
  dequeue: (clientId: string) => run('queue', 'readwrite', (s) => s.delete(clientId)).then(() => undefined),

  photos: async () => (await all<QueuedPhoto>('photos')).sort((a, b) => a.takenAt.localeCompare(b.takenAt)),
  addPhoto: (p: QueuedPhoto) => run('photos', 'readwrite', (s) => s.put(p)).then(() => undefined),
  removePhoto: (id: string) => run('photos', 'readwrite', (s) => s.delete(id)).then(() => undefined),

  problems: async () => (await all<Problem>('problems')).sort((a, b) => b.at.localeCompare(a.at)),
  addProblem: (p: Problem) => run('problems', 'readwrite', (s) => s.put(p)).then(() => undefined),
  dismissProblem: (id: string) => run('problems', 'readwrite', (s) => s.delete(id)).then(() => undefined),
};
