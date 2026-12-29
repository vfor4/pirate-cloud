# Mini coding agent

A small coding agent, built to learn how an agent harness works. The engine is plain Java 21 with a hand-written agent loop. It runs in VS Code or in the terminal.

**Status: Phase 7, all planned phases are written.** Nothing has run with the real Claude API yet, see [what to review](docs/review-later.md).

The agent can read, search and change files and run commands. It asks before edits and commands. The Inspector shows every step. Long conversations are summarized, and old sessions can be resumed. Hooks, skills, subagents and MCP servers extend it. In the background, agents can work alone on a copy of the project.

## Build and test

```
gradlew build
```

This compiles everything and runs all tests. They use a fake API on your own computer, so they are free. You need Java 21 and Node.js 22 or newer. Tests for commands need bash (on Windows: Git Bash) and are skipped without it. **Tests for background tasks need Docker** and the image `maven:3-eclipse-temurin-21`. They are skipped without them too, so look for `SKIPPED` in the output.

`gradlew :extension:vscodeTest` tests the extension in a real VS Code. Also free. It opens a window for a moment.

## Run in VS Code

1. `gradlew build`, then open the folder `extension` in VS Code and press **F5**. A second window opens.
2. Open a project there and click the speech bubble on the left. The first message asks for your Anthropic API key and keeps it in VS Code's secret storage.

- Edits open in the diff editor before they happen. Commands are shown in the chat.
- The magnifying glass above the chat opens the **Inspector**: the exact requests and answers, tokens, cost, and why a tool was allowed.
- The commands below also work in the chat panel. "Set API Key" and "Restart Engine" are in the command palette.
- The settings are under "Coding Agent". The engine's log is in the output channel of the same name.

## Run in the terminal

```
gradlew installDist
set ANTHROPIC_API_KEY=...                                                        (PowerShell: $env:ANTHROPIC_API_KEY = "...")

engine\build\install\agent\bin\agent --workspace C:\path\to\project              chat
engine\build\install\agent\bin\agent --workspace C:\path\to\project -p "task"    one task, then exit
```

- In the chat, press **Enter on an empty line** to stop the agent. `/exit` quits.
- `--resume <id>` goes on with an old session. `/resume` lists them.
- With `-p`, only the answer goes to stdout. The exit code is 0 for a finished answer, 1 if the agent stopped early and 2 for wrong options.
- Each model call prints its tokens and cost. One turn stops after 50 steps or about $2. The cost is checked between model calls, so the last call can go over the limit.

## Try it without an API key

A fake provider on your computer plays the model, for free. It can ask for tools, fail, break the connection or send a wrong signature. See [Fake provider](docs/fake-provider.md) for all cases.

## Commands

| Command | What it does |
|---|---|
| `/rewind` | Go back to before a request: conversation and files. Changes made by commands stay |
| `/clear` | Start a new conversation. The files stay |
| `/resume` | Go on with an old session of this project |
| `/compact` | Replace the conversation by a summary now |
| `/context` | Show what fills the context |
| `/cost` | Show tokens, cache hits and cost of the session |
| `/mode` | Change what needs your approval |
| `/background <task>` | Let an agent do it alone, see below |

## Tell the agent about your project

Put an `AGENT.md` in the root of the project: how to build and test, conventions, things to avoid. The agent gets it with your first request, and again when it changes. It cannot change permissions.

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

## Background tasks

```
/background Fix the failing test in PriceTest
```

An agent works alone on a copy of your last commit. Its commands run in a Docker container without network. When it is done, you get a branch and a report. It never merges or pushes.

This needs Docker. If it is not running, the task waits. In VS Code, the Tasks view shows everything. In the terminal, `agent --run-tasks` does the work. Limits, test commands and schedules are explained in [Background agents](docs/background-agents.md). **Read its section on what this does not protect against.**

## Extend it

| What | Where |
|---|---|
| **Skills:** instructions the agent loads when they fit | `.agent/skills/<name>/SKILL.md` in the project, or `~/.coding-agent/skills/<name>/SKILL.md` |
| **Hooks:** your scripts that can stop a tool call or send the agent back to work | `~/.coding-agent/settings.json` |
| **MCP servers:** programs that bring more tools | `~/.coding-agent/settings.json` |

Working examples are in [samples/extensions](samples/extensions), and [Phase 6](docs/phase-6.md) explains them. Hooks and MCP servers are programs that run with your rights, so they are never read from a project.

The agent can also start helpers that search the project on a cheaper model. They can only read. Their cost counts towards the limit of the turn.

## Settings

The defaults are in [default-config.json](engine/src/main/resources/default-config.json). Put only the values you want to change into your own file and pass it with `--config`. A model needs a price there, otherwise the cost limit could not work.

Searching uses ripgrep if it is in `PATH` or if `AGENT_RG` holds its full path. Without it, the agent uses git and Java, which is a little slower.

## What leaves your computer, and what stays

- The code the agent reads is sent to the Claude API.
- **Traces** in `~/.coding-agent/traces/` hold your prompts and code. They never contain the API key. Do not share or commit them.
- **Transcripts** and copies of changed files are in `~/.coding-agent/sessions/`, so that `/resume` and `/rewind` work. Nothing deletes them automatically.
- The file tools cannot reach files outside the workspace, or files that usually hold secrets, such as `.env` and private keys. This works by file name. **A password inside a normal file, such as `application.yml`, is not protected.**

## Live test

These two tests call the real API. They should cost a few cents, but that has not been measured yet:

```
gradlew :engine:liveTest
```

## Evals

Ten small tasks, judged by tests the agent cannot see, to measure which parts of the harness help. `gradlew :evals:run` shows what a run would cost and starts nothing. See [Phase 5](docs/phase-5.md).

## More

- **[How the agent works, as an animation](docs/animation/index.html)** (the loop, the permission check, why the conversation only grows, and the summary): download or clone, then open the file in a browser. Best start if you want to understand the code
- **[How the classes work together](docs/animation/classes.html)**: one request, class by class, with the real lines of code, and what happens when something goes wrong. Open it in a browser too
- [CLAUDE.md](CLAUDE.md): rules for working on this project with Claude Code
- [Plan](docs/plan.md) and [protocol](docs/protocol.md)
- [Phase 1: the core loop](docs/phase-1.md)
- [Phase 2: acting safely](docs/phase-2.md)
- [Phase 3: VS Code](docs/phase-3.md)
- [Phase 4: context engineering](docs/phase-4.md)
- [Phase 5: evals](docs/phase-5.md)
- [Phase 6: hooks, skills, subagents and MCP](docs/phase-6.md)
- [Phase 7: background agents](docs/background-agents.md)
- [Decisions for you to review](docs/review-later.md)
