---
name: fix-bug
description: Team process for fixing a reported bug, from reproduction to pull request. Use when given a bug report, a ticket like ORD-123, or a stack trace.
argument-hint: "[ticket or description]"
---
Bug: $ARGUMENTS

1. Write a test that fails because of this bug, and run it to see it fail. If you cannot reproduce it, stop and say what is missing.
2. State the root cause in one or two sentences, pointing to the file and line.
3. Make the smallest fix. Do not refactor nearby code.
4. Run the new test, then `./mvnw test`.
5. Search for the same mistake elsewhere. List what you find; do not fix it in this change.

Report: root cause, fix, test output, and the similar places.
