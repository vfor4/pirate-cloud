# Phase 1: The core loop

The model can only write notes. The loop reads each note, does what it asks, writes back what happened, and calls the model again until it has no more requests.

## The flow

```
"Where is X validated?"
        |
        v
  [LoopGuard] ---- limit reached? ----------------> stop, say why
        |
  [LlmClient] ---- streams text to the terminal
        |          (retries, time limits and cancel are hidden in here)
        v
  why did it stop?
        |-- end_turn -----------------------------> answer, done
        |-- max_tokens, refusal, unknown ... -----> run nothing, handle it
        |-- tool_use
        v
  [ToolExecutor]   known tool? -> valid input? -> run -> hide secrets -> cut to size
        |          reads side by side, everything else one at a time
        v
  add the answer AND all results to the history, start again at the top
```

## Key classes

| Class | Job |
|---|---|
| [AgentLoop](../engine/src/main/java/agent/loop/AgentLoop.java) | The loop. Its promise: however a turn ends, the history is valid |
| [ToolExecutor](../engine/src/main/java/agent/loop/ToolExecutor.java) | Runs the calls. Its promise: one result per call, in the same order, whatever happens |
| [AnthropicLlmClient](../engine/src/main/java/agent/llm/AnthropicLlmClient.java) | The real model: streaming, retries, cancel, cost, trace |
| [FakeLlmClient](../engine/src/test/java/agent/testing/FakeLlmClient.java) | A scripted model for tests. It rejects an invalid history, like the real API |
| [Workspace](../engine/src/main/java/agent/permission/Workspace.java) | Every path from the model passes through here |

Read them in this order: `AgentLoop`, then `AgentLoopTest`, then `ToolExecutor`.

## One design decision: a tool failure is an answer, not an exception

If a file does not exist, the tool result says "There is no file X. Use Glob to find it". The model reads that and corrects itself. The user sees one more step, not a crash.

**The alternative** is to stop the turn with an exception, as in normal Java code. It is simpler, but the model makes small mistakes all the time, and each one would end the work. Only a problem the model cannot fix, such as a dead API, ends the turn.

## Experiment: break the pairing rule

Free, no API key needed. The API demands a result for every tool call. See what happens without one:

1. In `AgentLoop`, find `history.append(new Msg.User(List.copyOf(tools.runAll(calls, cancel))));`
2. Replace it with `tools.runAll(calls, cancel);`. The tools still run, but the model never hears about it.
3. Run `gradlew :engine:test --tests "*AgentLoopTest"`.

8 of 23 tests fail with messages such as `Invalid history at messages[1]: a request must not end with an assistant message`. With the real API this would be an error 400, and the conversation could not continue. Undo the change afterwards.

## Known limits

- **Failed and cancelled model calls are not counted in the cost.** The API reports the final usage at the end of an answer, so for these the harness does not know it. The real bill can be a little higher.
- Without ripgrep and git, the agent only skips well-known build folders and does not read `.gitignore`.
- `Grep` uses the regular expressions of ripgrep or of Java. Rare features, such as lookahead, work only in Java.
- Hidden instructions in files are only handled by the system prompt so far. In this phase the agent can only read, so they cannot change anything. The real protection and its test came with `PermissionEngine` in [Phase 2](phase-2.md).
