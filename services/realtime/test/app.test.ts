import { SignJWT } from 'jose';
import { afterAll, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { loadConfig } from '../src/config.js';

const config = loadConfig({ JWT_SECRET: 'test-secret-that-is-at-least-32-bytes-long', JWT_ISSUER: 'nexusprism-core' });
const app = buildApp(config);
afterAll(() => app.close());

async function token(claims: Record<string, unknown>, opts: { secret?: string; issuer?: string; expired?: boolean } = {}) {
  const now = Math.floor(Date.now() / 1000);
  return new SignJWT(claims)
    .setProtectedHeader({ alg: 'HS256' })
    .setSubject('11111111-1111-1111-1111-111111111111')
    .setIssuer(opts.issuer ?? config.jwtIssuer)
    .setIssuedAt(now - 120)
    .setExpirationTime(opts.expired ? now - 60 : now + 600)
    .sign(new TextEncoder().encode(opts.secret ?? config.jwtSecret));
}

describe('realtime gateway', () => {
  it('reports health without a token', async () => {
    const res = await app.inject({ method: 'GET', url: '/health' });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toEqual({ status: 'UP' });
  });

  it('accepts a token issued by the Java core and exposes the tenant', async () => {
    const jwt = await token({ tenant_id: 'aaaaaaaa-0000-0000-0000-000000000000', email: 'a@b.test', roles: ['ADMIN'], perms: ['users.read'] });
    const res = await app.inject({ method: 'GET', url: '/api/v1/realtime/whoami', headers: { authorization: `Bearer ${jwt}` } });
    expect(res.statusCode).toBe(200);
    expect(res.json()).toMatchObject({
      tenantId: 'aaaaaaaa-0000-0000-0000-000000000000',
      roles: ['ADMIN'],
      permissions: ['users.read'],
    });
  });

  it.each([
    ['no token', undefined],
    ['garbage', 'Bearer nope'],
  ])('rejects %s', async (_label, header) => {
    const res = await app.inject({ method: 'GET', url: '/api/v1/realtime/whoami', headers: header ? { authorization: header } : {} });
    expect(res.statusCode).toBe(401);
  });

  it('rejects wrong secret, wrong issuer, expired token and missing tenant', async () => {
    const bad = [
      await token({ tenant_id: 't' }, { secret: 'another-secret-that-is-at-least-32-bytes' }),
      await token({ tenant_id: 't' }, { issuer: 'someone-else' }),
      await token({ tenant_id: 't' }, { expired: true }),
      await token({}),
    ];
    for (const jwt of bad) {
      const res = await app.inject({ method: 'GET', url: '/api/v1/realtime/whoami', headers: { authorization: `Bearer ${jwt}` } });
      expect(res.statusCode).toBe(401);
    }
  });

  it('refuses a JWT secret shorter than 32 bytes', () => {
    expect(() => loadConfig({ JWT_SECRET: 'short' })).toThrow(/32 bytes/);
  });
});
