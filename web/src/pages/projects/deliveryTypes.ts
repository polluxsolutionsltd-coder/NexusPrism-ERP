export interface BoqLine {
  id: number;
  lineNo: number;
  section: string | null;
  kind: string;
  itemId: string | null;
  itemCode: string | null;
  description: string;
  unit: string;
  quantity: number;
  unitCost: number;
  unitPrice: number;
  costTotal: number;
  priceTotal: number;
  requested: number;
  issued: number;
  hours: number;
  inUse: boolean;
}

export const BOQ_KINDS: [string, string][] = [
  ['MATERIAL', 'Materials'],
  ['LABOUR', 'Labour'],
  ['SUBCONTRACT', 'Subcontract'],
  ['EQUIPMENT', 'Equipment hire'],
  ['OTHER', 'Other'],
];

export interface Staff {
  id: string;
  legalEntityId: string;
  code: string;
  name: string;
  jobTitle: string | null;
  costRate: number;
  chargeRate: number | null;
  userId: string | null;
  userName: string | null;
  isActive: boolean;
}

export interface RequisitionHeader {
  id: string;
  number: string;
  projectId: string;
  projectNumber: string;
  projectName: string;
  warehouseId: string;
  warehouseCode: string;
  warehouseName: string;
  neededBy: string | null;
  status: string;
  notes: string | null;
  decisionNote: string | null;
  requestedByName: string | null;
  requestedAt: string;
  decidedByName: string | null;
  decidedAt: string | null;
  requested: number;
  issued: number;
}

export interface RequisitionLine {
  id: number;
  lineNo: number;
  itemId: string;
  itemCode: string;
  itemName: string;
  unit: string;
  tracking: string;
  boqLineId: number | null;
  boqDescription: string | null;
  quantity: number;
  issued: number;
  inStock: number;
}

export interface Requisition {
  header: RequisitionHeader;
  lines: RequisitionLine[];
  issues: { id: string; number: string; docDate: string; warehouseCode: string; totalValue: number }[];
}

export const REQUISITION_STATUSES: [string, string][] = [
  ['SUBMITTED', 'Awaiting approval'],
  ['APPROVED', 'Approved'],
  ['PARTLY_ISSUED', 'Partly issued'],
  ['ISSUED', 'Issued'],
  ['REJECTED', 'Rejected'],
  ['CANCELLED', 'Cancelled'],
];

export interface TimeEntry {
  id: string;
  staffId: string;
  staffCode: string;
  staffName: string;
  projectId: string;
  projectNumber: string;
  projectName: string;
  boqLineId: number | null;
  boqDescription: string | null;
  workDate: string;
  hours: number;
  description: string | null;
  billable: boolean;
  status: string;
  costRate: number;
  chargeRate: number | null;
  cost: number;
  decisionNote: string | null;
  decidedByName: string | null;
}

export interface Costing {
  budget: { kind: string; cost: number; price: number }[];
  actuals: {
    materials: number; purchases: number; labour: number; total: number;
    labourHours: number; pendingHours: number; pendingLabour: number; invoiced: number;
  };
  materials: { itemId: string; itemCode: string; itemName: string; unit: string; budgetQuantity: number | null; budgetCost: number | null; issued: number; returned: number; value: number }[];
  labour: { staffId: string; staffName: string; hours: number; billableHours: number; cost: number; chargeValue: number | null }[];
}
