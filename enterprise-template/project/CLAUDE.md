# order-service

Spring Boot service that owns orders. Payment and stock belong to other services: call their clients in
`client/`, never their databases.

## Commands
- Run one test class: `./mvnw test -Dtest=OrderServiceTest`
- Run all unit tests: `./mvnw test`
- Full check, same as CI: `./mvnw verify` (integration tests need Docker running)

Run the tests for what you changed, and show the result, before you say you are done.

## Gotchas
- `legacy/` still serves live traffic, but do not copy its patterns into new code.
- `generated/` is built from `api/openapi.yaml`. Change the YAML, not the Java.
- Money is always `BigDecimal` with an explicit rounding mode, never `double`.

## Decisions that are not visible in the code
- Order events are consumed by three other teams. Adding a field is fine; renaming or removing one needs a new version.
- Never log customer names, emails, addresses or full card data. Log the order ID.

## Pull requests
- Title: `ORD-123: what changed`. One topic per PR.
- A person reviews and merges. Never merge a PR yourself.
