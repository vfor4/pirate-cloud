---
paths:
  - "src/main/java/**/controller/**/*.java"
  - "api/openapi.yaml"
---
- Change `api/openapi.yaml` first, then the controller. CI fails if they differ.
- Return errors through `ApiExceptionHandler` as RFC 9457 problem details. Do not build error bodies in controllers.
- Every new endpoint needs an authorization check and a test that a caller without the role gets 403.
- Do not break `/v1`: no removed fields, no new required fields.
