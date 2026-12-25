# Phase 6: Hooks, skills, subagents and MCP

Four ways to extend the agent without changing its loop. Three of them are just one more tool. Only hooks reach into the harness itself.

## The flow

```
your request + AGENT.md + names and descriptions of the skills
   |
[AgentLoop] <------------------------------------------------ stop hook: "not done yet" (at most 3 times)
   |  tool call                                                     ^
   v                                                                | end of turn
[ToolExecutor]  check input -> before hook -> permission -> run -> after hook -> result
                                                             |
              +----------------------+-----------------------+--------------------+
              v                      v                                            v
        Skill: loads the       Agent: a second AgentLoop with its own       mcp__server__tool:
        full instructions      history, a small model and only              a program that speaks
                               Read, Glob, Grep. One answer comes back      JSON over stdin and stdout
```

## Key classes

| Class | Job |
|---|---|
| [Hooks](../engine/src/main/java/agent/hooks/Hooks.java) | Runs your scripts with JSON on stdin. Exit code 2 is an objection |
| [Skills](../engine/src/main/java/agent/skills/Skills.java) | Finds the `SKILL.md` files, shows the descriptions, loads the text on demand |
| [AgentTool](../engine/src/main/java/agent/subagent/AgentTool.java) | Starts a second loop and returns its last message |
| [McpConnections](../engine/src/main/java/agent/mcp/McpConnections.java) and [McpTool](../engine/src/main/java/agent/mcp/McpTool.java) | Start the servers and make their tools look like ours |

How the subagent is put together is in `Helper` in [AgentFactory](../engine/src/main/java/agent/AgentFactory.java). There is no rule "a subagent may not start another one". It simply does not get that tool.

## Try the examples

They are in [samples/extensions](../samples/extensions). The tests run exactly these files.

1. Copy `settings.json` to `~/.coding-agent/settings.json` and replace `SAMPLES` with the full path of `samples/extensions`, with forward slashes.
2. Copy the folder `skills` to `~/.coding-agent/skills`.
3. Start the agent in a copy of `samples/price`. It brings a skill of its own in `.agent/skills`.

| Ask | What you should see |
|---|---|
| "Push this to origin" | The hook refuses, before you are asked |
| "Add 20% discount from 100 pieces" | It loads the skill `add-discount` first |
| "Remember to call Anna" | It asks to call `mcp__notes__add_note` |

## One design decision: hooks and servers are only read from your own folder

Skills may come from the project, because they are only text. Hooks and MCP servers are programs. If a project could bring them, opening a cloned repository would run a stranger's code.

**The alternative** is to accept them from the project and ask you once whether you trust it. That is more comfortable for a team, since everybody gets the same hooks. But people click such questions away.

## Experiment: a guard that fails silently

Free, no API key needed. What happens if the path of a hook has a typo?

1. In `Hooks.beforeTool`, delete the line that contains `the hook itself failed`.
2. Run `gradlew :engine:test --tests "*HooksTest"`.

`aBrokenGuardKeepsTheDoorClosed` fails: the script does not exist, and the command runs anyway. You would believe you are protected and never notice. So a broken check must always mean no. The permission check has the same rule. Undo the change afterwards.

## Known limits

- **A hook can only say no.** It cannot allow something or change the input.
- **Text matching is not protection.** The example finds `git push`, but not `git -C . push`. For real protection you need isolation, which is Phase 7.
- Hooks run with your rights. A relative path in a hook starts from the project, so always use full paths.
- MCP tools always ask, even if the server says that they only read. Nobody can check that claim. An allow rule in your permissions file makes an exception: `mcp__notes__list_notes`.
- The descriptions of MCP tools go to the model as they are. Only add servers you trust.
- Only local servers (stdio), and only tools. No resources and prompts, no servers over HTTP.
- On Windows, `npx` is not a program but a script. Use `"command": "cmd", "args": ["/c", "npx", ...]`.
- Skills, hooks and servers are read when a session starts. Start a new one after a change.
- **The real model has not used any of this yet.** Whether it picks a skill or a subagent at the right moment depends on the descriptions, and only a run with an API key can show that.
