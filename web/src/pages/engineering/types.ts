export interface Product {
  id: string; legalEntityId: string; code: string; name: string; description: string | null;
  kind: 'HARDWARE' | 'FIRMWARE' | 'SOFTWARE' | 'SYSTEM'; lifecycle: 'DESIGN' | 'ACTIVE' | 'OBSOLETE';
  itemId: string | null; itemCode: string | null; repositoryUrl: string | null; businessLineId: string | null;
  businessLineName: string | null; releasedRevisionId: string | null; releasedRevision: string | null;
  draftRevisions: number; openChanges: number; installedUnits: number; createdAt: string;
}

export interface Revision {
  id: string; productId: string; revision: string; status: 'DRAFT' | 'RELEASED' | 'SUPERSEDED'; notes: string | null;
  releasedAt: string | null; releasedByName: string | null; ecoId: string | null; ecoNumber: string | null; lineCount: number;
  createdAt: string;
}

export interface WhereUsed { productId: string; code: string; name: string; revisionId: string; revision: string; status: string; quantity: number }
export interface ChangeSummary { id: string; number: string; title: string; status: string; createdAt: string }

export interface FirmwareRelease {
  id: string; productId: string; productCode: string; productName: string; version: string; gitTag: string | null;
  gitCommit: string | null; checksum: string | null; releaseNotes: string | null; status: 'DRAFT' | 'RELEASED' | 'WITHDRAWN';
  releasedAt: string | null; releasedByName: string | null; withdrawnReason: string | null; usedInBoms: number; createdAt: string;
}

export interface ProductDetail { product: Product; revisions: Revision[]; whereUsed: WhereUsed[]; changes: ChangeSummary[]; firmware: FirmwareRelease[] }

export interface BomLine {
  id: string; position: number; type: 'ITEM' | 'PRODUCT'; itemId: string | null; componentProductId: string | null;
  code: string; name: string; unit: string; componentKind: string; firmwareReleaseId: string | null; firmwareVersion: string | null;
  firmwareStatus: string | null; quantity: number; reference: string | null; notes: string | null; unitCost: number | null;
  extendedCost: number | null; componentRevision: string | null;
}

export interface RevisionDetail { revision: Revision; product: Product; lines: BomLine[]; unitCost: number; costComplete: boolean; warnings: string[] }

export interface BomNode {
  level: number; path: string; type: string; code: string; name: string; unit: string; quantityPer: number; totalPerUnit: number;
  unitCost: number | null; extendedCost: number | null; revision: string | null; firmwareVersion: string | null; warning: string | null;
}
export interface Need { itemId: string; code: string; name: string; unit: string; perUnit: number; required: number; onHand: number; shortage: number; unitCost: number | null }
export interface Explosion { nodes: BomNode[]; needs: Need[]; unitCost: number; costComplete: boolean; warnings: string[] }

export interface Change {
  id: string; number: string; productId: string; productCode: string; productName: string; title: string; reason: string;
  description: string | null; priority: string; disposition: string; fromRevisionId: string | null; fromRevision: string | null;
  toRevisionId: string; toRevision: string; status: string; requestedByName: string | null; submittedAt: string | null;
  decidedByName: string | null; decidedAt: string | null; decisionNote: string | null; implementedAt: string | null; createdAt: string;
}
export interface LineChange {
  change: 'ADDED' | 'REMOVED' | 'CHANGED'; type: string; code: string; name: string; quantityBefore: number | null; quantityAfter: number | null;
  firmwareBefore: string | null; firmwareAfter: string | null; referenceBefore: string | null; referenceAfter: string | null;
  unitCost: number | null; stockOnHand: number | null;
}
export interface Impact {
  lines: LineChange[]; unitCostBefore: number | null; unitCostAfter: number; costComplete: boolean; usedIn: WhereUsed[];
  installedUnits: number; installedCustomers: number; warnings: string[];
}
export interface ChangeDetail { change: Change; impact: Impact; canDecide: boolean }

export const KINDS: [string, string][] = [['HARDWARE', 'Hardware'], ['FIRMWARE', 'Firmware'], ['SOFTWARE', 'Software'], ['SYSTEM', 'System']];
export const LIFECYCLES: [string, string][] = [['DESIGN', 'In design'], ['ACTIVE', 'In production'], ['OBSOLETE', 'Obsolete']];
export const DISPOSITIONS: [string, string][] = [
  ['NEXT_BUILD', 'From the next build'], ['REWORK_STOCK', 'Rework units in stock'], ['RETROFIT_FIELD', 'Retrofit units at customers'],
];
export const CHANGE_STATUS: Record<string, [string, string]> = {
  DRAFT: ['Draft', 'neutral'], SUBMITTED: ['Awaiting approval', 'warn'], APPROVED: ['Approved', 'info'], REJECTED: ['Rejected', 'bad'],
  IMPLEMENTED: ['Implemented', 'good'], CANCELLED: ['Cancelled', 'neutral'],
};
export const REV_STATUS: Record<string, [string, string]> = { DRAFT: ['Draft', 'neutral'], RELEASED: ['Released', 'good'], SUPERSEDED: ['Superseded', 'neutral'] };
export const FW_STATUS: Record<string, [string, string]> = { DRAFT: ['Draft', 'neutral'], RELEASED: ['Released', 'good'], WITHDRAWN: ['Withdrawn', 'bad'] };

export const label = (list: [string, string][], key: string) => list.find(([k]) => k === key)?.[1] ?? key;
