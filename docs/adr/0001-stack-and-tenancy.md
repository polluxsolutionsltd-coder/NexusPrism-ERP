# ADR 0001: Stack and tenant isolation

- **Status:** Accepted
- **Date:** 2026-12-02

## Context

NexusPrism ERP will run Pollux and Millenium first and then be sold to other firms. The
specification calls for Java and Node.js services on PostgreSQL with row-level security.

## Decision

- Java 21 with Spring Boot 4 for the transactional core, using plain SQL through
  `JdbcClient` and Flyway migrations. Plain SQL keeps row-level security behaviour visible
  and avoids surprises from an ORM's caching.
- Node.js 22 with TypeScript and Fastify for the realtime gateway.
- React with TypeScript and Vite for the web portal.
- One shared PostgreSQL schema with `tenant_id` on every tenant-scoped row, enforced by
  forced row-level security. The application role cannot bypass it.
- A tenant is a customer of the product. It contains one or more legal entities.

## Consequences

- A missing `WHERE tenant_id = …` cannot leak data between customers.
- Every new tenant-scoped table must enable and force row-level security. A test fails
  the build if it does not.
- Two backend languages cost more to build and run. The Node.js service stays thin until
  real-time load justifies it.
- Customers who need full isolation can later be offered a dedicated database, as the
  specification allows.
