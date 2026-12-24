#!/bin/bash
# Tests for the hooks. Run after changing one: .claude/hooks/test-hooks.sh
hooks=$(cd "$(dirname "$0")" && pwd)
repo=$(mktemp -d)
trap 'rm -rf "$repo"' EXIT
fails=0

check() { # name, expected exit code, actual exit code
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1 (expected $2, got $3)"; fails=1; fi
}
migration() { printf '{"tool_input":{"file_path":"%s"}}' "$1" | "$hooks/protect-migrations.sh" 2>/dev/null; echo $?; }
stop() { printf '{"cwd":"%s"}' "$repo" | "$hooks/verify-build.sh" 2>/dev/null; echo $?; }

cd "$repo" && git init -q
mkdir -p src/main/resources/db/migration
db=$repo/src/main/resources/db/migration
echo "select 1;" > "$db/V1__init.sql"
printf '#!/bin/sh\nexit 1\n' > mvnw && chmod +x mvnw   # a build that always fails
git add . && git -c user.name=t -c user.email=t@example.com commit -qm init

check "blocks edit of a merged migration"      2 "$(migration "$db/V1__init.sql")"
check "allows a new migration"                 0 "$(migration "$db/V2__next.sql")"
check "ignores other files"                    0 "$(migration "$repo/README.md")"
check "blocks when the input is unreadable"    2 "$(echo broken | "$hooks/protect-migrations.sh" 2>/dev/null; echo $?)"
check "lets Claude stop when no Java changed"  0 "$(stop)"
echo "class A {" > A.java
check "blocks stop when the build is broken"   2 "$(stop)"
printf '#!/bin/sh\nexit 0\n' > mvnw
check "lets Claude stop when the build passes" 0 "$(stop)"
exit $fails
