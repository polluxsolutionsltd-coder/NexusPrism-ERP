export interface Config {
  port: number;
  jwtSecret: string;
  jwtIssuer: string;
}

/** Reads configuration from the environment. The JWT secret and issuer must match the Java core. */
export function loadConfig(env: NodeJS.ProcessEnv = process.env): Config {
  const jwtSecret = env.JWT_SECRET ?? 'dev-only-secret-change-me-0123456789abcdef';
  if (Buffer.byteLength(jwtSecret, 'utf8') < 32) {
    throw new Error('JWT_SECRET must be at least 32 bytes');
  }
  return {
    port: Number(env.PORT ?? 8090),
    jwtSecret,
    jwtIssuer: env.JWT_ISSUER ?? 'nexusprism-core',
  };
}
