#!/bin/bash
# Stop: if Java code or the POM changed, it must compile before Claude may finish.
# Only compiles, to stay fast. The full test suite belongs in CI.
cwd=$(jq -er '.cwd') || { echo "verify-build: could not read the hook input (is jq installed?)" >&2; exit 1; }
root=$(git -C "$cwd" rev-parse --show-toplevel 2>/dev/null) || exit 0
cd "$root" || exit 1

git status --porcelain --untracked-files=all | grep -qE '(\.java|pom\.xml)"?$' || exit 0

if ! output=$(./mvnw -q test-compile 2>&1); then
  echo "The build is broken. Fix it before you finish:" >&2
  echo "$output" | grep -E 'ERROR|error:' | head -30 >&2
  exit 2
fi
