export type Run = {
  id: string; legalEntityId: string; number: string; period: string; payDate: string; status: string; notes: string | null;
  journalEntryId: string | null; journalNumber: string | null; paymentEntryId: string | null; paymentNumber: string | null; paidOn: string | null;
  createdByName: string | null; approvedByName: string | null; approvedAt: string | null; people: number;
  grossPay: number; paye: number; nssf: number; shif: number; housingLevy: number; otherDeductions: number; netPay: number;
  employerNssf: number; employerHousing: number; nita: number;
  /** Outside Kenya: social security and levies, the employee's and the employer's parts. */
  statutoryEmployee: number; statutoryEmployer: number;
};
export type Slip = {
  id: string; runId: string; staffId: string; staffCode: string; staffName: string; department: string | null; kraPin: string | null;
  nssfNumber: string | null; shifNumber: string | null; nationalId: string | null; jobTitle: string | null; payBasis: string;
  hours: number | null; unpaidDays: number; grossPay: number; taxableGross: number; nssfTier1: number; nssfTier2: number; shif: number;
  housingLevy: number; taxablePay: number; taxCharged: number; personalRelief: number; paye: number; otherDeductions: number;
  netPay: number; employerNssf: number; employerHousing: number; nita: number; paymentMethod: string; payTo: string | null;
  countryCode: string; statutory: Contribution[]; statutoryEmployee: number; statutoryEmployer: number;
};
/** A contribution or levy on a payslip outside Kenya. */
export type Contribution = { code: string; label: string; base: number; employee: number; employer: number };
export type SlipLine = { id: number; kind: 'EARNING' | 'DEDUCTION'; name: string; amount: number; taxable: boolean; source: string };
export type Warning = { staffId: string; staffName: string; message: string };
export type RunDetail = { run: Run; payslips: Slip[]; warnings: Warning[] };
export type SlipDetail = { run: Run; payslip: Slip; lines: SlipLine[] };
export type PayRow = {
  staffId: string; code: string; name: string; employmentType: string; department: string | null; isActive: boolean; configured: boolean;
  payBasis: string | null; basicSalary: number | null; hourlyRate: number | null; paymentMethod: string | null; onPayroll: boolean | null;
  recurringEarnings: number; recurringDeductions: number;
};
export type Pay = {
  staffId: string; payBasis: string; basicSalary: number | null; hourlyRate: number | null; paymentMethod: string; bankName: string | null;
  bankBranch: string | null; bankAccount: string | null; mpesaPhone: string | null; onPayroll: boolean;
};
export type PayItem = { id: string; kind: 'EARNING' | 'DEDUCTION'; name: string; amount: number; taxable: boolean; fromMonth: string; toMonth: string | null };
export type PayDetail = { staffId: string; code: string; name: string; employmentType: string; pay: Pay | null; items: PayItem[] };
export type Band = { upTo: number | null; rate: number };
export type Rates = {
  effectiveFrom: string; payeBands: Band[]; personalRelief: number; nssfRate: number; nssfLowerLimit: number; nssfUpperLimit: number;
  shifRate: number; shifMinimum: number; housingRate: number; nitaPerHead: number; notes: string | null;
};
export type MySlip = { id: string; runNumber: string; period: string; payDate: string; grossPay: number; netPay: number };

export const monthName = (iso: string) => new Date(`${iso}T00:00:00`).toLocaleDateString('en-GB', { month: 'long', year: 'numeric' });

/** What the run costs the company: gross pay plus everything the employer pays on top. */
export const employerCost = (r: Run) => Number(r.grossPay) + Number(r.employerNssf) + Number(r.employerHousing) + Number(r.nita)
  + Number(r.statutoryEmployer ?? 0);

export type ContributionRule = {
  code: string; label: string; employeeRate: number; employerRate: number; base: 'GROSS' | 'TAXABLE' | 'NET';
  deductible: boolean; cap: number | null; minEmployees: number | null;
};
export type CountryRates = {
  countryCode: string; effectiveFrom: string; payeBands: Band[]; personalRelief: number; contributions: ContributionRule[]; notes: string | null;
};
