# Fake provider: try the agent for free

A small server on your computer that behaves like the Messages API of Claude. There is no model behind it. You choose what it does by typing `#name` in the agent.

It only listens on `127.0.0.1`. Dollar amounts that the agent shows are what the tokens *would* cost.

## Start it

Terminal 1, the server:

```
gradlew installDist
fake-provider\build\install\fake-provider\bin\fake-provider
```

Terminal 2, the agent (PowerShell):

```
$env:ANTHROPIC_BASE_URL = "http://127.0.0.1:8787"
$env:ANTHROPIC_API_KEY = "fake"
engine\build\install\agent\bin\agent --workspace C:\path\to\a\copy\of\samples\price
```

Any text works as the key. If you forget the first line, the agent talks to the real API, and that rejects the key.

In VS Code: start the server, then choose **Run the extension with the fake provider** in the debug view instead of the normal entry. If it asks for a key, type anything. If you already saved a real key there, it is only sent to the server on your computer.

Options: `--port`, `--cache-seconds` (default 300, use 20 to watch the cache expire), `--pause-ms` (time between two words).

The server prints one line per request: scenario, step, cache numbers and what it answered. The Inspector and the traces of the agent show the full content.

## Cases

`#anything-else` lists them all.

### Normal work

| Type | What the server does | What the agent should do |
|---|---|---|
| `#hello` | Text | Show it |
| `#tools` | Glob, Read, text | Three steps, the answer quotes the file |
| `#parallel` | Three Read calls in one answer | Run them together, send all results in one message |
| `#edit` | Read, Write, Edit and Bash on `fake-demo.txt` | Ask before each change. The first Read may fail, that is fine. Say no once to see what happens |
| `#fix` | Fixes the bug in a copy of `samples/price` | The test fails, then passes |
| `#todo` | Three task lists | Show the progress |
| `#agent` | Starts two helpers | Both run at the same time on the small model |
| `#tool-errors` | Four wrong calls | An error result for each. The conversation goes on |
| `#call Read {"path": "a.txt"}` | Any call you want | Good for skills, MCP tools, hooks and permission rules |

### Ways an answer can end

| Type | stop_reason | What the agent should do |
|---|---|---|
| `#cut-text` | `max_tokens` | Ask the model to continue |
| `#cut-call` | `max_tokens` in half a tool call | **Not** run the call |
| `#cut-always` | `max_tokens` every time | Give up after 3 |
| `#pause` | `pause_turn` | Go on without a new message |
| `#refusal` | `refusal` | Stop with REFUSED |
| `#empty` | `end_turn` without content | Say that there is no answer |
| `#schema-failed`, `#unknown-stop` | rare or unknown | Stop with ERROR |

### Limits

| Type | What the server does | What the agent should do |
|---|---|---|
| `#repeat` | The same call forever | Stop with REPEATED_CALL at the third one |
| `#endless` | A new call forever | Stop with MAX_STEPS after 50 |
| `#expensive` | Claims 64,000 output tokens per step | Stop with MAX_COST after 4 |
| `#compact` | Claims 170,000 tokens | Ask for a summary, then go on |
| `#context-full` | `model_context_window_exceeded` | Ask for a summary, then try again once |

### History and cache

| Type | What the server does | What the agent should do |
|---|---|---|
| `#cache` | Three steps, then tells the numbers | "cache read" grows with every step |
| `#bad-signature` | Sends a damaged signature | Get a 400 on the next request |
| `#changed-history` | Sends a signature for another conversation | Get a 400, "bound to a different conversation" |

After the last two, **every** new message fails, as with the real API. `/rewind` or `/clear` helps.

You can also break the history yourself: run `#tools`, exit, change a word in `~/.coding-agent/sessions/<id>/transcript.jsonl` (for example "Let me look around."), and start with `--resume <id>`.

### Errors and bad connections

| Type | What the server does | What the agent should do |
|---|---|---|
| `#overloaded` | 529 twice | Wait longer each time, then succeed |
| `#rate-limit` | 429, `retry-after: 3` | Wait 3 seconds, then succeed |
| `#rate-limit-long` | 429, `retry-after: 600` | Give up |
| `#spend-limit` | 429, `enforced_spend_limit_reached` | Give up |
| `#server-error` | 500 once | Try again |
| `#no-retry` | 500, `x-should-retry: false` | Give up |
| `#bad-key`, `#bad-request` | 401, 400 | Give up, with a hint for the key |
| `#dropped` | The connection breaks in the text | Try again, mark the old text as unfinished |
| `#stream-error` | An error event after status 200 | The same |
| `#silence` | Nothing at all | Try again after 180 s. Set `idleTimeoutSeconds` in a `--config` file to make it shorter |
| `#slow` | 30 seconds of text | Press Enter on an empty line to stop it, then send `#hello` |

## What it checks on every request

- The key, the version header, and settings that new models reject (`temperature`, a thinking budget, a forced tool).
- Each tool call has its result, directly after it. The conversation does not end with an answer of the model.
- **Signatures.** Each thinking block remembers a hash of the system prompt, the tools and every message before it. One changed character gives a 400 that names the first difference.
- **Cache.** A hash for everything up to each cache mark, kept for five minutes after its last use. At least 512 tokens, at most 4 marks, 20 blocks of looking back.

## How it works

`FakeProvider` (the server) → `RequestRules` → `Signatures` → `PromptCache` → `Scenarios` → `AnswerStream`. To add a case, add a few lines in [Scenarios.java](../fake-provider/src/main/java/agent/fake/Scenarios.java) and a row in `ScenariosTest`.

The server stores no conversations. A scenario sees from the request how far it is, so it still works after a restart. Only the cache and the count of failed attempts are lost.

## Where it differs from the real API

- It cannot show whether the agent is *good*. The tools, prompts and descriptions are never really read by a model.
- One token is about four characters. Real numbers differ.
- How a real signature looks inside is not public. Only the behaviour follows the documentation, and the texts of some errors are my own words.
- A thinking block from another model is always ignored. The real API lets some models read the blocks of others.
- Only `POST /v1/messages` with streaming. No `drop_block`, no beta features, no check of tool inputs or of your output limit.
- `#compact` and `#context-full` recognise texts of this agent. If its summary request changes, change `Turn.java` too.
