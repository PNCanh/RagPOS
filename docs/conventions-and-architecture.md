# Naming conventions and service architecture

These conventions apply to new frontend, backend, and shared infrastructure
code.

## Naming conventions

Use names that describe the domain clearly. Prefer a specific noun over an
abbreviation, except for established technical terms.

| Element | Convention | Example |
| --- | --- | --- |
| Variables and properties | noun in camelCase | `inventoryItem`, `orderTotal` |
| Classes, interfaces, and records | noun in PascalCase | `InventoryItem`, `OrderSummary` |
| Constants | noun in `SNAKE_CASE` | `MAX_RETRY_COUNT` |
| Functions and methods | verb in camelCase | `findInventoryItem`, `calculateTotal` |
| Boolean values | verb/adjective in camelCase | `isAvailable`, `hasPermission` |
| Packages | lowercase nouns | `com.ragpos.inventory` |
| REST paths | lowercase plural nouns | `/api/inventory/items` |
| Environment variables | uppercase `SNAKE_CASE` | `DATABASE_PASSWORD` |

Functions should start with a verb that communicates the action:
`createOrder`, `findProduct`, `validatePayment`, and `deleteItem`.

## Clean architecture for each service

Each Spring service should keep business rules independent from frameworks and
infrastructure. A recommended package layout is:

```text
com.ragpos.<service>/
|-- domain/
|   |-- model/          Entities and value objects
|   `-- service/        Business rules and use cases
|-- application/
|   |-- command/        Input models for use cases
|   |-- query/          Read models and query use cases
|   `-- port/
|       |-- in/         Use-case interfaces called by adapters
|       `-- out/        Repository and external-service interfaces
|-- adapter/
|   |-- in/web/         REST controllers and request/response DTOs
|   `-- out/
|       |-- persistence/ JPA/Neo4j adapters and entities
|       `-- client/      External API clients
`-- configuration/      Spring configuration and bean wiring
```

### Dependency direction

1. `adapter` depends on `application` ports.
2. `application` depends on domain models and defines ports.
3. `domain` does not depend on Spring, JPA, HTTP, Neo4j, or other adapters.
4. Controllers translate HTTP requests into application commands and do not
   contain business rules.
5. Persistence adapters translate database records into domain objects.
6. External clients are called through application output ports.

### Frontend structure

Keep frontend code separated by responsibility:

```text
web/
|-- app/                 Routes and page composition
|-- components/          Reusable presentation components
|-- features/            Feature-specific UI and API calls
|-- lib/                 Shared clients and utilities
`-- types/               Shared TypeScript types
```

Pages should compose features rather than contain large request, validation,
and business-rule implementations. Keep API calls in feature clients or
shared helpers, and type both successful and error responses.

### API practices

- Return stable response shapes and meaningful HTTP status codes.
- Validate request input at the adapter boundary.
- Keep authentication and authorization checks explicit.
- Do not log passwords, tokens, connection strings, or payment secrets.
- Add tests for use cases and integration tests for adapters.
