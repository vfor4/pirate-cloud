# Phase 0: Plan

Status: approved on 2026-12-25. Checked against the documentation on 2026-12-25. Updated after Phase 2 to match the code.

**The idea in one picture.** The model is a very good colleague who can only write notes. It cannot open a file or run a test. It writes "please read Foo.java", and the harness does it, decides whether it is allowed, and writes back what happened. Everything in this project is about handling those notes reliably.

## 1. Where the docs and the brief disagree

These change the design, so they come first.

### 1.1 Old messages cannot be edited, so "clear old tool results" must work differently

The brief (4.5) wants to reduce context by clearing old tool results. On `claude-sonnet-5-6` that breaks the conversation:

- Thinking is always on and cannot be turned off.
- Each thinking block carries a signature tied to the system prompt, the tool list and every message before it.
- If any of those change and the block is sent again, the API returns a 400 error. For this model that applies to every account.

So history is **append-only**. Three operations are safe: adding at the end, cutting off the end (rewind), and starting again from a summary that replays nothing old.

| Step | Brief | Plan |
|---|---|---|
| 1 | Cap tool output | Same, done before the result first enters history |
| 2 | Clear old tool results | Not built. The API could do it (`clear_tool_uses_20250919`, beta), see below |
| 3 | Summarize at 80% | Same: summary + `AGENT.md` + task list, with no old messages kept after it |

Step 2 is left out because the Sonnet 5.6 migration notes say that clearing instead of summarizing can cost several times as much, and it can only be tried with the real API.

The same rule has other effects:

- **Reminders stay in history.** We never remove an old one, and add a new one only when the value changed.
- **Plan mode does not remove tools.** The tool list stays the same and `PermissionEngine` denies the calls.
- **If `AGENT.md` changes mid-session,** the new version is appended.

### 1.2 80% of the context window is too late

Sonnet 5.6 has a 1M token window, so 80% is 800,000 tokens. You would rarely see a compaction, and every turn near that size costs about $0.08 just to re-read the cache.

Plan: a setting `contextBudgetTokens`, default 200,000, with compaction at 80% of it. Phase 4 lowers it to force compactions.

### 1.3 Use the main model for summaries, not Haiku

The prompt cache belongs to one model. Sonnet can reread its own conversation from cache at $0.10 per million tokens. Haiku has to read everything as new, and its price is five times higher for prompts over 100K tokens. It also cannot read Sonnet 5.6's thinking blocks, so it would summarize without that reasoning.

Estimated cost of one summary with 5K output tokens:

| Conversation size | Sonnet 5.6, warm cache | Haiku 5.5 |
|---|---|---|
| 80K | $0.058 | $0.011 |
| 160K | $0.066 | $0.093 |
| 800K | $0.13 | $0.41 |

At our 160K trigger, Sonnet is cheaper and keeps the reasoning. Haiku stays the default for subagents, which start with an empty context. Both roles are in config.

### 1.4 Retries: turn the SDK's own off

The Java SDK already retries twice, silently. With our retries on top, failures would multiply and the Inspector would not show them. Plan: `maxRetries(0)` in the SDK and our own `RetryPolicy`, so each attempt is visible.

The SDK never retries an error that arrives after streaming has started. We do, but text may already be on screen, so the protocol has a `stream_reset` event that tells the UI to discard it.

### 1.5 "Exact request" and "secrets removed" conflict

Resuming a session needs the exact history. If we hid a secret only in the transcript, the resumed history would differ and the API would reject it. So redaction happens **once, when a tool result is created**, before it enters history. The model, the transcript and the Inspector then all hold the same text.

Redaction matches the API key itself and common key formats. It cannot catch every secret.

### 1.6 Smaller points

| Topic | Brief | Plan |
|---|---|---|
| Prompt caching | Phase 4 | On from Phase 1. It is a few lines, and testing without it costs more. Phase 4 measures and explains it |
| Transcript | Phase 4 | Phase 4, as in the brief. The first plan started it in Phase 2, but checkpoints only need the number of the request |
| Read-only tools in parallel | All of them | In groups that keep the order. For `Read, Edit, Read`, the last `Read` must see the edit |
| 150-line `AgentLoop` | One class | Possible only if `ToolExecutor` (running and pairing calls) and `LoopGuard` (limits) are separate |
| `-p` mode | Not specified | Nobody is there to approve, so "ask" becomes "deny", unless a rule given at startup allows it |
| Phase 5 result | "Which parts really help" | See the risk about small samples. "No measurable difference" is a valid result |

## 2. Verified facts

| Item | Value | Source |
|---|---|---|
| Main model | `claude-sonnet-5-6`, 1M context, 128K max output | Models page |
| Small model | `claude-haiku-5-5`, 1M context, 128K max output | Models page |
| Effort | Defaults to `medium` on both. We set it explicitly | Models page |
| Java SDK | `com.anthropic:anthropic-java:3.27.0` | Maven Central, Java SDK page |
| Java MCP SDK (Phase 6) | `io.modelcontextprotocol.sdk:mcp-core:2.2.1` | Maven Central |
| Gradle / JUnit 5 | 9.9.4 / 5.14.5 | Gradle and Maven Central |

Prices in USD per million tokens:

| Model | Input | Cache write (5 min) | Cache read | Output |
|---|---|---|---|---|
| Sonnet 5.6 | 2.00 | 2.50 | 0.10 | 10.00 |
| Haiku 5.5, prompt up to 100K | 0.10 | 0.125 | 0.01 | 0.50 |
| Haiku 5.5, prompt over 100K | 0.50 | 0.625 | 0.05 | 2.50 |

The price table in config therefore needs a price tier by prompt size, not one price per model.

### Stop reasons

SDK 3.27.0 has eight. The loop handles each one, plus unknown future values.

| Stop reason | What the loop does |
|---|---|
| `end_turn`, `stop_sequence` | Finish the turn |
| `tool_use` | Run the tools, append all results, continue |
| `max_tokens` | Run no tools, because a cut-off call can look like an empty `{}`. Answer every call with an error result, ask the model to continue in smaller steps, at most 2 times |
| `model_context_window_exceeded` | Compact, then continue once |
| `pause_turn` | Send again unchanged. Only server tools cause it and we use none, but it is one line |
| `refusal` | Stop and show the category. Never run tools from that response |
| `schema_enforcement_failed` | Discard the response and stop with an error. Not expected, because we do not use strict schemas |
| Unknown | Stop with a clear error. Never guess |

## 3. Repository structure

`mini-harness/` in this repository already covers part of this in about 700 lines (loop, tools, simple compaction). It stays unchanged, as something to compare with. The new project gets its own folder.

```
coding-agent/
  README.md
  settings.gradle.kts  gradlew  gradlew.bat
  docs/
    plan.md  protocol.md  phase-1.md ...
  engine/                          Java 21
    build.gradle.kts
    src/main/java/agent/
      Main.java                    chooses terminal, -p or protocol mode
      loop/        AgentLoop  ToolExecutor  LoopGuard  CancelToken
      llm/         LlmClient  AnthropicLlmClient  RetryPolicy  Usage  PriceTable
      message/     Msg  Block  History
      context/     ContextBuilder  SystemPrompt  ProjectInstructions  Reminders  Compactor  ContextReport
      config/      Config
      tools/       Tool  ToolRegistry  SchemaValidator  ReadTool  GlobTool  GrepTool  EditTool ...  Shell  Container
      permission/  PermissionEngine  PermissionGate  Rule  RuleStore  Mode  Approver  Workspace  SecretFiles
      session/     AgentSession  Transcript  SessionEvent  Checkpoints  SessionStore
      trace/       Tracer  Redactor
      ui/          AgentEvent  TerminalUi  TerminalChat
      protocol/    ProtocolServer  TaskServer
      hooks/       Hooks
      skills/      Skills  SkillTool
      subagent/    AgentTool
      mcp/         McpConnections  McpTool
      background/  TaskManager  TaskRunner  TaskStore  Schedules  Git  Budget  Ledger  ProgressWatch  Report
    src/test/java/                 uses FakeLlmClient, never the network
    src/liveTest/java/             real API, runs only when asked
  extension/                       TypeScript, strict, no UI framework, no bundler
    src/      extension.ts  agentController.ts  engineProcess.ts  chatView.ts  inspectorPanel.ts  diffPreview.ts
              taskController.ts  tasksView.ts
    webview/  chat.ts  inspector.ts      what runs inside the panels
    media/    chat.html  inspector.html  style.css
  evals/                           Java: runner, statistics, report
    tasks/<name>/  task.txt  project/  hidden/  solution/
    variants/      one settings file per variant
```

`./gradlew build` builds and tests everything. For the extension it calls `npm ci` and `tsc`.

Dependencies: the Anthropic SDK, Jackson (the SDK already brings it) and JUnit. Phase 6 added the MCP SDK (`mcp-core` and `mcp-json-jackson2`, because the Anthropic SDK needs Jackson 2).

## 4. Main interfaces

These are shapes to discuss. Names may change.

```java
// message: what the conversation is made of
sealed interface Msg {
    record User(List<Block> blocks) implements Msg {}
    record Reminder(String text) implements Msg {}               // sent with role "system"
    // raw is the exact JSON from the API. We read `blocks` but always send back `raw`.
    record Assistant(List<Block> blocks, JsonNode raw) implements Msg {}
}

sealed interface Block {
    record Text(String text) implements Block {}
    record Thinking(String summary) implements Block {}
    record ToolUse(String id, String name, JsonNode input) implements Block {}
    record ToolResult(String toolUseId, String text, boolean isError) implements Block {}
    record Other(String type) implements Block {}                // future block types
}

// llm: the only door to Claude
interface LlmClient {
    LlmResponse stream(LlmRequest request, StreamListener listener, CancelToken cancel);
}
record LlmResponse(Msg.Assistant message, StopReason stop, String stopDetail, Usage usage) {}

// tools
interface Tool {
    ToolSpec spec();                          // name, description, input schema
    Access access();                          // READ, EDIT or EXECUTE
    Proposal propose(JsonNode input) throws Exception;   // what would happen: path or command, and a preview
    ToolOutcome run(JsonNode input, CancelToken cancel) throws Exception;
}

// permission: a pure function, so it is easy to test
interface PermissionEngine {
    Decision check(PermissionQuery query, Mode mode, List<Rule> rules);
}
sealed interface Decision {
    record Allow(String why) implements Decision {}
    record Ask(String why, boolean fromRule) implements Decision {}
    record Deny(String why) implements Decision {}
}
interface Approver { Answer ask(ApprovalRequest request) throws InterruptedException; }

// context
class ContextBuilder { LlmRequest build(History history); }      // adds a reminder if something changed
class Compactor {
    boolean isNeeded(History history);
    Outcome compact(History history, Msg.User request, String reason, CancelToken cancel);
}

// the outside world: the terminal and VS Code both just listen to events
interface EventSink { void emit(AgentEvent event); }             // AgentEvent is sealed
```

### One turn

```
user text
   |
   v
[LoopGuard] -- limit reached? --> stop with a reason
   |
[Compactor] -- too big? --------> summarize, start a fresh history
   |
[ContextBuilder] -> [LlmClient] -- streams text to the UI
   |
append the assistant message (raw)
   |
stop reason? -- end_turn -------> done
   | tool_use
[ToolExecutor]  for each call:
   validate input -> propose -> PermissionEngine -> maybe Approver -> run -> redact and cap
   |
append ONE user message holding ALL results, then loop
```

**How the pairing rule is guaranteed.** `ToolExecutor` starts one task per call and collects exactly one outcome per task. A crash or a cancel also is an outcome. `AgentLoop` adds an answer to the history only together with its results.

**What cancel does:**

- **While the model is streaming:** discard the unfinished response, because partial thinking and tool blocks cannot be reused. The next user message says that the previous answer was interrupted and quotes any visible text.
- **While tools run:** kill the processes. Finished tools keep their real result, the others get "cancelled by the user".

### Where changing information goes

| Information | Channel | Why |
|---|---|---|
| Date, mode, "file changed outside the agent" | `role: "system"` message in history | File content cannot fake this role |
| Task list | Result of `TodoWrite`, and the new start after a summary | The model may have copied its text from a file, so it must not get the system role. The reminder only says that tasks are open |
| Selected code, open file name | Labelled block in the user message | It is data and may contain hidden instructions |
| `AGENT.md` | First user message | You expect the agent to follow it, but it does not outrank the system prompt |

A system message must directly follow a user message. `ContextBuilder` enforces that.

## 5. Risks

| Risk | What we do |
|---|---|
| **Cancel before the first byte.** The SDK's synchronous call blocks until the response starts, so there is no stream to close yet | Use the SDK's async client, where cancelling the future aborts the request. First thing to prove in Phase 1, against a fake local server |
| **Killing process trees on Windows.** Git Bash can start processes that Java does not see as children | Confirmed: killing only what Java sees left processes alive in 3 of 5 trials. Each command now gets its own process group. On a stop, Git Bash lists the Windows ids of that group, and Java kills them with their children. Tests check that nothing keeps running |
| **The wrong `bash`.** On your PC, `System32\bash.exe` is WSL, with different paths and tools | Look for Git Bash at its install path, never take `bash` from PATH, and allow a config override. The tool description tells the model which shell it has |
| **`rg` is not installed on your PC** as a normal program | The extension passes the path of the copy inside VS Code. That location is not documented and may move, so the Java fallback has to be good |
| **`.gitignore` rules are complex** | Order: ripgrep, then `git ls-files`, then a simple Java walk that only skips well-known folders. We document the difference |
| **"Always allow" rules could be attacked.** Inside the project, the agent could edit them, or a cloned repository could ship its own | Store them in your user folder, keyed by workspace path |
| **Some edits are really commands,** such as `.git/hooks` or `.vscode/tasks.json` | Always ask for these, even in `acceptEdits` |
| **An allowed command is not harmless.** `mvn test` runs whatever is in the project, and `cat .env` gets around the `Read` rule | State clearly that this is not a sandbox. Keep the allowlist small and exact |
| **Unsaved editor changes.** The agent reads the disk, not your editor | The extension saves changed files before a turn, or warns you |
| **stdout pollution.** One stray `println` breaks the protocol, and Windows may not use UTF-8 | At startup, keep the real stdout, send `System.out` to stderr, and force UTF-8 on both sides |
| **Phase 5 has a small sample.** With 10 tasks x 3 runs per variant, only a difference of roughly 25 percentage points stands out from luck | Compare the same tasks pairwise, also compare turns and cost, and report the uncertainty |
| **Cost** | About $0.10 to $0.30 per task is my estimate from the price table, not a measurement. Phase 5 with 5 variants x 10 tasks x 3 runs would then be $15 to $45. I will replace this with measured numbers before asking you |

## 6. Verified and not verified

Proven in Phase 1 with the real SDK against a fake local server:

- Cancel works before the first byte and in the middle of an answer. In both cases the connection is closed.
- Thinking blocks and signatures are sent back exactly as they came, including empty blocks.
- An error in the middle of a stream, or a stream that ends too early, is retried.
- Without an API key, the SDK does not complain. It sends the request, and the API answers with 401.

Proven in Phase 2: stopping a command on Windows, by time limit and by cancel, also stops nested shells and Windows programs started by Windows programs.

Nothing has run against the real API yet. These need a live test:

- That the API accepts our history with real thinking signatures.
- Whether notes the model writes between tool calls appear as text or inside `thinking` blocks. The docs say thinking blocks, so we request `display: "summarized"`.
- That the API accepts a resumed history without its thinking blocks (after an update of this program).

## 7. What Phase 1 delivers

1. Gradle project, message types, `FakeLlmClient`.
2. Interface and failing tests for `AgentLoop`. Then I ask who implements it.
3. `AnthropicLlmClient` with streaming, retries and cancel.
4. `Read`, `Glob`, `Grep`, workspace path checks, `Tracer`, terminal mode and `-p`.
5. Tests: several tool calls in one turn, a tool failure, a retry, a cancel, the turn limit.
6. A live check: "where is X validated?" on a real Java project of yours.

Path checks and secret-file rules for reading move from Phase 2 to Phase 1, because `Read` already needs them.
