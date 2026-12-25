# Background agents: report and plan

The report about the existing code that you asked for in section 2, written before any code for background agents. What was built is in [Background agents](background-agents.md).

## 1. Can several sessions run at once?

**Yes.** There is no static state that changes. Each session gets its own history, limits, permissions and files from `AgentFactory.open`. Three details do not fit yet:

- A session id is the start time in milliseconds. Two sessions that start in the same millisecond would get the same one, and the second would stop with an error.
- Permission rules belong to a folder. A copy of the project in another folder would lose your deny rules.
- The cost limit counts per turn. There is no limit per day or over several sessions.

## 2. Do approvals go through an interface?

**Yes:** `Approver`. The one-shot mode already uses one that always says no.

## 3. Can the way commands run be replaced?

**No.** `BashTool` uses the class `Shell` directly.

There is a second problem that is easy to miss. The engine itself runs Git and ripgrep on your machine, inside the folder of the agent. In a worktree, `.git` is a small file that says where the real Git folder is. If a command of the agent could replace it, Git would read a configuration that the agent wrote, and such a configuration can name programs to start. **A container alone would not stop that.**

## 4. Do one-shot mode, transcripts, cost limits and evals work?

| Part | State |
|---|---|
| One-shot mode, transcripts, resume | Work, tested with a fake model and a fake API |
| Cost limit | Works, but only between two calls. One call, or several subagents, can go over it |
| Evals | The tool works. **There are no results**, because nothing has ever run with the real model |

**So I cannot say whether the basic agent is reliable enough.** Your brief asks me to say this clearly. Run the live test and a small eval before you leave a background agent alone with something important.

## 5. What to change first, by risk

| Risk | Change |
|---|---|
| High | An interface for running commands, so that a container can take the place of `Shell` |
| High | Git on your machine never looks at the `.git` in the worktree. It gets the real folder explicitly |
| High | A cost limit that is checked before each call and also limits the length of the answer |
| Medium | Permission rules of the original project also count in its worktrees |
| Low | The caller can choose the session id |

## Plan

1. **Refactoring** as above. All tests must still pass.
2. **One task:** worktree, container, `unattended` mode, limits, commit, final test run, report.
3. **Queue:** two at once, Tasks view, notifications.
4. **Schedule and recovery**, daily budget. Then the evals in `unattended` mode.
