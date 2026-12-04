export type Employee = {
  id: string; legalEntityId: string; code: string; name: string; jobTitle: string | null; employmentType: string;
  department: string | null; nationalId: string | null; kraPin: string | null; nssfNumber: string | null; shifNumber: string | null;
  dateOfBirth: string | null; gender: string | null; phone: string | null; email: string | null; address: string | null;
  nextOfKin: string | null; nextOfKinPhone: string | null; hireDate: string | null; endDate: string | null; endReason: string | null;
  managerId: string | null; managerName: string | null; userId: string | null; userName: string | null; isActive: boolean;
  certificationsDue: number;
};
export type Certification = {
  id: string; staffId: string; staffCode: string; staffName: string; name: string; issuer: string | null; number: string | null;
  issuedOn: string | null; expiresOn: string | null; notes: string | null; state: 'NO_EXPIRY' | 'EXPIRED' | 'EXPIRING' | 'VALID';
};
export type Balance = {
  leaveTypeId: string; code: string; name: string; entitlement: number | null; carriedForward: number | null; adjustments: number;
  taken: number; pending: number; remaining: number | null; available: number | null;
};
export type LeaveRequest = {
  id: string; staffId: string; staffCode: string; staffName: string; leaveTypeId: string; typeCode: string; typeName: string;
  startDate: string; endDate: string; days: number; reason: string | null; cover: string | null; status: string;
  decisionNote: string | null; requestedByName: string | null; requestedAt: string; decidedByName: string | null; decidedAt: string | null;
};
export type EmployeeDetail = { employee: Employee; certifications: Certification[]; balances: Balance[]; leave: LeaveRequest[] };
export type LeaveType = {
  id: string; code: string; name: string; daysPerYear: number | null; counts: string; isPaid: boolean; proRata: boolean;
  carryForward: number; gender: string | null; isActive: boolean;
};
export type Holiday = { holidayDate: string; name: string };
export type Adjustment = { id: string; leaveTypeId: string; typeName: string; leaveYear: number; days: number; reason: string; createdByName: string | null; createdAt: string };

export const EMPLOYMENT_TYPES: [string, string][] = [
  ['PERMANENT', 'Permanent'], ['CONTRACT', 'Fixed-term contract'], ['CASUAL', 'Casual'], ['INTERN', 'Intern'], ['CONSULTANT', 'Consultant'],
];
export const CERT_STATE: Record<string, [string, string]> = {
  EXPIRED: ['Expired', 'bad'], EXPIRING: ['Expiring soon', 'warn'], VALID: ['Valid', 'good'], NO_EXPIRY: ['No expiry', 'neutral'],
};
export const days = (n: number | string | null | undefined) => (n == null ? '–' : String(Number(n)));
export type FieldChange = { field: string; label: string; from: string | null; to: string | null };
export type ChangeRequest = {
  id: string; staffId: string; staffCode: string; staffName: string; reason: string; status: string;
  requestedBy: string; requestedByName: string | null; requestedAt: string; decidedByName: string | null;
  decidedAt: string | null; decisionNote: string | null; changes: FieldChange[];
};
