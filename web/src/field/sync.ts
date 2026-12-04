/**
 * Sending work done on the phone. Actions go first (each applied once by the server, even if
 * sent twice), then photos. Anything the server refuses is moved to the problems list with
 * its reason so the technician can deal with it; nothing is silently dropped.
 */
import { ApiError, client } from '../api';
import { store } from './store';
import type { Jobs, Outcome, QueuedAction, Session } from './types';

export class SignInNeeded extends Error {}

export interface SyncReport { sent: number; photos: number; rejected: number }

const CHUNK = 200;

function isOffline(e: unknown) {
  return !(e instanceof ApiError);
}

export async function syncAll(session: Session, companyId: string | undefined): Promise<SyncReport> {
  if (new Date(session.expiresAt).getTime() <= Date.now()) throw new SignInNeeded('Your sign-in has expired');
  const http = client(session.token);
  const report: SyncReport = { sent: 0, photos: 0, rejected: 0 };
  try {
    const queue = await store.queue();
    const byCompany = new Map<string, QueuedAction[]>();
    for (const a of queue) byCompany.set(a.entityId, [...(byCompany.get(a.entityId) ?? []), a]);
    for (const [entityId, actions] of byCompany) {
      for (let i = 0; i < actions.length; i += CHUNK) {
        const part = actions.slice(i, i + CHUNK);
        const res = await http.post<{ outcomes: Outcome[]; jobs: Jobs }>('/api/v1/field/sync', {
          entityId,
          actions: part.map(({ label: _label, entityId: _e, ...a }) => a),
        });
        for (const o of res.outcomes) {
          const a = part.find((x) => x.clientId === o.clientId);
          if (o.outcome === 'REJECTED') {
            report.rejected++;
            await store.addProblem({ id: o.clientId, label: a?.label ?? 'Saved work', message: o.message ?? 'Not accepted', at: new Date().toISOString() });
          } else {
            report.sent++;
          }
          await store.dequeue(o.clientId);
        }
        await store.saveJobs(entityId, res.jobs);
      }
    }
    for (const p of await store.photos()) {
      const q = new URLSearchParams({ recordType: p.recordType, recordId: p.recordId, fileName: p.fileName, category: 'PHOTO', title: p.label });
      try {
        await http.postFile(`/api/v1/attachments?${q}`, p.blob);
        report.photos++;
      } catch (e) {
        if (isOffline(e) || (e as ApiError).status === 401) throw e;
        report.rejected++;
        await store.addProblem({ id: p.id, label: `Photo for ${p.label}`, message: (e as Error).message, at: new Date().toISOString() });
      }
      await store.removePhoto(p.id);
    }
    if (companyId && !byCompany.has(companyId)) {
      await store.saveJobs(companyId, await http.get<Jobs>(`/api/v1/field/jobs?entityId=${companyId}`));
    }
  } catch (e) {
    if (e instanceof ApiError && e.status === 401) throw new SignInNeeded('Your sign-in has expired');
    throw e;
  }
  return report;
}

/** Makes a photo small enough to send over a weak connection: at most 1600 px, JPEG. */
export async function shrinkPhoto(file: File): Promise<Blob> {
  try {
    const bitmap = await createImageBitmap(file);
    const scale = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height));
    const canvas = document.createElement('canvas');
    canvas.width = Math.round(bitmap.width * scale);
    canvas.height = Math.round(bitmap.height * scale);
    canvas.getContext('2d')!.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise<Blob | null>((r) => canvas.toBlob(r, 'image/jpeg', 0.8));
    return blob && blob.size < file.size ? blob : file;
  } catch {
    return file;
  }
}
