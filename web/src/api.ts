export interface LoginResponse {
  accessToken: string;
  expiresAt: string;
  tenantId: string;
  roles: string[];
  permissions: string[];
}

export interface UserSummary {
  id: string;
  email: string;
  fullName: string;
  status: string;
  lastLoginAt: string | null;
  roles: string[];
}

export interface LegalEntity {
  id: string;
  code: string;
  name: string;
  taxPin: string | null;
  baseCurrency: string;
  countryCode: string;
  isActive: boolean;
  booksLockedUntil: string | null;
  address: string | null;
  phone: string | null;
  email: string | null;
  website: string | null;
  paymentDetails: string | null;
  /** When the logo was last changed; null when the company has no logo. */
  logoUpdatedAt: string | null;
  /** The company's country: its sales tax rates and what its tax number is called. */
  countryPack?: CountryPack;
}

export interface CountryPack {
  code: string;
  name: string;
  defaultCurrency: string | null;
  taxName: string;
  taxIdLabel: string;
  taxAuthority: string;
  taxCodes: { code: string; label: string; rate: number; available: boolean }[];
  eInvoicing: string | null;
  eInvoicingIntegrated: boolean;
  payroll: boolean;
  notes: string;
}

/** One of the signed-in person's roles, as shown on their profile. */
export interface MyRole {
  code: string;
  name: string;
  jobDescription: string | null;
  department: string | null;
  reportsTo: string | null;
}

export interface Me {
  user: UserSummary;
  permissions: string[];
  tenantId: string;
  roles: MyRole[];
}

/** Thrown for any non-2xx response; status 401 means the session has expired. */
export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

async function send(path: string, init: RequestInit, token?: string): Promise<Response> {
  const headers = new Headers(init.headers);
  if (!headers.has('Content-Type') && !(init.body instanceof Blob)) headers.set('Content-Type', 'application/json');
  if (token) headers.set('Authorization', `Bearer ${token}`);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const problem = await res.json().catch(() => null);
    const generic = !problem?.detail || /^access (is )?denied\.?$/i.test(problem.detail);
    const detail = res.status === 403 && generic
      ? 'Your role does not allow this. Ask an administrator if you need it; a change of role applies when you next sign in.'
      : problem?.detail ?? null;
    throw new ApiError(res.status, detail ?? `Request failed (${res.status})`);
  }
  return res;
}

async function request<T>(path: string, init: RequestInit = {}, token?: string): Promise<T> {
  const res = await send(path, init, token);
  const text = await res.text();
  return (text ? JSON.parse(text) : null) as T;
}

/** A client bound to the signed-in user's token. */
export function client(token: string) {
  return {
    get: <T>(path: string) => request<T>(path, {}, token),
    post: <T>(path: string, body?: unknown) =>
      request<T>(path, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) }, token),
    put: <T>(path: string, body?: unknown) =>
      request<T>(path, { method: 'PUT', body: body === undefined ? undefined : JSON.stringify(body) }, token),
    del: <T>(path: string) => request<T>(path, { method: 'DELETE' }, token),
    /** Uploads a file as the raw request body, e.g. a logo image. */
    putFile: <T>(path: string, file: Blob) =>
      request<T>(path, { method: 'PUT', body: file, headers: { 'Content-Type': file.type || 'application/octet-stream' } }, token),
    /** Sends a file as the raw request body; details go in the query string. */
    postFile: <T>(path: string, file: Blob) =>
      request<T>(path, { method: 'POST', body: file, headers: { 'Content-Type': 'application/octet-stream' } }, token),
    /** Sends text such as a CSV file as the request body. */
    postText: <T>(path: string, text: string, type = 'text/csv') =>
      request<T>(path, { method: 'POST', body: text, headers: { 'Content-Type': type } }, token),
    /** Downloads a binary response such as a PDF or an image. */
    blob: async (path: string) => (await send(path, {}, token)).blob(),
  };
}

export type Client = ReturnType<typeof client>;

export const api = {
  login: (tenant: string, email: string, password: string) =>
    request<LoginResponse>('/api/v1/auth/login', { method: 'POST', body: JSON.stringify({ tenant, email, password }) }),
  /** Requests that need no sign-in, such as creating a workspace. */
  get: <T>(path: string) => request<T>(path),
  post: <T>(path: string, body: unknown) => request<T>(path, { method: 'POST', body: JSON.stringify(body) }),
};

/** Builds a query string, leaving out empty values. */
export function qs(params: Record<string, string | number | null | undefined>): string {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== null && v !== undefined && v !== '') p.set(k, String(v));
  const s = p.toString();
  return s ? `?${s}` : '';
}
