/** The permission catalogue from /api/v1/permissions: every permission, by part of the ERP. */
export type Level = 'VIEW' | 'EDIT' | 'APPROVE';

export interface PermissionInfo { code: string; level: Level; label: string; description: string }
export interface ModuleInfo { key: string; name: string; permissions: PermissionInfo[] }

export interface Role {
  id: string;
  /** The department it belongs to, and the role it reports to (null for the department head). */
  department: string | null;
  reportsToId: string | null;
  reportsToName: string | null;
  code: string;
  name: string;
  description: string | null;
  permissions: string[];
  system: boolean;
  /** Active people who hold the role. */
  users: number;
}

/** What a set of permissions allows in one module, as shown in the matrix. */
export type Access = 'none' | 'self' | 'view' | 'request' | 'some-edit' | 'edit' | 'full';

export const ACCESS_LABEL: Record<Access, string> = {
  none: 'No access',
  self: 'Own hours only',
  view: 'View only',
  request: 'View, ask HR',
  'some-edit': 'Limited edit',
  edit: 'Edit',
  full: 'Full',
};

/** Booking your own hours is self-service: it does not make someone an editor of projects. */
const SELF_SERVICE = ['timesheets.record'];
/** Someone who can change employee records directly has no need to ask HR. */
const IMPLIED: Record<string, string> = { 'hr.request': 'hr.manage' };

export function accessIn(module: ModuleInfo, held: string[] | Set<string>): Access {
  const raw = (c: string) => (held instanceof Set ? held.has(c) : held.includes(c));
  const has = (c: string) => raw(c) || (IMPLIED[c] !== undefined && raw(IMPLIED[c]));
  const perms = module.permissions.filter((p) => !SELF_SERVICE.includes(p.code));
  const mine = perms.filter((p) => has(p.code));
  if (mine.length === 0) return module.permissions.some((p) => SELF_SERVICE.includes(p.code) && raw(p.code)) ? 'self' : 'none';
  if (mine.length === perms.length) return 'full';
  const edits = perms.filter((p) => p.level === 'EDIT');
  const heldEdits = edits.filter((p) => has(p.code));
  if (heldEdits.length === 1 && heldEdits[0].code === 'hr.request') return 'request';
  if (heldEdits.length === 0 && !mine.some((p) => p.level === 'APPROVE')) return 'view';
  return heldEdits.length === edits.length ? 'edit' : 'some-edit';
}

/** Section keys in the main menu mapped to catalogue modules, for the "view only" notice. */
export const SECTION_MODULES: Record<string, string[]> = {
  sales: ['sales'],
  purchasing: ['purchasing'],
  projects: ['projects'],
  service: ['service'],
  engineering: ['engineering'],
  inventory: ['inventory'],
  commissions: ['commissions'],
  accounting: ['accounting'],
  group: ['accounting'],
};

/** True when the user can look at a section but not change its records. */
export function viewOnly(catalog: ModuleInfo[], sectionKey: string, held: string[]): boolean {
  const keys = SECTION_MODULES[sectionKey];
  if (!keys) return false;
  const modules = catalog.filter((m) => keys.includes(m.key));
  return modules.length > 0 && modules.every((m) => accessIn(m, held) === 'view');
}

/** Where each part of the ERP lives in the main menu. */
export const MODULE_SECTION: Record<string, string> = {
  sales: 'sales', purchasing: 'purchasing', projects: 'projects', service: 'service', engineering: 'engineering',
  inventory: 'inventory', people: 'people', payroll: 'people', commissions: 'commissions', accounting: 'accounting',
};
