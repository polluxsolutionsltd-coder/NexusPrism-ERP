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
}

export interface Me {
  user: UserSummary;
  permissions: string[];
  tenantId: string;
}

async function request<T>(path: string, init: RequestInit = {}, token?: string): Promise<T> {
  const headers = new Headers(init.headers);
  headers.set('Content-Type', 'application/json');
  if (token) headers.set('Authorization', `Bearer ${token}`);
  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    const problem = await res.json().catch(() => null);
    throw new Error(problem?.detail ?? `Request failed (${res.status})`);
  }
  return res.json() as Promise<T>;
}

export const api = {
  login: (tenant: string, email: string, password: string) =>
    request<LoginResponse>('/api/v1/auth/login', { method: 'POST', body: JSON.stringify({ tenant, email, password }) }),
  me: (token: string) => request<Me>('/api/v1/me', {}, token),
  legalEntities: (token: string) => request<LegalEntity[]>('/api/v1/legal-entities', {}, token),
  users: (token: string) => request<UserSummary[]>('/api/v1/users', {}, token),
};
