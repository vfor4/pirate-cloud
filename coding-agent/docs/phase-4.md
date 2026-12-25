# Phase 4: Context engineering

The model remembers nothing. Each call sends the whole conversation again. This phase is about what goes into that conversation, what it costs, and what happens when it gets too long.

## The flow

```
your request
   |  + AGENT.md, if the model does not have this version yet
   |  + open file and selection
   v
[History] ---- too long? ----> [Compactor]: the model writes a summary, a new history starts:
   |                              AGENT.md + summary + task list + your request, word for word
   |  + reminder, only if something changed (date, mode, files changed by others)
   v
tools | system prompt | history          <- the unchanged start is read from the cache at 5% of the price
   |
[LlmClient] --> answer --> back into the history

every change --> transcript.jsonl --> replayed on resume
```

## Key classes

| Class | Job |
|---|---|
| [Compactor](../engine/src/main/java/agent/context/Compactor.java) | Decides when it is too long, gets a summary, builds the new start |
| [ContextBuilder](../engine/src/main/java/agent/context/ContextBuilder.java) and [Reminders](../engine/src/main/java/agent/context/Reminders.java) | One request in a fixed order, plus facts that changed |
| [History](../engine/src/main/java/agent/message/History.java) | Add at the end or start again. Never edit |
| [AgentSession](../engine/src/main/java/agent/session/AgentSession.java) and [Transcript](../engine/src/main/java/agent/session/Transcript.java) | Write down every change and play it again on resume |
| [TodoList](../engine/src/main/java/agent/tools/TodoList.java) | The model's plan. It lives outside the conversation, so a summary cannot lose it |

Read `Compactor.compact` first, then `CompactionTest`. The model in that test has no memory at all. It works out each step from the request alone, so it only finishes if every summary keeps what matters.

## One design decision: the main model writes the summary

The request for a summary starts exactly like the last normal request, so nearly all of it comes from the cache.

**The alternative** is a cheaper model. But the cache belongs to one model, so the cheap one would read everything as new. With a conversation of 160,000 tokens that costs more, not less (numbers in the [plan](plan.md), 1.3). It also cannot read the main model's thinking.

## Experiment: let the summary carry the task list

Free, no API key needed.

1. In `Compactor.newStart`, delete the line that adds `[Your task list]`.
2. Run `gradlew :engine:test --tests "*CompactionTest"`.

`aLongTaskIsFinishedAcrossSeveralSummaries` fails after 200 steps. After each summary the agent does not know what it has already done and starts from the beginning. That is why the harness copies the important things word for word. Undo the change afterwards.

To see a summary with the real model, set `{"context": {"budgetTokens": 20000}}` in your settings file and give the agent a long task. The Inspector shows a "Context" step with the size before and after.

## Known limits

- **Old tool results are not cleared.** The brief asked for it as a step before the summary, but editing old messages breaks the signatures of the thinking blocks. The API has its own clearing, still in beta and often more expensive. See 1.1 in the plan.
- A summary loses details. The full text stays in the transcript, but the model cannot look there.
- Token numbers right after a summary are estimates. The API gives the exact number with the next call.
- **After an update of this program**, old sessions resume without their thinking blocks, because the signatures no longer fit. The docs suggest that the API accepts this. It has not been tested.
- `/rewind` works across summaries and restarts, but still only covers files changed with `Edit` and `Write`.
- Transcripts hold your code and prompts and are never deleted automatically. They are in `~/.coding-agent/sessions/`.
