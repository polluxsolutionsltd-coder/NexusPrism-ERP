import { jwtVerify } from 'jose';

/** Claims issued by the Java core's TokenService. */
export interface Principal {
  userId: string;
  tenantId: string;
  email: string;
  roles: string[];
  permissions: string[];
}

export class Unauthorized extends Error {}

/** Verifies an HS256 access token from the Java core and returns the caller. */
export async function verifyBearer(
  authorization: string | undefined,
  secret: string,
  issuer: string,
): Promise<Principal> {
  if (!authorization?.startsWith('Bearer ')) {
    throw new Unauthorized('Missing bearer token');
  }
  try {
    const { payload } = await jwtVerify(
      authorization.slice('Bearer '.length),
      new TextEncoder().encode(secret),
      { issuer, algorithms: ['HS256'] },
    );
    if (typeof payload.sub !== 'string' || typeof payload.tenant_id !== 'string') {
      throw new Unauthorized('Token is missing subject or tenant');
    }
    return {
      userId: payload.sub,
      tenantId: payload.tenant_id,
      email: String(payload.email ?? ''),
      roles: Array.isArray(payload.roles) ? payload.roles.map(String) : [],
      permissions: Array.isArray(payload.perms) ? payload.perms.map(String) : [],
    };
  } catch (error) {
    if (error instanceof Unauthorized) throw error;
    throw new Unauthorized('Invalid or expired token');
  }
}
