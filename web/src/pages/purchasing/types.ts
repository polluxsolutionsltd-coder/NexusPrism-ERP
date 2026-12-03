import type { DocLine } from '../sales/types';

export interface Supplier {
  id: string;
  code: string;
  name: string;
  kraPin: string | null;
  email: string | null;
  phone: string | null;
  address: string | null;
  bankDetails: string | null;
  currency: string;
  paymentTermsDays: number;
  internalEntityId: string | null;
  isActive: boolean;
}

export type PurchaseLine = Omit<DocLine, 'incomeAccountId'> & { expenseAccountId: string | null };

export interface BillHeader {
  id: string;
  number: string;
  supplierId: string;
  supplierName: string;
  supplierInvoiceNumber: string;
  billDate: string;
  dueDate: string;
  currency: string;
  exchangeRate: number;
  status: string;
  purchaseOrderId: string | null;
  purchaseOrderNumber: string | null;
  notes: string | null;
  subtotal: number;
  taxTotal: number;
  total: number;
  amountPaid: number;
  amountCredited: number;
  balanceDue: number;
  sourceInvoiceId: string | null;
  sourceInvoiceNumber: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId?: string | null;
  projectNumber?: string | null;
  projectName?: string | null;
}

export interface Bill {
  header: BillHeader;
  lines: PurchaseLine[];
}

export interface OrderHeader {
  id: string;
  number: string;
  supplierId: string;
  supplierName: string;
  orderDate: string;
  expectedDate: string | null;
  currency: string;
  exchangeRate: number;
  status: string;
  reference: string | null;
  notes: string | null;
  subtotal: number;
  taxTotal: number;
  total: number;
  billed: number;
  approvedByName: string | null;
  approvedAt: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId?: string | null;
  projectNumber?: string | null;
  projectName?: string | null;
}

export interface PurchaseOrder {
  header: OrderHeader;
  lines: PurchaseLine[];
}

export interface PaymentView {
  id: string;
  number: string;
  supplierName: string;
  paymentDate: string;
  currency: string;
  method: string;
  reference: string | null;
  bankAccountName: string;
  amount: number;
  withheldVat: number;
  withheldTax: number;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId?: string | null;
  projectNumber?: string | null;
  projectName?: string | null;
}
