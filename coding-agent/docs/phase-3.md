# Phase 3: VS Code

The agent now lives in the editor. The extension is thin: it draws, asks and passes messages on. Every decision is still made in Java.

## The flow

```
chat panel  --"send"-->  AgentController  --user_message-->  engine (Java process)
(webview)                (extension)      <--text_delta----  AgentLoop
                              |           <--approval_request-  PermissionGate waits here
        diff editor <---------|
        card with buttons <---|
  you click "Allow once" ---->|           --approval_answer->  the edit runs
                              |           <--trace_step------
        Inspector <-----------|           --get_trace------->  only when you open a step
```

One JSON object per line, over stdin and stdout. See [protocol.md](protocol.md).

## Key classes

| Class | Job |
|---|---|
| [ProtocolServer](../engine/src/main/java/agent/protocol/ProtocolServer.java) | The engine's side: turns messages into calls on the session, and events into messages |
| [agentController.ts](../extension/src/agentController.ts) | The extension's side: one turn at a time, open questions, restart after a crash |
| [engineProcess.ts](../extension/src/engineProcess.ts) | Starts Java and splits its output into messages |
| [webviewHtml.ts](../extension/src/webviewHtml.ts) and [dom.ts](../extension/webview/dom.ts) | Why text from the model can never run as code in the panel |
| [AgentFactory](../engine/src/main/java/agent/AgentFactory.java) | Builds the same agent for the terminal and for VS Code |

Read `ProtocolServer.handle` and `ProtocolServer.ask` first.

## One design decision: the engine is its own process

The extension starts Java and talks to it over stdin and stdout. If the engine crashes, the editor keeps running and starts a new one. The engine needs no port, so no other program can talk to it. And the terminal mode uses the same engine, so nearly everything can be tested without VS Code.

**The alternative** is a local web server. Then several windows could share one engine. But any program and any website on your computer could try to talk to it, so it would need a password, and it would have to notice by itself when VS Code is gone. With stdin that is free: the stream ends.

## Experiment: read and work in one thread

Free, no API key needed.

1. In `ProtocolServer.startTurn`, change `thread.start();` to `thread.run();`. Now the turn runs in the thread that reads the messages.
2. Run `gradlew :engine:test --tests "*ProtocolServerTest"`. It takes about a minute and a half.

4 of 6 tests fail. The engine asks for approval and waits. Your answer is already in the pipe, but the only thread that could read it is the one that is waiting. Undo the change afterwards.

## Known limits

- The API key is in the environment of the engine. Commands do not get it, but other programs running under your user could read it there.
- One session per window, in the first folder of the workspace.
- The extension saves all open files before each turn, because the agent reads the disk.
- The chat shows the model's text as it is. Markdown is not rendered.
- Tested in VS Code 1.151 on Windows, with a fake API.
