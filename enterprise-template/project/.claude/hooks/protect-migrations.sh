#!/bin/bash
# PreToolUse (Edit|Write): a migration that is already on main has run in real databases, so it must not change.
# New migrations are allowed. Exit 2 blocks the call and sends stderr to Claude.
BASE=origin/main

file=$(jq -er '.tool_input.file_path') || { echo "protect-migrations: could not read the hook input (is jq installed?)" >&2; exit 2; }

case "$file" in
  */db/migration/*) ;;
  *) exit 0 ;;
esac

dir=$(dirname "$file")
[ -d "$dir" ] || exit 0
git -C "$dir" rev-parse -q --verify "$BASE" >/dev/null 2>&1 || BASE=HEAD

if git -C "$dir" cat-file -e "$BASE:./$(basename "$file")" 2>/dev/null; then
  echo "Blocked: $(basename "$file") is already on $BASE. Add a new migration instead." >&2
  exit 2
fi
