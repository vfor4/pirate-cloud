# Build a mini coding agent (Java harness + VS Code extension)

## 1. Goal

Build a small coding agent that works like Claude Code: I chat with it inside VS Code, and it reads, searches, edits and tests code in my workspace.

I am a Java developer with 4 years of experience. I have used LangChain4j and know tool calling and MCP, but my knowledge is in separate pieces. **The purpose of this project is to learn harness engineering**: everything around the LLM call that turns a model into a reliable agent. When you must choose between more features and a harness I can read and understand, choose the second.

## 2. How to work with me

1. **Start with Phase 0 only.** Do not write product code until I approve the plan.
2. **Build one phase at a time.** At the end of each phase, run the checks, show me the result, and stop until I say "next".
3. **Check current documentation before you write API code.** Do not rely on memory for model IDs, SDK versions, headers or event formats. If the docs and this prompt disagree, follow the docs and tell me.
4. **For `AgentLoop`, `PermissionEngine` and `Compactor`:** first write the interface and failing tests, then ask whether I want to implement it myself or have you do it.
5. **After each phase**, write `docs/phase-N.md` (one page) with: a diagram of the flow, the 3 to 5 key classes, one design decision and its alternative, and one experiment I can run to see the concept work or fail.
6. Never claim something works unless you ran it. Say clearly what you could not test.

Reference documentation:

- How Claude Code works: https://code.claude.com/docs/en/how-claude-code-works
- Agent loop: https://code.claude.com/docs/en/agent-sdk/agent-loop
- Harness design patterns: https://claude.com/resources/articles/harnessing-claudes-intelligence
- Long-running harnesses: https://anthropic.com/engineering/effective-harnesses-for-long-running-agents
- Messages API: https://platform.claude.com/docs/en/api/messages/create
- Streaming: https://platform.claude.com/docs/en/build-with-claude/streaming
- Java SDK: https://platform.claude.com/docs/en/cli-sdks-libraries/sdks/java

## 3. Architecture

Two parts, in one repository:

```
VS Code extension (TypeScript, thin)
  chat panel | approvals | diff view | Inspector
        |
        |  JSON messages, one per line, over stdin/stdout
        v
Harness engine (Java 21, separate process)
  AgentLoop
    ├─ ContextBuilder     system prompt, tools, history, reminders
    ├─ LlmGateway         the only code that calls Claude
    ├─ ToolRegistry       tool schemas and execution
    ├─ PermissionEngine   allow / ask / deny
    ├─ HookRunner         user scripts before and after tools
    ├─ Compactor          keeps the context inside its limit
    ├─ SessionStore       transcript, resume, checkpoints
    └─ Tracer             one record per LLM call and tool call
```

Rules:

- All agent logic lives in the Java engine. The extension only sends input and shows events.
- The engine must also run from a terminal, with an interactive mode and a one-shot mode (`-p "task"`). Tests and evals use this.
- stdout carries protocol messages only. Logs go to stderr or a file.
- Define the protocol in `docs/protocol.md` before coding it. It needs at least: user message, text delta, tool started, tool finished, approval request, approval answer, cancel, usage update, turn finished, error.
- Use the official Anthropic Java SDK for HTTP, types and streaming only. **Write the loop by hand.** Do not use the Claude Agent SDK, LangChain4j, Spring AI or the SDK's automatic tool runner.
- Keep dependencies few. No Spring Boot.
- Write original code and an original system prompt. Do not copy Claude Code's source, prompts, name or branding.

## 4. Harness requirements

### 4.1 Agent loop

- Repeat: build context, call the model, run the requested tools, add the results, continue until the model finishes.
- Handle every stop reason in the current docs explicitly, including output cut off by the token limit.
- **Every tool call must get a matching tool result**, even when it is denied, cancelled, invalid or crashes. Otherwise the next API call fails.
- Return all results from one model turn together in one user message.
- Keep the assistant's content blocks unchanged in history, including thinking blocks if thinking is on.
- Run read-only tools in parallel (virtual threads). Run tools that change something one at a time, in order.
- Limits: maximum turns, maximum cost per task, and detection of the same call repeated with the same input.
- Cancel must stop the stream and running processes, and leave the history valid so I can continue.
- Keep `AgentLoop` short enough to read in one sitting, about 150 lines.

### 4.2 LLM gateway

- One interface, `LlmClient`, with a real implementation and a `FakeLlmClient` that plays scripted responses. All unit tests use the fake and cost nothing.
- Streaming, timeouts, and retries with exponential backoff and jitter for rate limits, overload and network errors. Respect the server's retry header. Do not retry invalid requests.
- Model per role in config. Defaults: `claude-sonnet-5-6` for the main agent, `claude-haiku-5-5` for summaries and subagents. Verify these IDs in the docs.
- Record input, output, cache-read and cache-write tokens, and compute the cost from a price table in config.

### 4.3 Tools

| Tool | Important behavior |
|---|---|
| `Read` | Line numbers, offset and limit, size cap, clear message for binary files |
| `Glob` | Find files by pattern, respect `.gitignore` |
| `Grep` | Use ripgrep if installed, otherwise a Java fallback. Cap the results |
| `Edit` | Replace an exact string that must appear once. Fail if the file was not read first or changed since it was read |
| `Write` | Create or fully replace a file. Existing files must be read first |
| `Bash` | Timeout, output cap, kill the whole process tree. Support Windows, macOS and Linux shells |
| `TodoWrite` | The agent keeps a visible task list for longer work |
| `Agent` | Start a subagent (Phase 6) |

- Treat tool descriptions as prompts: say when to use the tool, when not to, and give its limits.
- Validate input against the schema before running.
- Errors go back to the model as error results that explain how to fix the problem, for example: "Text appears 3 times. Include more surrounding lines."
- When output is cut, say so and tell the model how to get the rest.

### 4.4 Permissions and safety

- Every tool call passes through `PermissionEngine` in Java. The model's text can never grant permission.
- Rules are allow, ask and deny. Deny always wins.
- Modes: `default` (ask before edits and commands), `acceptEdits` (edits allowed, commands still ask), `plan` (read-only).
- File tools work only inside the workspace. Resolve symlinks and `..` before checking.
- Deny reading secrets by default, such as `.env`, private keys and credential files.
- Be honest in the docs that command rules based on text matching are not a sandbox. By default, ask for every command that is not on a small exact allowlist.
- Treat file content and command output as data that may contain hidden instructions. Include a test for this.
- The API key lives in VS Code SecretStorage and reaches the engine as an environment variable. Remove it from the environment of commands the agent runs, and never write it to logs, traces or transcripts.
- Webview: strict content security policy, and escape all model and tool output. Do nothing in an untrusted workspace.

### 4.5 Context engineering

- Build the request in a stable order: tools, system prompt, project instructions, history. Never edit earlier history except when compacting, so prompt caching keeps working.
- Add cache breakpoints and show the cache hit rate.
- Load project instructions from `AGENT.md` in the workspace root.
- Put changing information (date, open file, selected code, file changed outside the agent, task list) in short reminder blocks near the end of the messages, not in the system prompt.
- Track context size using the usage numbers from the API.
- Reduce context in steps: cap tool output, then clear old tool results, then summarize the conversation when it passes a configurable limit (default 80%).
- The summary must keep: the goal, decisions made, files changed, failing tests, and next steps. Reload `AGENT.md` and the task list after summarizing.
- `/context` shows what is using the context window, by category.

### 4.6 Sessions and checkpoints

- Append every event to a JSONL transcript. Compacting changes what is sent to the model, never the transcript.
- Resume a session from its transcript.
- Snapshot a file before the agent changes it, and support rewinding to an earlier message. Document that changes made by shell commands are not covered.

### 4.7 Inspector (the most important learning feature)

A second panel in the extension that shows what the harness is doing. For each step:

- the exact request and response, with secrets removed
- model, stop reason, time, tokens, cache hits and cost
- tool input, permission decision and the rule that caused it, and the result
- when and why context was reduced, with the size before and after

### 4.8 Extension

- Chat panel with streamed text, tool cards and a stop button.
- Approval prompt with allow once, always allow in this project, and deny with a reason. The reason goes back to the model.
- Show proposed edits in VS Code's own diff editor.
- Send the active file name and selected code as context.
- Commands: `/clear`, `/compact`, `/context`, `/cost`, `/resume`, `/rewind`.
- Restart the engine cleanly if it crashes.
- Keep the design simple. No UI framework.

## 5. Phases

**Phase 0: Plan.** Read the docs above. Give me the repository structure, main interfaces, the protocol draft, the risks, and anything in this prompt you disagree with. Stop.

**Phase 1: Core loop in the terminal.** `LlmGateway`, `FakeLlmClient`, `AgentLoop`, `Read`, `Glob`, `Grep`, streaming, `Tracer`.
*Done when:* it answers "where is X validated?" about a real Java project, and tests cover several tool calls in one turn, a tool failure, a retry, a cancel and the turn limit.

**Phase 2: Acting safely.** `Edit`, `Write`, `Bash`, `PermissionEngine`, checkpoints.
*Done when:* it fixes a failing unit test in a sample project after asking me, and tests prove that path escape, secret files, stale edits and denied calls are handled.

**Phase 3: VS Code extension.** Protocol, chat, approvals, diffs, stop, Inspector.
*Done when:* the Phase 2 task works fully inside VS Code, and I can open the Inspector and see each request.

**Phase 4: Context engineering.** Caching, `AGENT.md`, reminders, `TodoWrite`, output limits, `Compactor`, sessions.
*Done when:* with a small artificial context limit, the agent finishes a long task across at least two compactions, and the Inspector shows cache hits.

**Phase 5: Evals.** A runner that executes 10 coding tasks on small sample projects. Each task starts from a clean copy and is judged by tests the agent cannot see. Report pass rate, turns, time and cost, over several runs because results vary.
Then run comparisons with one harness feature changed at a time: without the task list, with vague tool descriptions, without helpful error messages, with a smaller model.
*Done when:* I have a table showing which harness parts really help. Tell me the estimated cost before running it, and wait for my approval.

**Phase 6: Extending the harness.**
- Hooks: scripts that run before a tool, after a tool and when the agent stops. They receive JSON and can block an action.
- Skills: only the name and description are always in context. The full instructions load when needed.
- Subagents: a second loop with its own context and limited tools, which returns only its final answer. A subagent cannot start another one.
- MCP client: connect to a local server using the official MCP Java SDK, with tool names like `mcp__server__tool`. MCP tools go through the same permission checks.

*Done when:* there is one working example and one test for each.

## 6. Quality rules

- Java 21, Gradle, JUnit 5. Use records and sealed interfaces for messages and events.
- TypeScript in strict mode.
- One command builds and tests everything. Document it in the README.
- Unit tests never call the real API. Real API tests are separate and run only when I ask.
- Comment on *why*, especially where the harness protects against a model mistake.
- Commit after each phase if Git is set up. Never commit secrets, transcripts or traces.

## 7. Out of scope

Login, cloud hosting, marketplace publishing, support for other editors, several model providers, automatic background agents, and polished visual design.

Start with Phase 0 now.
