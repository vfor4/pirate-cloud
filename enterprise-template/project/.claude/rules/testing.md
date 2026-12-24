---
paths:
  - "src/test/**/*.java"
---
- Integration tests extend `AbstractIntegrationTest`, which starts PostgreSQL in Testcontainers. Do not use H2.
- Use the injected `Clock` for time. No `Thread.sleep`.
- Never delete, disable or weaken a failing test to get a green build. Explain why it fails instead.
