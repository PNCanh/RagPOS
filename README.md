# RagPOS

RagPOS is an iPOS application with a Next.js frontend, Spring Boot backend
services, Neon PostgreSQL, and a Neo4j-based RAG service.

## Project services and ports

| Component | Container port | Host URL |
| --- | ---: | --- |
| Frontend | 3000 | http://localhost:3000 |
| API Gateway | 8080 | http://localhost:8080 |
| Authentication service | 8081 | http://localhost:8081 |
| Inventory service | 8082 | http://localhost:8082 |
| Order service | 8083 | http://localhost:8083 |
| RAG service | 8084 | http://localhost:8084 |
| Report service | 8085 | http://localhost:8085 |
| Neo4j Browser | 7474 | http://localhost:7474 |
| Neo4j Bolt | 7687 | bolt://localhost:7687 |

Neon PostgreSQL is external and is not started by Compose. Its credentials are
loaded from the local `.env` file. Never commit `.env` or paste its values into
README files, issues, or pull requests.

## Repository layout

```text
RagPOS/
|-- web/                         Next.js frontend and frontend Dockerfile
|-- services/
|   |-- api-gateway/             Gateway and route configuration
|   |-- authentication-service/  Authentication backend
|   |-- inventory-service/      Inventory backend and Flyway migration
|   |-- order-service/           Order backend
|   |-- rag-service/             Neo4j/RAG backend
|   |-- report-service/          Reporting backend
|   `-- Dockerfile               Shared backend image build
|-- infra/neo4j/init.cypher      Neo4j constraints, indexes, and seed data
|-- compose.yaml                 Local container orchestration
|-- Dockerfile                   Full project build
`-- docs/                        Environment and coding conventions
```

## Configure local environment

Create or update the ignored root `.env` file. Required values include:

```env
DATABASE_HOST=<neon-host>
DATABASE_USERNAME=<neon-username>
DATABASE_PASSWORD=<neon-password>
JWT_SECRET=<long-random-secret>
NEO4J_URI=<neo4j-uri>
NEO4J_USERNAME=<neo4j-username>
NEO4J_PASSWORD=<neo4j-password>
NEO4J_DATABASE=<neo4j-database>
```

See [docs/environment.md](docs/environment.md) for the purpose of each
variable. The root `.gitignore` prevents local credentials from being tracked.

## Frontend environment modes

The web UI follows the root `APP_ENV` value:

| `APP_ENV` | Web behavior |
| --- | --- |
| `test` | Shows readiness status for all six application services. |
| `local` | Shows the real RagPOS application UI and business features. |

Set the mode in the ignored root `.env` before starting Compose:

```env
APP_ENV=test
```

After changing `APP_ENV`, recreate the web container so Compose passes the new
value to Next.js. `docker compose restart web` only restarts the existing
container and does not reload `.env`:

```powershell
docker compose up -d --force-recreate web
```

Use `test` when checking Docker, service startup, readiness, or connectivity.
Use `local` for normal FE development and real application workflows:

```env
APP_ENV=local
```

The test dashboard runs server-side requests to each internal service URL and
must not be copied into business pages. New frontend code should be added to
the local application branch or to reusable components. Keep diagnostics,
readiness checks, and test labels isolated from real business UI.

## Frontend development without Docker

Yes, `npm run dev` can still be used for frontend-only development. It starts
Next.js on the host with hot reload and does not build or start backend
containers. Start the backend stack separately first, then run from the
repository root:

```powershell
cd web
npm.cmd install
$env:APP_ENV="local"
$env:NEXT_PUBLIC_API_BASE_URL="http://localhost:8080"
npm.cmd run dev
```

Open <http://localhost:3000>. Use `npm.cmd` on Windows if PowerShell blocks
the `npm` command. To show the service-status dashboard with `npm run dev`,
set `APP_ENV=test` in the same PowerShell session:

```powershell
$env:APP_ENV="test"
npm.cmd run dev
```

Alternatively, store `APP_ENV=test` and the URLs in the ignored
`web/.env.local` file. The root `.env` is read by Docker Compose, but Next.js
started directly from `web/` does not automatically read the parent
directory's `.env` file. The browser-facing API URL must point to the gateway:

```env
NEXT_PUBLIC_API_BASE_URL=http://localhost:8080
```

When changing `web/.env.local`, stop and rerun `npm.cmd run dev`; Next.js reads
environment files when the development server starts.

When running Next.js outside Compose, the service readiness dashboard also
uses `localhost` defaults. Set `API_GATEWAY_URL`,
`AUTHENTICATION_SERVICE_URL`, `INVENTORY_SERVICE_URL`,
`ORDER_SERVICE_URL`, `RAG_SERVICE_URL`, and `REPORT_SERVICE_URL` to the
corresponding `http://localhost:<port>` values in `web/.env.local` if those
defaults are changed.

Use `npm.cmd run build` to verify a production frontend build. The home page is
configured for runtime rendering so Docker can apply `APP_ENV` when the
container starts. Use Docker when you need to test the production image,
Compose dependencies, health checks, or the complete application stack.

## Build with Docker

Make sure Docker Desktop is running, then run these commands from the
repository root.

### Validate Compose

```powershell
docker compose config --quiet
```

### Build the full runnable stack

This is the simplest command. It builds the frontend and every backend image
defined by Compose:

```powershell
docker compose build
```

### Build and start the complete environment

```powershell
docker compose up --build -d
```

Check status and logs:

```powershell
docker compose ps
docker compose logs -f web
```

### Stop, remove containers, and remove images

Stop the running containers but keep them available for the next start:

```powershell
docker compose stop
```

Stop and remove the Compose containers and network:

```powershell
docker compose down --remove-orphans
```

Remove containers, network, and local Compose volumes for a clean reset:

```powershell
docker compose down -v --remove-orphans
```

Remove project images after stopping the stack:

```powershell
docker compose down --rmi local --remove-orphans
```

Remove all project containers and images, including images built with custom
tags such as `ragpos-full` or `ragpos-web`:

```powershell
docker compose down --rmi local --remove-orphans
docker image rm ragpos-full ragpos-web ragpos-inventory-service
```

If an image is still referenced by another container, remove that container
first with `docker compose down` or inspect it with:

```powershell
docker ps -a
```

The image-removal command may report an error when a tag does not exist; this
does not affect the Compose cleanup.

### Build the complete distribution image

The root Dockerfile builds the frontend and all backend JARs into one
distribution image:

```powershell
docker build -t ragpos-full .
```

### Build only the frontend

The frontend Dockerfile must use `web` as its build context:

```powershell
docker build -f web/Dockerfile -t ragpos-web web
```

### Build one backend service

Use the service directory and its own Dockerfile:

```powershell
docker build -t ragpos-inventory-service services/inventory-service
```

Or use the shared backend Dockerfile from the repository root:

```powershell
docker build `
  -f services/Dockerfile `
  --build-arg SERVICE_NAME=inventory-service `
  -t ragpos-inventory-service .
```

Replace `inventory-service` with `api-gateway`, `authentication-service`,
`order-service`, `rag-service`, or `report-service` as needed.

### Build all backend services with one command

```powershell
docker compose build api-gateway authentication-service inventory-service order-service rag-service report-service
```

The Dockerfiles and Compose configuration use the same service names, so this
command rebuilds every backend image without rebuilding the frontend.

### Recommended daily commands

```powershell
# Build and start everything
docker compose up --build -d

# Rebuild only the frontend
docker compose build web

# Rebuild only the backend
docker compose build api-gateway authentication-service inventory-service order-service rag-service report-service

# See health and startup failures
docker compose ps
docker compose logs --tail=100 web rag-service
```

## Database initialization

The inventory service uses Flyway. Its initial PostgreSQL migration is:

```text
services/inventory-service/src/main/resources/db/migration/V1__initial_schema.sql
```

Neo4j initialization is performed by the `neo4j-init` Compose job using:

```text
infra/neo4j/init.cypher
```

That script creates graph constraints, indexes, and starter product/category
data.

## Health and status checks

Each application exposes:

```text
/actuator/health/readiness
```

The first business status endpoint is available through the API Gateway:

```http
GET http://localhost:8080/api/inventory/status
```

The frontend displays this inventory status at
<http://localhost:3000>.

When `APP_ENV=test`, the same URL displays all service readiness results
instead of the local application surface.

## Clean-environment check

To remove Compose containers and local volumes before a fresh startup, run:

```powershell
docker compose down -v --remove-orphans
docker compose config --quiet
docker compose up --build
```

`down -v` deletes local Compose volumes. The current application uses external
Neon PostgreSQL and external Neo4j credentials, so verify the `.env` values
before starting.

## Coding conventions

Read [docs/conventions-and-architecture.md](docs/conventions-and-architecture.md)
before adding frontend or backend code.
