export interface Agent {
  id: string;
  supplierId: string;
  code: string;
  name: string;
  kraPin: string | null;
  phone: string | null;
  email: string | null;
  bankDetails: string | null;
  notes: string | null;
  isActive: boolean;
}

export interface Agreement {
  id: string;
  legalEntityId: string;
  agentId: string;
  agentName: string;
  customerId: string;
  customerName: string;
  businessLineId: string | null;
  businessLineName: string | null;
  basis: 'PERCENT' | 'FIXED';
  rate: number | null;
  fixedAmount: number | null;
  term: 'RECURRING' | 'ONE_OFF';
  payableOn: 'INVOICE' | 'PAYMENT';
  quotationId: string | null;
  quotationNumber: string | null;
  invoiceId: string | null;
  invoiceNumber: string | null;
  startDate: string;
  endDate: string | null;
  status: 'ACTIVE' | 'ENDED';
  notes: string | null;
}

export interface Commission {
  id: string;
  agreementId: string;
  agentId: string;
  agentName: string;
  invoiceId: string;
  invoiceNumber: string;
  invoiceDate: string;
  customerName: string;
  businessLineId: string | null;
  businessLineName: string | null;
  basis: 'PERCENT' | 'FIXED';
  rate: number | null;
  payableOn: 'INVOICE' | 'PAYMENT';
  baseAmount: number;
  amount: number;
  amountAfterCredits: number;
  earned: number;
  billed: number;
  paid: number;
  payableNow: number;
  status: 'AWAITING_PAYMENT' | 'DUE' | 'BILLED' | 'PAID' | 'CREDITED';
}

export interface AgentSummary {
  agentId: string;
  agentName: string;
  earned: number;
  billed: number;
  paid: number;
  payableNow: number;
  awaitingPayment: number;
}

/** "5% of invoice before VAT" or "KES 10,000 per invoice". */
export function describeRate(a: { basis: string; rate: number | null; fixedAmount?: number | null }, currency: string, money: (n: number) => string) {
  return a.basis === 'PERCENT' ? `${Number(a.rate)}% before VAT` : `${currency} ${money(Number(a.fixedAmount))} per invoice`;
}

export function describeTerm(a: Agreement) {
  const when = a.payableOn === 'PAYMENT' ? 'due as the customer pays' : 'due when invoiced';
  if (a.term === 'RECURRING') return `Every invoice${a.endDate ? ` until ${a.endDate}` : ' while the business continues'}, ${when}`;
  const doc = a.invoiceNumber ?? (a.quotationNumber ? `the invoice for ${a.quotationNumber}` : 'the next invoice');
  return `Once, on ${doc}, ${when}`;
}
