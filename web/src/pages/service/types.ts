export const ASSET_CATEGORIES: [string, string][] = [
  ['CABLING', 'Structured cabling'],
  ['NETWORK', 'Network equipment'],
  ['SERVER', 'Servers and storage'],
  ['RACK', 'Racks and containment'],
  ['POWER', 'Power (UPS, PDU, generator)'],
  ['COOLING', 'Cooling'],
  ['SECURITY', 'Security, access and fire'],
  ['WEIGHING', 'Weighing system'],
  ['INSTRUMENT', 'Instrument'],
  ['SOFTWARE', 'Software'],
  ['OTHER', 'Other'],
];

export const ASSET_STATUSES: [string, string][] = [
  ['ACTIVE', 'In service'],
  ['UNDER_REPAIR', 'Under repair'],
  ['RETIRED', 'Retired'],
];

export const CONTRACT_KINDS: [string, string][] = [
  ['AMC', 'Annual maintenance (AMC)'],
  ['SUPPORT', 'Support'],
  ['SAAS', 'Software as a service'],
  ['HAAS', 'Hardware as a service'],
  ['WARRANTY', 'Extended warranty'],
];

export const CONTRACT_FREQUENCIES: [string, string][] = [
  ['MONTHLY', 'Monthly'],
  ['QUARTERLY', 'Quarterly'],
  ['SEMI_ANNUALLY', 'Half-yearly'],
  ['ANNUALLY', 'Annually'],
];

export const CONTRACT_STATES: [string, string][] = [
  ['ACTIVE', 'Active'],
  ['NOT_STARTED', 'Not started'],
  ['SUSPENDED', 'Suspended'],
  ['ENDED', 'Ended'],
  ['CANCELLED', 'Cancelled'],
];

export const COVERAGE: [string, string][] = [
  ['BUSINESS', 'Business hours (Mon to Fri, 8am to 5pm)'],
  ['ALWAYS', '24/7'],
];

export const PRIORITIES: [string, string][] = [
  ['CRITICAL', 'Critical'],
  ['HIGH', 'High'],
  ['NORMAL', 'Normal'],
  ['LOW', 'Low'],
];

export function label(list: [string, string][], key: string | null | undefined): string {
  return key ? list.find(([k]) => k === key)?.[1] ?? key : '';
}

export interface Asset {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  name: string;
  category: string;
  site: string | null;
  location: string | null;
  manufacturer: string | null;
  model: string | null;
  serial: string | null;
  itemId: string | null;
  itemCode: string | null;
  projectId: string | null;
  projectNumber: string | null;
  handoverId: string | null;
  handoverNumber: string | null;
  installedOn: string | null;
  warrantyUntil: string | null;
  underWarranty: boolean;
  status: string;
  notes: string | null;
  contractNumbers: string | null;
  deviceId: string | null;
  health: string | null;
  lastSeenAt: string | null;
}

export interface ContractRef {
  id: string;
  number: string;
  title: string;
  kind: string;
  startDate: string;
  endDate: string | null;
  status: string;
}

export interface AssetDetail {
  asset: Asset;
  contracts: ContractRef[];
}

export interface Sla {
  responseCritical: number;
  resolveCritical: number;
  responseHigh: number;
  resolveHigh: number;
  responseNormal: number;
  resolveNormal: number;
  responseLow: number;
  resolveLow: number;
}

export interface Contract {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  title: string;
  kind: string;
  businessLineId: string | null;
  businessLineName: string | null;
  projectId: string | null;
  projectNumber: string | null;
  startDate: string;
  endDate: string | null;
  amount: number;
  taxCode: string;
  frequency: string;
  annualValue: number;
  coverage: string;
  sla: Sla;
  pmVisitsPerYear: number;
  status: string;
  state: string;
  endsSoon: boolean;
  renewedFromId: string | null;
  renewedFromNumber: string | null;
  renewedToNumber: string | null;
  notes: string | null;
  assetCount: number;
  invoicedToDate: number;
  nextPeriodStart: string | null;
  nextPeriodEnd: string | null;
  nextPeriodAmount: number | null;
  usageMetric: string | null;
  usageIncluded: number;
  usageRate: number | null;
}

export interface ContractBilling {
  id: string;
  invoiceId: string;
  invoiceNumber: string;
  invoiceStatus: string;
  invoiceDate: string;
  periodStart: string;
  periodEnd: string;
  amount: number;
}

export interface ContractDetail {
  contract: Contract;
  assets: Asset[];
  billings: ContractBilling[];
  usageBillings: UsageBilling[];
}

export interface UsageBilling {
  id: string;
  periodStart: string;
  periodEnd: string;
  metric: string;
  quantity: number;
  included: number;
  rate: number;
  amount: number;
  invoiceId: string | null;
  invoiceNumber: string | null;
  invoiceStatus: string | null;
}

export interface UsagePeriod {
  contractId: string;
  contractNumber: string;
  customerName: string;
  contractStatus: string;
  metric: string;
  periodStart: string;
  periodEnd: string;
  ended: boolean;
  quantity: number;
  included: number;
  rate: number;
  billable: number;
  amount: number;
}

export interface UsageRun {
  invoiced: { contractId: string; contractNumber: string; customerName: string; invoiceId: string; invoiceNumber: string; periods: number; amount: number }[];
  periodsWithinAllowance: number;
  skipped: string[];
}

export interface Device {
  assetId: string;
  assetNumber: string;
  assetName: string | null;
  customerName: string | null;
  site: string | null;
  status: string | null;
  deviceId: string | null;
  health: string | null;
  healthAt: string | null;
  lastSeenAt: string | null;
  silent: boolean;
  openTicketId: string | null;
  openTicketNumber: string | null;
  faultsLast7Days: number;
}

export interface UnknownDevice {
  deviceId: string;
  events: number;
  firstSeenAt: string;
  lastSeenAt: string;
  lastKind: string;
  lastMessage: string | null;
}

export interface DeviceEvent {
  id: number;
  deviceId: string;
  assetId: string | null;
  assetNumber: string | null;
  externalId: string | null;
  kind: string;
  severity: string;
  code: string | null;
  message: string | null;
  metric: string | null;
  value: number | null;
  occurredAt: string;
  receivedAt: string;
  ticketId: string | null;
  ticketNumber: string | null;
  keyName: string | null;
}

export interface IntegrationKey {
  id: string;
  legalEntityId: string;
  name: string;
  prefix: string;
  createdByName: string | null;
  createdAt: string;
  lastUsedAt: string | null;
  revokedAt: string | null;
  revokedByName: string | null;
  eventsLast7Days: number;
}

export const HEALTH: [string, string][] = [
  ['OK', 'Healthy'],
  ['WARNING', 'Warning'],
  ['FAULT', 'Fault'],
];

export interface Invoiced {
  contractId: string;
  contractNumber: string;
  customerName: string;
  invoiceId: string;
  invoiceNumber: string;
  periods: number;
  periodStart: string;
  periodEnd: string;
  amount: number;
}

export const TICKET_KINDS: [string, string][] = [
  ['FAULT', 'Fault'],
  ['REQUEST', 'Service request'],
  ['QUESTION', 'Question'],
  ['CHANGE', 'Change'],
];

export const TICKET_CHANNELS: [string, string][] = [
  ['PHONE', 'Phone'],
  ['EMAIL', 'Email'],
  ['WHATSAPP', 'WhatsApp'],
  ['SITE', 'On site'],
  ['MONITORING', 'Monitoring alert'],
  ['OTHER', 'Other'],
];

export const TICKET_STATUSES: [string, string][] = [
  ['NEW', 'New'],
  ['IN_PROGRESS', 'In progress'],
  ['WAITING', 'Waiting on customer'],
  ['RESOLVED', 'Resolved'],
  ['CLOSED', 'Closed'],
  ['CANCELLED', 'Cancelled'],
];

/** Where each ticket status may move to, as the server allows. */
export const TICKET_MOVES: Record<string, string[]> = {
  NEW: ['IN_PROGRESS', 'WAITING', 'RESOLVED', 'CANCELLED'],
  IN_PROGRESS: ['WAITING', 'RESOLVED', 'CANCELLED'],
  WAITING: ['IN_PROGRESS', 'RESOLVED', 'CANCELLED'],
  RESOLVED: ['CLOSED', 'IN_PROGRESS'],
  CLOSED: ['IN_PROGRESS'],
  CANCELLED: [],
};

export interface Ticket {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  assetId: string | null;
  assetNumber: string | null;
  assetName: string | null;
  assetSite: string | null;
  contractId: string | null;
  contractNumber: string | null;
  subject: string;
  description: string | null;
  kind: string;
  priority: string;
  channel: string;
  reportedBy: string | null;
  reporterContact: string | null;
  status: string;
  assignedTo: string | null;
  assignedToName: string | null;
  coverage: string;
  responseHours: number;
  resolveHours: number;
  openedAt: string;
  responseDueAt: string;
  resolveDueAt: string;
  firstResponseAt: string | null;
  waitingSince: string | null;
  resolvedAt: string | null;
  closedAt: string | null;
  resolution: string | null;
  responseBreached: boolean;
  resolveBreached: boolean;
  hoursSpent: number;
  chargeable: boolean;
}

export interface TicketUpdate {
  id: number;
  note: string | null;
  hours: number | null;
  fromStatus: string | null;
  toStatus: string | null;
  assignedToName: string | null;
  createdByName: string | null;
  createdAt: string;
  /** Sent from the field app; createdAt is when the technician did it. */
  fromField: boolean;
}

export interface TicketDetail {
  ticket: Ticket;
  updates: TicketUpdate[];
}

export interface Assignee {
  id: string;
  name: string;
  jobTitle: string | null;
}

export interface TicketSummary {
  open: number;
  unassigned: number;
  waiting: number;
  responseBreached: number;
  resolveBreached: number;
  late: number;
  openByPriority: { key: string; count: number }[];
  resolvedLast30Days: number;
  resolvedOnTimePercent: number | null;
}

export const MAINTENANCE_KINDS: [string, string][] = [
  ['PREVENTIVE', 'Preventive maintenance'],
  ['CALIBRATION', 'Calibration'],
  ['VERIFICATION', 'Weights and Measures verification'],
];

export const VISIT_RESULTS: [string, string][] = [
  ['PASS', 'Pass'],
  ['ADJUSTED', 'Adjusted to within tolerance'],
  ['FAIL', 'Fail, needs follow-up'],
];

export interface MaintenancePlan {
  id: string;
  legalEntityId: string;
  assetId: string;
  assetNumber: string;
  assetName: string;
  customerId: string;
  customerName: string;
  site: string | null;
  contractId: string | null;
  contractNumber: string | null;
  kind: string;
  title: string;
  intervalMonths: number;
  nextDue: string;
  lastDone: string | null;
  checklist: string | null;
  isActive: boolean;
  overdue: boolean;
  openVisitId: string | null;
  openVisitNumber: string | null;
  openVisitDate: string | null;
}

export interface Visit {
  id: string;
  legalEntityId: string;
  number: string;
  planId: string | null;
  assetId: string;
  assetNumber: string;
  assetName: string;
  customerName: string;
  site: string | null;
  location: string | null;
  contractId: string | null;
  contractNumber: string | null;
  kind: string;
  title: string;
  scheduledFor: string;
  assignedTo: string | null;
  assignedToName: string | null;
  status: string;
  checklist: string | null;
  doneOn: string | null;
  result: string | null;
  findings: string | null;
  certificateRef: string | null;
  hours: number | null;
  completedByName: string | null;
  overdue: boolean;
}

export interface MaintenanceSummary {
  overdueByKind: { key: string; count: number }[];
  dueNext30Days: number;
  visitsScheduled: number;
  visitsOverdue: number;
  failedLast90Days: number;
}

export const RETURN_STATUSES: [string, string][] = [
  ['RECEIVED', 'Received from customer'],
  ['AT_SUPPLIER', 'At the supplier'],
  ['REPAIRED', 'Repaired'],
  ['REPLACED', 'Replaced'],
  ['REJECTED', 'Rejected (no fault found or not covered)'],
  ['RETURNED', 'Given back to customer'],
  ['CLOSED', 'Closed'],
];

export const RETURN_MOVES: Record<string, string[]> = {
  RECEIVED: ['AT_SUPPLIER', 'REPAIRED', 'REPLACED', 'REJECTED'],
  AT_SUPPLIER: ['REPAIRED', 'REPLACED', 'REJECTED'],
  REPAIRED: ['RETURNED'],
  REPLACED: ['RETURNED'],
  REJECTED: ['RETURNED', 'CLOSED'],
  RETURNED: ['CLOSED'],
  CLOSED: [],
};

export interface ServiceReturn {
  id: string;
  legalEntityId: string;
  number: string;
  customerId: string;
  customerName: string;
  assetId: string | null;
  assetNumber: string | null;
  assetName: string | null;
  ticketId: string | null;
  ticketNumber: string | null;
  item: string;
  serial: string | null;
  fault: string;
  underWarranty: boolean;
  supplierId: string | null;
  supplierName: string | null;
  supplierRef: string | null;
  waybill: string | null;
  status: string;
  receivedOn: string;
  sentOn: string | null;
  outcomeOn: string | null;
  replacementSerial: string | null;
  returnedOn: string | null;
  notes: string | null;
  daysOpen: number;
}

export interface ReturnEvent {
  id: number;
  fromStatus: string | null;
  toStatus: string | null;
  note: string | null;
  createdByName: string | null;
  createdAt: string;
}

export interface ReturnDetail {
  ret: ServiceReturn;
  events: ReturnEvent[];
}
