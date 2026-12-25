# Mini coding agent

A small coding agent, built to learn how an agent harness works. The engine is plain Java 21 with a hand-written agent loop. A VS Code extension follows in Phase 3.

**Status: Phase 2.** The agent can read, search and change files and run commands. It asks before edits and commands.

## Build and test

```
gradlew build
```

This compiles everything and runs all tests. They use a fake API on your own computer, so they are free. You need Java 21. Tests for commands need bash (on Windows: Git Bash) and are skipped without it.

## Run

```
gradlew installDist
set ANTHROPIC_API_KEY=...                                                        (PowerShell: $env:ANTHROPIC_API_KEY = "...")

engine\build\install\agent\bin\agent --workspace C:\path\to\project              chat
engine\build\install\agent\bin\agent --workspace C:\path\to\project -p "task"    one task, then exit
```

- In the chat, press **Enter on an empty line** to stop the agent. `/mode` changes what needs approval, `/rewind` goes back to before a request, `/exit` quits.
- With `-p`, only the answer goes to stdout. The exit code is 0 for a finished answer, 1 if the agent stopped early and 2 for wrong options.
- Each model call prints its tokens and cost. One turn stops after 50 steps or about $2. The cost is checked between model calls, so the last call can go over the limit.

## Permissions

| Mode | Edits | Commands |
|---|---|---|
| `default` | ask | ask |
| `acceptEdits` | allowed | ask |
| `plan` | denied | denied |

Set it with `--mode` or `/mode`. Rules make exceptions. **Deny wins over ask, and ask wins over allow.**

- Answer `a` to a question to always allow exactly this command or file in this project.
- With `-p` nobody can answer, so everything that would ask is denied. Allow what the task needs at the start: `--mode acceptEdits --allow "Bash(gradlew test)"`.
- Your rules are in `~/.coding-agent/projects/<project>/permissions.json`. You can edit the file:

```json
{
  "allow": ["Bash(gradlew test)", "Edit(src/**)"],
  "ask": ["Edit(src/main/resources/**)"],
  "deny": ["Bash(*git push*)", "Edit(docs/**)"]
}
```

`Edit(...)` also covers `Write`. In deny and ask rules for commands, `*` stands for any text. In allow rules the command must match exactly.

**This is not a sandbox.** The rules compare text and stop accidents, not attacks. An approved command can do everything you can do. Read a command before you approve it.

To try it, copy `samples/price` somewhere, start the agent there and ask it to fix the failing test.

## Settings

The defaults are in [default-config.json](engine/src/main/resources/default-config.json). Put only the values you want to change into your own file and pass it with `--config`. A model needs a price there, otherwise the cost limit could not work.

Searching uses ripgrep if it is in `PATH` or if `AGENT_RG` holds its full path. Without it, the agent uses git and Java, which is a little slower.

## What leaves your computer, and what stays

- The code the agent reads is sent to the Claude API.
- **Traces** in `~/.coding-agent/traces/` hold your prompts and code. They never contain the API key. Do not share or commit them.
- **Copies** of changed files are in `~/.coding-agent/sessions/`, so that `/rewind` works. Nothing deletes them automatically.
- The file tools cannot reach files outside the workspace, or files that usually hold secrets, such as `.env` and private keys. This works by file name. **A password inside a normal file, such as `application.yml`, is not protected.**

## Live test

These two tests call the real API. They should cost a few cents, but that has not been measured yet:

```
gradlew :engine:liveTest
```

## More

- [Plan](docs/plan.md) and [protocol draft](docs/protocol.md)
- [Phase 1: the core loop](docs/phase-1.md)
- [Phase 2: acting safely](docs/phase-2.md)
