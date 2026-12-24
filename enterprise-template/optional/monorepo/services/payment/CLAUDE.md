# payment

Run Maven from this directory, not the repo root: `../../mvnw test` tests this service only.

- Every call to the payment provider needs an idempotency key. See `ProviderClient`.
- Never retry a capture after a timeout. Ask the provider for its status first.
- Tests use the provider's sandbox stub in `src/test/resources/stubs`. Never call the real provider.
