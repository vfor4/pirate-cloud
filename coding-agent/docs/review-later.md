# For your review

You asked me to finish all phases without waiting for you. These are the points where I would have asked. Each one says what I chose, why, and what the other option was. Newest phase last.

## What nobody has tested yet

- **The real Claude API.** There is no API key on this computer. Everything ran against fake servers that follow the documentation. Please run `gradlew :engine:liveTest` first (a few cents).
- **The eval comparison.** It needs your approval and your key. My estimate is $10.50, probably between $5 and $21. Start with `gradlew :evals:run --args="--runs 1 --variants baseline --approve 2"`.
- **Linux and macOS.** The code supports them, but it only ran on Windows 11.

## Phase 3: VS Code

| Question | My choice | The other option |
|---|---|---|
| Where is the chat? | In the side bar, like most assistants. The Inspector opens as an editor tab, because it needs space | Both as tabs |
| Bundler for the extension? | None. TypeScript compiles file by file, and there are no libraries at runtime | esbuild: one smaller file, one more tool to understand |
| Unsaved files | Saved automatically before each turn | Ask every time |
| When does a diff open? | At once with the question, without taking the focus | Only on click |
| After a crash | Start again by itself, at most 3 times in a minute | Always wait for you |
| Extra test in a real VS Code | `gradlew :extension:vscodeTest`, not part of `gradlew build`, because it opens a window | Part of every build |

## Phase 4: Context engineering

| Question | My choice | The other option |
|---|---|---|
| Who writes `Compactor`? The brief says to ask you | I wrote it, because you asked me not to wait | You write it. `CompactionTest` can check your version: empty the body of `compact` and start from there |
| When to summarize | At 80% of 200,000 tokens, not at 80% of the model's 1,000,000. Setting: `context` | Later: fewer summaries, but each call costs more |
| Task list in the reminder | Not quoted there, only "there are open tasks". Its text may come from a file, and a reminder has the trusted role "system" | Quote it, as in the brief |
| Which tasks need `TodoWrite` | The tool description says three or more steps | Always, or leave it to the model |
| After a summary | The agent must read a file again before it can change it | Trust the summary |
| Transcript | Every change is one event, and resume plays all events again | Save the whole state after each turn: simpler to load, but large files and no history |
| Clearing old tool results on the server | Not built. It is a beta feature and I cannot try it without a key | Add it as a setting later |

## Phase 5: Evals

| Question | My choice | The other option |
|---|---|---|
| How do you approve the cost? | On the command line: `--approve <usd>`. Without it, only the estimate is shown | A question while it runs |
| Language of the tasks | Java without libraries. Fast, and you can read all of them | Several languages: closer to real work, slower, needs more tools |
| The agent's rights during an eval | Edits allowed, only `bash test.sh` allowed, everything else denied | Allow all commands, which is only reasonable in a container (Phase 7) |
| Size of the tasks | Small, so that a run costs cents. They may be too easy to show the value of a task list | A few long tasks. I would add them after the first real results |
| Reference solutions in the repository | Yes, in `solution/`, so a free test can prove that each task works. The agent gets a copy without them | Keep them somewhere else |

## Phase 6: Hooks, skills, subagents and MCP

| Question | My choice | The other option |
|---|---|---|
| Can a project bring hooks or MCP servers? | No, only your own folder. They are programs | Yes, after a question whether you trust the project |
| Can a project bring skills? | Yes, they are only text. Yours win if the name is the same | Only your own |
| Order of hook and permission question | The hook first, so you never approve something that is then blocked | The question first |
| A hook that crashes | Before a tool: blocked. At the stop: ignored, because sending the agent back costs money | The same everywhere |
| How often can a stop hook send the agent back? | 3 times per turn | No limit, only the limits of the turn |
| Subagent | `claude-haiku-5-5`, only Read, Glob and Grep, at most 25 steps or $0.25 | The main model: better, about 20 times the price |
| Do MCP tools that "only read" need approval? | Yes, always, until you add a rule | Believe the server |
| Which MCP features? | Local servers and tools | Also HTTP servers, resources and prompts |
