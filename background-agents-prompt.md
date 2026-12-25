# Add background agents to my mini coding agent

This is an addition to the project in this repository. The rules in the original prompt still apply: one step at a time, stop for my approval, check current docs, explain what you built, and never claim something works unless you ran it. If this file and the original prompt disagree about background agents, follow this file.

## 1. Goal

A background agent runs a coding task from start to finish without me watching. It uses the same Java engine, works in its own copy of the code, and leaves a branch and a report for me to review.

What I want to learn: how a harness stays safe and reliable when no person is there to approve actions.

## 2. First, check the existing code

Do not write code yet. Read the project and `docs/`, then give me a short report:

1. Can several sessions run at once? Look for static or shared state such as workspace path, permissions, limits and history.
2. Do approvals go through an interface, or does the code assume a person will answer?
3. Can the way shell commands run be replaced, so a container version can be added?
4. Do the one-shot mode, transcripts, cost limits and evals work? Show the latest eval results.
5. What must be refactored first? List it by risk.

Then propose a plan and stop. If the basic agent is not reliable enough yet, say so.

## 3. Requirements

### Starting a task

- By hand, from the extension or terminal: `/background "task"`.
- On a schedule, from a config file.
- Tasks wait in a queue saved on disk. Default: 2 agents at once.
- Schedules run only while `TaskManager` is running. Say this clearly in the docs, and decide what happens to a run that was missed.

### Isolation

- Each task gets its own Git worktree and branch, so it never touches my working files.
- Shell commands run in a Docker container that can see only that worktree. No network by default, with CPU, memory and time limits. A separate setup step may download dependencies.
- The engine stays outside the container and keeps the API key. The key and my other credentials are never available inside it.
- The engine makes the Git commits, with Git hooks turned off. The agent cannot change `.git`.
- If Docker is not available, refuse to start the task. Do not fall back to running commands on my machine.

### Permissions

- A new mode, `unattended`: file edits inside the worktree and commands inside the container are allowed without asking, because the isolation limits the damage. Deny rules still apply.
- Anything else that would normally ask me is denied, with a message that helps the model try another way. MCP tools are denied unless I list them for that task.
- User hooks run on my machine, so they are off for background tasks unless I allow them.
- The agent never merges, pushes, deploys or sends anything outside. The result is a local branch for me to review.

### Limits and recovery

- Maximum cost, turns and time per task, plus a maximum daily cost for all background tasks.
- Stop early when there is no progress, for example the same test failing the same way three times.
- Task states: queued, running, needs review, failed, cancelled.
- After a crash or restart, a running task either resumes from its transcript or is marked failed. It never starts twice.

### Finishing

- The engine starts a final test run inside the container, never on my machine. It does not trust the model's claim that tests pass, and the report says if the agent changed any test files.
- Write a short report: what was asked, what changed, test results, cost, and anything unfinished or uncertain.
- Show a VS Code notification.
- A Tasks view lists all tasks, with buttons to open the diff, the report and the Inspector, and to cancel, continue interactively or discard.
- Never delete a worktree that has unreviewed changes without asking me.

## 4. Build order

Stop after each step and show me the result.

1. **Refactor** what the report in section 2 found. All existing tests must still pass.
2. **One task by hand:** worktree, container, `unattended` mode, limits, final test run and report.
3. **Queue:** two tasks at once, the Tasks view and notifications.
4. **Schedule and recovery:** scheduled tasks, restart handling and the daily budget.

## 5. Done when

- Two agents fix two different bugs at the same time while I keep editing my own files, and each leaves a branch and a report.
- Tests that use the fake model prove that an agent cannot:
  - reach files outside its worktree
  - use the network from its commands
  - read the API key
  - go over its budget
  - run twice after a restart
- The Phase 5 evals also run in `unattended` mode, and you compare the results with the normal mode. Tell me the estimated cost first and wait for my approval.
- `docs/background-agents.md` explains the flow, the main risks, and what this design does not protect against.

## 6. Out of scope

Cloud servers, automatic merging or pushing, starting tasks from GitHub issues, and agents that talk to each other.

Start with section 2 now, then stop.
