# Environment file guide

The root `.env` file contains local configuration used by Docker Compose. It
must remain private and must never be committed. Use `.env.example` for a
shareable template if a template is needed.

## Application

| Variable | Purpose |
| --- | --- |
| `APP_ENV` | Application environment name, such as `local` or `production`. |
| `NEXT_PUBLIC_API_BASE_URL` | API Gateway URL visible to browser-side frontend code. |
| `API_BASE_URL` | Internal API URL used by the frontend container. Compose sets this to the gateway container. |

The frontend supports two UI modes:

- `APP_ENV=test`: renders a service-status dashboard and checks readiness for
  the gateway, authentication, inventory, order, RAG, and report services.
- `APP_ENV=local`: renders the real application UI. Feature pages and business
  workflows must be added here; test-only status dashboards must not be used as
  the local application.

`APP_ENV` is read by the server-rendered frontend at runtime. Keep test-only
diagnostics in the test branch and keep real application features in the local
branch or in shared components used by both modes.

## Neon PostgreSQL

| Variable | Purpose |
| --- | --- |
| `DATABASE_HOST` | Neon hostname only. Do not include credentials. |
| `DATABASE_USERNAME` | Neon database username. |
| `DATABASE_PASSWORD` | Neon database password. |

Compose builds the JDBC URL from `DATABASE_HOST` and passes it to Spring
services. Keeping the username and password separate avoids malformed JDBC
URLs and makes secret rotation easier.

## Neo4j

| Variable | Purpose |
| --- | --- |
| `NEO4J_URI` | Neo4j Bolt URI, for example an Aura `neo4j+s://...` URI. |
| `NEO4J_USERNAME` | Neo4j username. |
| `NEO4J_PASSWORD` | Neo4j password. |
| `NEO4J_DATABASE` | Neo4j database name, normally `neo4j` or the database supplied by the provider. |

The `neo4j-init` Compose job uses these values to apply
`infra/neo4j/init.cypher`.

## Authentication and payments

| Variable | Purpose |
| --- | --- |
| `JWT_SECRET` | Long random signing secret for authentication tokens. |
| `VNPAY_TMN_CODE` | VNPay merchant code. |
| `VNPAY_HASH_SECRET` | VNPay signing secret. |
| `VNPAY_URL` | VNPay payment endpoint. |
| `VNPAY_RETURN_URL` | Browser return URL after payment. |
| `VNPAY_IPN_URL` | Server-to-server payment notification URL. |

Leave VNPay variables empty until payment integration is implemented, but
provide a strong `JWT_SECRET` before enabling authentication.

## Security rules

- Do not commit `.env`, `.env.local`, database URLs containing passwords,
  private keys, tokens, or exported credential files.
- Do not place real values in README, source code, tests, Dockerfiles, or
  Compose defaults.
- Rotate credentials immediately if they are accidentally exposed.
- Review `git diff --cached` before committing.
