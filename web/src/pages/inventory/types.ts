export interface Item {
  id: string;
  code: string;
  name: string;
  description: string | null;
  kind: 'STOCK' | 'SERVICE';
  tracking: 'NONE' | 'SERIAL' | 'REEL';
  unit: string;
  category: string | null;
  taxCode: string;
  salePrice: number | null;
  reelLength: number | null;
  reorderLevel: number | null;
  businessLineId: string | null;
  isActive: boolean;
  onHand: number;
  value: number;
}

export interface Warehouse {
  id: string;
  code: string;
  name: string;
  kind: 'STORE' | 'SITE' | 'VAN';
  projectId: string | null;
  projectNumber: string | null;
  custodian: string | null;
  isActive: boolean;
  value: number;
}

export interface StockRow {
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  tracking: string;
  category: string | null;
  warehouseId: string;
  warehouseCode: string;
  warehouseName: string;
  quantity: number;
  value: number;
  averageCost: number;
  reorderLevel: number | null;
}

export interface MoveRow {
  id: number;
  moveDate: string;
  kind: string;
  itemCode: string;
  itemName: string;
  unit: string;
  warehouseCode: string;
  quantity: number;
  value: number;
  documentNumber: string | null;
  goodsReceiptId: string | null;
  stockDocumentId: string | null;
  projectNumber: string | null;
  serial: string | null;
  reelNumber: string | null;
}

export interface SerialView {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  serial: string;
  macAddress: string | null;
  imei: string | null;
  status: string;
  warehouseId: string | null;
  warehouseCode: string | null;
  projectId: string | null;
  projectNumber: string | null;
  unitCost: number;
  receivedAt: string;
  issuedAt: string | null;
}

export interface ReelView {
  id: string;
  itemId: string;
  itemCode: string;
  itemName: string;
  reelNumber: string;
  warehouseId: string;
  warehouseCode: string;
  initialLength: number;
  remaining: number;
  receivedAt: string;
}

export interface ReceiptHeader {
  id: string;
  number: string;
  supplierName: string;
  purchaseOrderId: string | null;
  purchaseOrderNumber: string | null;
  warehouseCode: string;
  receiptDate: string;
  deliveryNote: string | null;
  notes: string | null;
  totalValue: number;
}

export interface OrderLine {
  id: number;
  lineNo: number;
  itemCode: string | null;
  description: string;
  ordered: number;
  received: number;
  unitCost: number;
  itemId: string | null;
  itemTracking: string | null;
}

export interface DocumentHeader {
  id: string;
  number: string;
  kind: 'ISSUE' | 'RETURN' | 'TRANSFER' | 'ADJUSTMENT';
  docDate: string;
  warehouseCode: string;
  toWarehouseCode: string | null;
  projectId: string | null;
  projectNumber: string | null;
  salesInvoiceNumber: string | null;
  accountCode: string | null;
  reference: string | null;
  notes: string | null;
  totalValue: number;
}

export interface DocumentLine {
  lineNo: number;
  itemCode: string;
  itemName: string;
  unit: string;
  quantity: number;
  unitCost: number;
  value: number;
  reelNumber: string | null;
}

export interface ProjectOption {
  id: string;
  number: string;
  name: string;
  status: string;
}

export const KIND_LABELS: Record<string, string> = {
  RECEIPT: 'Received',
  ISSUE: 'Issue',
  RETURN: 'Return',
  TRANSFER: 'Transfer',
  ADJUSTMENT: 'Adjustment',
};

export const WAREHOUSE_KINDS: [string, string][] = [
  ['STORE', 'Store'],
  ['SITE', 'Project site'],
  ['VAN', 'Service van'],
];

/** "SN1, 00:1A:2B" or one per line → [{ serial, macAddress }]. */
export function parseSerials(text: string) {
  return text
    .split(/\n/)
    .flatMap((line) => line.split(/[;]/))
    .map((s) => s.trim())
    .filter(Boolean)
    .map((s) => {
      const [serial, macAddress, imei] = s.split(',').map((p) => p.trim());
      return { serial, macAddress: macAddress || null, imei: imei || null };
    });
}

/** "R-001 305" or "R-001: 305", one reel per line → [{ reelNumber, length }]. */
export function parseReels(text: string) {
  return text
    .split(/\n/)
    .map((s) => s.trim())
    .filter(Boolean)
    .map((s) => {
      const m = s.match(/^(.+?)[\s:=]+([\d.,]+)\s*m?$/i);
      return m ? { reelNumber: m[1].trim(), length: m[2].replace(/,/g, '') } : { reelNumber: s, length: '0' };
    });
}

export const qty = (n: number | string) => Number(n).toLocaleString(undefined, { maximumFractionDigits: 3 });
