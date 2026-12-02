import Fastify, { type FastifyInstance } from 'fastify';
import { Unauthorized, verifyBearer, type Principal } from './auth.js';
import type { Config } from './config.js';

declare module 'fastify' {
  interface FastifyRequest {
    principal?: Principal;
  }
}

/**
 * Real-time and sync gateway. Phase 0 only proves shared authentication with the Java core.
 * Later phases add MQTT device events, SLA timers (BullMQ) and offline PWA sync here.
 */
export function buildApp(config: Config): FastifyInstance {
  const app = Fastify({ logger: process.env.NODE_ENV !== 'test' });

  app.get('/health', async () => ({ status: 'UP' }));

  app.register(async (secured) => {
    secured.addHook('onRequest', async (request, reply) => {
      try {
        request.principal = await verifyBearer(request.headers.authorization, config.jwtSecret, config.jwtIssuer);
      } catch (error) {
        if (error instanceof Unauthorized) {
          return reply.code(401).send({ title: 'Unauthorized', detail: error.message });
        }
        throw error;
      }
    });

    secured.get('/api/v1/realtime/whoami', async (request) => request.principal);
  });

  return app;
}
