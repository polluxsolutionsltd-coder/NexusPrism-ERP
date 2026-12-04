export interface Customer {
  id: string;
  code: string;
  name: string;
  kraPin: string | null;
  email: string | null;
  phone: string | null;
  address: string | null;
  currency: string;
  paymentTermsDays: number;
  internalEntityId: string | null;
  isActive: boolean;
}

export interface DocLine {
  lineNo: number;
  itemCode: string | null;
  description: string;
  quantity: number;
  unitPrice: number;
  discountPercent: number;
  taxCode: string;
  businessLineId: string | null;
  incomeAccountId?: string | null;
  netAmount: number;
  taxAmount: number;
  serviceFrom?: string | null;
  serviceTo?: string | null;
}

export interface InvoiceHeader {
  id: string;
  legalEntityId: string;
  number: string;
  kind: 'INVOICE' | 'CREDIT_NOTE';
  customerId: string;
  customerName: string;
  invoiceDate: string;
  dueDate: string;
  currency: string;
  exchangeRate: number;
  status: string;
  quotationId: string | null;
  originalInvoiceId: string | null;
  reference: string | null;
  notes: string | null;
  subtotal: number;
  taxTotal: number;
  total: number;
  amountPaid: number;
  amountCredited: number;
  balanceDue: number;
  journalEntryId: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId?: string | null;
  projectNumber?: string | null;
  projectName?: string | null;
  revenueArrangementId?: string | null;
  revenueArrangementNumber?: string | null;
}

export interface Invoice {
  header: InvoiceHeader;
  lines: DocLine[];
}

export interface QuotationHeader {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  quoteDate: string;
  validUntil: string;
  currency: string;
  exchangeRate: number;
  status: string;
  reference: string | null;
  notes: string | null;
  subtotal: number;
  taxTotal: number;
  total: number;
  invoiceId: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId?: string | null;
  projectNumber?: string | null;
  projectName?: string | null;
}

export interface Quotation {
  header: QuotationHeader;
  lines: DocLine[];
}

export interface ReceiptView {
  id: string;
  number: string;
  customerName: string;
  receiptDate: string;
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

export interface AgingRow {
  partyId: string;
  partyName: string;
  current: number;
  days1To30: number;
  days31To60: number;
  days61To90: number;
  over90: number;
  total: number;
}
