/** What the server sends for the field app (see FieldController). */

export interface Technician { staffId: string; code: string; name: string; jobTitle: string | null }

export interface Site {
  assetId: string | null; assetNumber: string | null; assetName: string | null; category: string | null;
  manufacturer: string | null; model: string | null; serial: string | null; site: string | null; location: string | null;
  warrantyUntil: string | null; customerName: string | null; customerPhone: string | null; customerAddress: string | null;
}

export interface Ticket {
  id: string; number: string; customerName: string; subject: string; description: string | null; kind: string;
  priority: string; status: string; reportedBy: string | null; reporterContact: string | null; contractNumber: string | null;
  responseDueAt: string; resolveDueAt: string; firstResponseAt: string | null; responseBreached: boolean;
  resolveBreached: boolean; hoursSpent: number; chargeable: boolean; openedAt: string;
}

export interface TicketUpdate {
  id: number; note: string | null; hours: number | null; fromStatus: string | null; toStatus: string | null;
  createdByName: string | null; createdAt: string; fromField: boolean;
}

export interface Visit {
  id: string; number: string; assetName: string; customerName: string | null; site: string | null; location: string | null;
  kind: string; title: string; scheduledFor: string; status: string; checklist: string | null; contractNumber: string | null;
  overdue: boolean;
}

export interface TicketJob { ticket: Ticket; updates: TicketUpdate[]; site: Site | null }
export interface VisitJob { visit: Visit; site: Site | null }

export interface Jobs { technician: Technician | null; tickets: TicketJob[]; visits: VisitJob[]; downloadedAt: string }

/** Work done on the phone, waiting to be sent. */
export interface QueuedAction {
  clientId: string;
  entityId: string;
  kind: 'TICKET_UPDATE' | 'VISIT_COMPLETE';
  targetId: string;
  occurredAt: string;
  /** Shown in the outbox, e.g. "TKT-000004: resolved". */
  label: string;
  note?: string | null;
  hours?: string | null;
  status?: string | null;
  result?: string | null;
  findings?: string | null;
  certificateRef?: string | null;
  checklist?: string | null;
}

export interface QueuedPhoto {
  id: string;
  entityId: string;
  recordType: 'TICKET' | 'MAINTENANCE_VISIT';
  recordId: string;
  label: string;
  fileName: string;
  blob: Blob;
  takenAt: string;
}

/** Something the server would not take, kept until the technician has read it. */
export interface Problem { id: string; label: string; message: string; at: string }

export interface Session { token: string; expiresAt: string; tenant: string; email: string; name: string | null }
export interface Company { id: string; code: string; name: string }

export interface Outcome { clientId: string; outcome: 'APPLIED' | 'ALREADY_APPLIED' | 'REJECTED'; message: string | null }
