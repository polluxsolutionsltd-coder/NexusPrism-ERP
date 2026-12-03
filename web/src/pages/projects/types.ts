export interface Tender {
  id: string;
  legalEntityId: string;
  number: string;
  title: string;
  tenderRef: string | null;
  customerId: string | null;
  buyer: string;
  buyerName: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  description: string | null;
  stage: string;
  status: string;
  closingDate: string | null;
  siteVisitDate: string | null;
  currency: string;
  estimatedValue: string | null;
  bidAmount: string | null;
  bidSecurityAmount: string | null;
  bidSecurityExpiry: string | null;
  quotationId: string | null;
  quotationNumber: string | null;
  outcomeReason: string | null;
  outcomeNotes: string | null;
  outcomeDate: string | null;
  winningBidder: string | null;
  winningAmount: string | null;
  projectId: string | null;
  projectNumber: string | null;
}

export interface HistoryEvent {
  id: number;
  kind: string;
  fromStage: string | null;
  toStage: string | null;
  status: string | null;
  note: string | null;
  createdByName: string | null;
  createdAt: string;
}

export interface TenderDetail {
  tender: Tender;
  events: HistoryEvent[];
}

export interface TenderSummary {
  byStatus: { key: string; count: number }[];
  winRate: string | null;
  lostByStage: { key: string; count: number }[];
  lostByReason: { key: string; count: number }[];
}

export interface Project {
  id: string;
  legalEntityId: string;
  number: string;
  name: string;
  description: string | null;
  origin: string;
  customerId: string | null;
  customerName: string | null;
  tenderId: string | null;
  tenderNumber: string | null;
  businessLineId: string | null;
  businessLineName: string | null;
  stage: string;
  status: string;
  stopReason: string | null;
  outcomeNotes: string | null;
  manager: string | null;
  startDate: string | null;
  targetDate: string | null;
  closedDate: string | null;
  supportUntil: string | null;
  contractValue: string | null;
  quotedValue: string | null;
  budget: string | null;
  invoiced: string;
  costs: string;
}

export interface LinkedDocument {
  type: string;
  id: string;
  number: string;
  date: string;
  partyName: string;
  status: string;
  currency: string;
  total: string;
  baseNet: string;
}

export interface ProjectDetail {
  project: Project;
  financials: {
    quoted: string;
    invoiced: string;
    costs: string;
    onOrder: string;
    commission: string | null;
    commissionIncluded: boolean;
    margin: string;
    budgetLeft: string | null;
  };
  documents: LinkedDocument[];
  events: HistoryEvent[];
}

export const TENDER_STAGES: [string, string][] = [
  ['OPPORTUNITY', 'Opportunity identified'],
  ['BID_DECISION', 'Bid / no-bid decision'],
  ['DOCUMENTS', 'Tender documents obtained'],
  ['CLARIFICATION', 'Site visit and clarifications'],
  ['PREPARATION', 'Bid preparation'],
  ['SUBMITTED', 'Bid submitted'],
  ['OPENING', 'Tender opening'],
  ['EVALUATION', 'Evaluation'],
  ['AWARD', 'Award / negotiation'],
];

export const TENDER_RESULTS: [string, string][] = [
  ['WON', 'Won'],
  ['LOST', 'Lost'],
  ['NOT_BID', 'Not bid / withdrew'],
  ['CANCELLED', 'Cancelled by the buyer'],
];

export const TENDER_REASONS: [string, string][] = [
  ['PRICE', 'Price too high'],
  ['TECHNICAL', 'Technically non-compliant'],
  ['DOCUMENTS', 'Missing or wrong mandatory documents'],
  ['EXPERIENCE', 'Experience or references'],
  ['LATE_SUBMISSION', 'Late submission'],
  ['BID_SECURITY', 'Bid security'],
  ['CAPACITY', 'No capacity or resources to bid'],
  ['BUYER_CANCELLED', 'Buyer cancelled the tender'],
  ['NOT_PURSUED', 'Decided not to pursue'],
  ['OTHER', 'Other'],
];

export const PROJECT_STAGES: [string, string][] = [
  ['IDEA', 'Idea'],
  ['PROOF_OF_CONCEPT', 'Proof of concept'],
  ['PROTOTYPE', 'Prototype (bespoke hardware)'],
  ['PILOT', 'Pilot / field trial'],
  ['PROPOSAL', 'Scoping and proposal'],
  ['DESIGN', 'Design'],
  ['PROCUREMENT', 'Procurement'],
  ['IMPLEMENTATION', 'Implementation'],
  ['TESTING', 'Testing and commissioning'],
  ['HANDOVER', 'Handover'],
  ['SUPPORT', 'Support'],
];

/** The usual path for each kind of project; any stage can still be chosen. */
export const PROJECT_PATHS: Record<string, string[]> = {
  INTERNAL: ['IDEA', 'PROOF_OF_CONCEPT', 'PROTOTYPE', 'PILOT', 'IMPLEMENTATION', 'HANDOVER', 'SUPPORT'],
  CUSTOMER: ['PROPOSAL', 'DESIGN', 'PROCUREMENT', 'IMPLEMENTATION', 'TESTING', 'HANDOVER', 'SUPPORT'],
  TENDER: ['DESIGN', 'PROCUREMENT', 'IMPLEMENTATION', 'TESTING', 'HANDOVER', 'SUPPORT'],
};

export const PROJECT_ORIGINS: [string, string][] = [
  ['INTERNAL', 'Company idea'],
  ['CUSTOMER', 'Brought in by a customer'],
  ['TENDER', 'Won tender'],
];

export const PROJECT_STATUSES: [string, string][] = [
  ['ACTIVE', 'Active'],
  ['ON_HOLD', 'On hold'],
  ['COMPLETED', 'Completed'],
  ['STOPPED', 'Stopped'],
];

export const STOP_REASONS: [string, string][] = [
  ['NOT_FEASIBLE', 'Not feasible (PoC or prototype failed)'],
  ['FUNDING', 'No funding or budget'],
  ['CUSTOMER_DECLINED', 'Customer declined or not secured'],
  ['LOST_TO_COMPETITOR', 'Lost to a competitor'],
  ['PRICE', 'Price'],
  ['PRIORITIES', 'Changed priorities'],
  ['OTHER', 'Other'],
];

export function label(list: [string, string][], key: string | null | undefined): string {
  if (!key) return '';
  return list.find(([k]) => k === key)?.[1] ?? key.replaceAll('_', ' ').toLowerCase();
}
