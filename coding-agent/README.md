# Mini coding agent

A small coding agent, built to learn how an agent harness works. The engine is plain Java 21 with a hand-written agent loop. A VS Code extension follows in Phase 3.

**Status: Phase 1.** The agent can answer questions about a project. It can read files but not change them, and it cannot run commands.

## Build and test

```
gradlew build
```

This compiles everything and runs all tests. They use a fake API on your own computer, so they are free. You need Java 21.

## Run

```
gradlew installDist
set ANTHROPIC_API_KEY=...                                                        (PowerShell: $env:ANTHROPIC_API_KEY = "...")

engine\build\install\agent\bin\agent --workspace C:\path\to\project              chat
engine\build\install\agent\bin\agent --workspace C:\path\to\project -p "task"    one task, then exit
```

- In the chat, press **Enter on an empty line** to stop the agent. `/exit` quits.
- With `-p`, only the answer goes to stdout. The exit code is 0 for a finished answer, 1 if the agent stopped early and 2 for wrong options.
- Each model call prints its tokens and cost. One turn stops after 50 steps or about $2. The cost is checked between model calls, so the last call can go over the limit.

## Settings

The defaults are in [default-config.json](engine/src/main/resources/default-config.json). Put only the values you want to change into your own file and pass it with `--config`. A model needs a price there, otherwise the cost limit could not work.

Searching uses ripgrep if it is in `PATH` or if `AGENT_RG` holds its full path. Without it, the agent uses git and Java, which is a little slower.

## What leaves your computer, and what stays

- The code the agent reads is sent to the Claude API.
- **Traces** in `~/.coding-agent/traces/` hold your prompts and code. They never contain the API key. Do not share or commit them.
- The agent cannot read files outside the workspace, or files that usually hold secrets, such as `.env` and private keys. This works by file name. **A password inside a normal file, such as `application.yml`, is not protected.**

## Live test

This one calls the real API. I expect a few cents, but it has not been measured yet:

```
gradlew :engine:liveTest
```

## More

- [Plan](docs/plan.md) and [protocol draft](docs/protocol.md)
- [Phase 1: the core loop](docs/phase-1.md)
