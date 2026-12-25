# Protocol between the extension and the engine

Version 1. The Java side is `ProtocolServer`, the other side is `engineProcess.ts` and `agentController.ts`. The terminal mode uses the same events inside the engine, without JSON.

## Rules

- One JSON object per line, UTF-8, ending in `\n`. Line breaks inside strings are escaped, so a message never spans two lines.
- The extension writes to the engine's stdin. The engine writes to stdout. Logs go to stderr.
- Every message has a `type`. The receiver ignores unknown types and unknown fields, so either side can be updated first.
- `turnId` names one user request and everything done for it. `callId` names one tool call.
- One turn runs at a time. A `user_message` during a turn gets an `error` with code `busy`.
- The API key is passed as an environment variable when the process starts. It never appears in a message.
- When stdin closes, the engine cancels its work, kills its child processes and exits. This prevents orphans when VS Code closes.

## Extension to engine

| Type | Fields | Meaning |
|---|---|---|
| `init` | `protocolVersion`, `workspace`, `mode`, `config?`, `resumeSessionId?` | First message. `config` is the path of a settings file |
| `user_message` | `turnId`, `text`, `context?` | Start a turn. `context` holds `activeFile` and `selection` |
| `approval_answer` | `approvalId`, `answer`, `reason?` | `answer` is `allow_once`, `allow_always` or `deny`. The model sees `reason` |
| `cancel` | `turnId` | Stop the stream and running tools |
| `set_mode` | `mode` | `default`, `acceptEdits` or `plan` |
| `command` | `requestId`, `name`, `args?` | `clear`, `compact`, `context`, `cost`, `resume` or `rewind` |
| `get_trace` | `requestId`, `stepId` | The Inspector asks for the full record of one step |

## Engine to extension

| Type | Fields | Meaning |
|---|---|---|
| `ready` | `protocolVersion`, `sessionId`, `model`, `mode`, `resumed`, `lines` | Answer to `init`. `lines` is the old conversation: `fromUser` and `text` |
| `text_delta` | `turnId`, `text` | A piece of the answer |
| `thinking_delta` | `turnId`, `text` | A piece of the thinking summary |
| `stream_reset` | `turnId`, `reason` | The attempt failed and will be retried. Discard text shown since the last completed model response |
| `tool_started` | `turnId`, `callId`, `tool`, `title`, `input` | A tool begins, after permission was given |
| `tool_finished` | `turnId`, `callId`, `tool`, `status`, `text`, `durationMs` | `status` is `ok`, `error`, `denied` or `cancelled`. Sent for every call, even one that never started |
| `approval_request` | `turnId`, `approvalId`, `callId`, `tool`, `title`, `rule`, `preview`, `alwaysRule?` | The turn waits for an answer. `rule` says why it asks. `alwaysRule` is what "allow always" would store. If it is missing, do not offer that button |
| `todo_update` | `turnId`, `items` | The task list changed |
| `usage_update` | `turnId`, `input`, `output`, `cacheRead`, `cacheWrite`, `turnCostUsd`, `sessionCostUsd`, `contextTokens?`, `contextBudget?` | After each model call |
| `context_reduced` | `turnId`, `reason`, `tokensBefore`, `tokensAfter` | The conversation was replaced by a summary |
| `notice` | `turnId`, `text` | Something you should know, but the work goes on |
| `trace_step` | `turnId`, `stepId`, `kind`, `title`, `durationMs`, `costUsd?`, `failed?` | One new line in the Inspector. `kind` is `model_call`, `tool_call` or `compaction` |
| `trace_detail` | `requestId`, `stepId`, `record` | Answer to `get_trace` |
| `command_result` | `requestId`, `ok`, `data?`, `message?` | Answer to `command` |
| `turn_finished` | `turnId`, `reason`, `text`, `steps`, `costUsd` | Always the last event of a turn |
| `error` | `code`, `message`, `fatal` | If `fatal` is true, the engine exits next |

`turn_finished.reason` is one of: `completed`, `cancelled`, `max_steps`, `max_cost`, `repeated_call`, `output_limit`, `context_full`, `refused`, `error`.

`approval_request.preview` is one of:

- `{"kind": "edit", "path": "...", "before": "...", "after": "..."}`, shown in the VS Code diff editor. `before` is null for a new file
- `{"kind": "command", "command": "...", "cwd": "..."}`
- `{"kind": "other", "text": "..."}`

## Example: an approved edit

`>` is extension to engine, `<` is engine to extension.

```
> {"type":"user_message","turnId":"t1","text":"Fix the failing test"}
< {"type":"text_delta","turnId":"t1","text":"I'll look at the test first."}
< {"type":"tool_started","turnId":"t1","callId":"c1","tool":"Read","title":"PriceTest.java","input":{"path":"src/test/java/PriceTest.java"}}
< {"type":"tool_finished","turnId":"t1","callId":"c1","tool":"Read","status":"ok","text":"...","durationMs":3}
< {"type":"approval_request","turnId":"t1","approvalId":"a1","callId":"c2","tool":"Edit","title":"Price.java","rule":"default mode: ask before edits","preview":{"kind":"edit","path":"src/main/java/Price.java","before":"...","after":"..."}}
> {"type":"approval_answer","approvalId":"a1","answer":"allow_once"}
< {"type":"tool_started","turnId":"t1","callId":"c2","tool":"Edit","title":"Price.java","input":{"path":"src/main/java/Price.java"}}
< {"type":"tool_finished","turnId":"t1","callId":"c2","tool":"Edit","status":"ok","text":"...","durationMs":5}
< {"type":"turn_finished","turnId":"t1","reason":"completed","steps":3,"costUsd":0.021}
```

## Design notes

- **Two threads in the engine.** One only reads stdin, the other runs the turn. With a single thread, a `cancel` or an approval could not arrive while a turn is running.
- **The path of ripgrep** comes in the environment variable `AGENT_RG`, like in the terminal, so there is one way to set it.
- **The engine checks the file again after approval.** You may take a minute to decide, and the file can change in that time. If it did, the edit fails as stale.
- **Trace records are fetched on demand.** One request can be hundreds of kilobytes, so `trace_step` sends only a headline.
- **After a crash,** the extension starts a new engine with `resumeSessionId`. A tool call without a result in the transcript gets an "interrupted" result, so the history is valid again. If another process has the session open, `init` fails with a fatal `error`.
- **`compact` runs like a turn**, because it calls the model. `cancel` with its `requestId` stops it.
- **`resume` only returns the list of sessions.** To open one, the extension starts a new engine with `resumeSessionId`. So an engine has exactly one session, from start to end.

# Background tasks

The extension starts a second engine with `--tasks-protocol`. The Java side is `TaskServer`, the other side is `taskController.ts`. It is a process of its own, so a new chat does not disturb running tasks. The rules at the top also hold here, but there is no `init`.

| To the engine | Fields | Meaning |
|---|---|---|
| `add_task` | `requestId`, `project`, `text` | Put a task into the queue |
| `cancel_task` | `requestId`, `id` | Stop it. Its work so far is kept |
| `discard_task` | `requestId`, `id`, `confirmed` | Delete branch and working copy. Without `confirmed`, the answer has `needsConfirmation` and says what would be lost |
| `get_steps` | `requestId`, `id` | All steps for the Inspector, in the form of `trace_step` |
| `get_step` | `requestId`, `id`, `stepId` | The full record of one step |

| From the engine | Fields | Meaning |
|---|---|---|
| `tasks` | `active`, `problem`, `tasks` | The whole list, sent when something changed. `active` says whether this engine does the work. Another window may have the lock |
| `task_result` | `requestId`, `ok`, `data?`, `message?`, `needsConfirmation?` | Answer to each request |

Each entry of `tasks` has `id`, `project`, `text`, `state`, `note`, `costUsd`, `branch` and `schedule`, and the paths `workspace`, `report` and `diff` if they exist. `state` is `queued`, `running`, `needs_review`, `failed` or `cancelled`.

**When stdin closes,** the engine stops, and running tasks stay marked as running. The next engine goes on with them.
