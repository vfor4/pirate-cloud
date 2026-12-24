# mini-harness

A small AI agent harness for learning. It calls the Claude API directly, with no agent framework, so every part is visible.

## Run

Needs Java 21 and an API key from https://platform.claude.com.

```sh
read -rs ANTHROPIC_API_KEY && export ANTHROPIC_API_KEY   # paste the key; it is not shown or saved in history
./harness chat
```

Try: `The test in test.sh fails. Fix the bug.` The agent asks before it writes a file or runs a command.

| Command | What it shows |
|---|---|
| `./harness chat [workspace]` | The agent loop. The default workspace is `playground/` |
| `./harness workflow <name> "<input>"` | One workflow: `chain`, `route`, `parallel`, `vote`, `orchestrate` or `evaluate` |
| `./harness long "<goal>" [workspace]` | A big task, one feature per session |
| `./harness eval` | Three small tasks with pass/fail and token counts |
| `../mvnw test` | Offline tests against a fake API: no key, no cost |

## Read the code in this order

| File | Idea |
|---|---|
| `Llm.java` | One stateless model call, prompt caching, token counting |
| `Agent.java` | **The loop**: model asks, harness runs the tool, result goes back. Also step limit and compaction |
| `Tools.java` | Tools, approval, workspace limits, stale-file check, output truncation |
| `Prompt.java` | System prompt, skills (loaded only when needed), memory across sessions |
| `Main.java` | Wires it together, including subagents with a fresh context |
| `Workflows.java` | The five workflow patterns, where your code picks the steps instead of the model |
| `LongRunning.java` | An initializer session, then one fresh session per feature, with state kept in files |
| `Eval.java` | Measures whether a change to the harness helped |

## Experiments

1. `HARNESS_COMPACT_AT=3000 ./harness chat` makes compaction happen early. What does the agent forget?
2. Change a tool description or the system prompt, then compare `./harness eval` before and after.
3. Compare `cache-read` with `input` in the token line as a chat gets longer.
4. `HARNESS_MODEL=claude-haiku-5-5 ./harness eval` uses a much cheaper model. The default is `claude-opus-5-6`.
5. Add your own tool: one `t.add(...)` call in `Tools.full`.

## Limits

- `run_command` is **not sandboxed**. File tools stay inside the workspace, but an approved command can do anything your user can. Read it before you type `y`.
- Left out to keep it small: streaming output, parallel tool calls, MCP, git commits between long-running sessions.

## Sources

- [Harnessing Claude's intelligence](https://claude.com/resources/articles/harnessing-claudes-intelligence)
- [Building effective agents](https://www.anthropic.com/engineering/building-effective-agents)
- [Effective harnesses for long-running agents](https://www.anthropic.com/engineering/effective-harnesses-for-long-running-agents)
- [Effective context engineering for AI agents](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents)
