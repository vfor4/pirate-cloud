# Background agents

You give the agent a task and go on working. It works alone, on a copy of your project, and leaves a branch and a short report. Nobody approves its steps, so something else has to limit the damage: **isolation**.

**It has never run with the real model.** All tests use a scripted model, but real Git, real Docker containers and real processes. Start with small tasks.

## The flow

```
/background "task"   --background "task"   a schedule
          \                 |                /
           v                v               v
        queue on disk:  ~/.coding-agent/background/tasks/<id>/
                            |
     TaskManager            |  starts it if: a place is free, the day's money is enough, Docker answers
                            v
     TaskRunner    1. git worktree + branch agent/<id>, from your last commit
                   2. setup command in a container, with network        (only if you set one)
                   3. the normal agent loop, mode "unattended"
                          file tools --> only inside the worktree
                          commands   --> a fresh container each, no network
                   4. the engine commits, hooks off
                   5. your test command in a container
                   6. report.md and changes.diff
                            |
                            v
              needs review / failed / cancelled    --> notification
```

The engine and the API key stay outside the container. The agent never merges or pushes.

## Use it

You need Git, Docker with Linux containers, and an image: `docker pull maven:3-eclipse-temurin-21`. The project needs at least one commit.

Put the settings into `~/.coding-agent/background.json`. Everything is optional. The other values are in [default-background.json](../engine/src/main/resources/default-background.json).

```json
{
  "parallel": 2,
  "maxDailyCostUsd": 5.00,
  "projects": {
    "C:/work/shop": {
      "setup": "mvn -q test -Dmaven.test.failure.ignore=true",
      "test": "mvn -q -o test",
      "maxCostUsd": 1.00,
      "schedules": [
        {"name": "todo", "at": "02:30", "days": ["MON", "THU"], "task": "Pick one TODO comment and fix it"}
      ]
    }
  }
}
```

**Set `test`.** Without it, nobody checks the result, and the report says so. The agent has no network, so `setup` has to download what the build needs. For Maven, the sure way is to run the tests once, as above. `mvn dependency:go-offline` is not enough: it leaves out a part of the test runner.

**Each command can use up to 4 GB of memory and 2 processors**, so two tasks can take 8 GB together. If your computer gets slow, lower `memoryMb`, `cpus` or `parallel`.

| VS Code | Terminal | |
|---|---|---|
| `/background <task>` or **+** in the Tasks view | `agent --background "task"` | Add a task |
| Runs by itself while VS Code is open | `agent --run-tasks` | Work on the queue |
| Tasks view | `agent --tasks` | See all tasks |
| Buttons on each task | `--cancel-task <id>`, `--discard-task <id>` | Changes, report, Inspector, cancel, continue, discard |

To take the work over: review it, then `git merge agent/<id>` yourself.

**Schedules only run while VS Code or `--run-tasks` runs.** Nothing is installed in the operating system. If the time was missed, the task starts later, but only once and only within 24 hours.

## Key classes

All in [agent/background](../engine/src/main/java/agent/background), except the container.

| Class | Job |
|---|---|
| [TaskRunner](../engine/src/main/java/agent/background/TaskRunner.java) | One task from start to finish. Read `work` first |
| [TaskManager](../engine/src/main/java/agent/background/TaskManager.java) | The queue: what may start, what waits, what goes on after a crash |
| [Container](../engine/src/main/java/agent/tools/Container.java) | Runs one command without network, rights or secrets |
| [Git](../engine/src/main/java/agent/background/Git.java) | Runs Git on your computer without trusting anything the agent wrote |
| [Budget](../engine/src/main/java/agent/background/Budget.java) | Works out the most a call can cost, before it happens |

## How it never starts twice

- Only the program that holds a lock file works on the queue. The operating system gives the lock back when a program ends, even after a crash.
- "Running" is written to disk before the work starts. After a crash, the next program finds that and goes on from the transcript, with the same branch.
- The id of a scheduled task contains its time, and an id can only be used once.
- After 5 starts, the task is marked as failed.

## One design decision: a new container for every command

When the command ends, the container is gone, and so is everything it started. Nothing can wait in the background for the next step.

**The alternative** is one container for the whole task. That saves the start of a container for each command, about a second or two on this computer. But then a server the agent forgot, or a trap it left behind, lives on into the final test.

## Main risks, and what stops them

| Risk | What stops it |
|---|---|
| The agent reads or changes your other files | File tools check every path. Commands only see the worktree |
| It sends your code somewhere | No network in the container, no MCP tools or hooks unless you list them |
| It finds the API key | The key is only in the engine, never in the container |
| It makes Git on your computer start a program | Git never reads the `.git` in the worktree. With a second repository inside, nothing is committed |
| It costs too much | A limit per task and per day, checked before each call. The answer gets only as many tokens as the money allows |
| It goes in circles | It stops when a command fails in the same way 3 times, after 100 steps or after 60 minutes |
| It says "all tests pass" and they do not | The engine runs your test command and reports changed test files |

## What this does not protect against

- **Its code runs with your rights as soon as you build or test the branch yourself.** This is the most important one. Read the changes first, above all build files and scripts. The report lists them.
- **A tricked agent can still write bad code.** A text in your project can contain instructions for it. Isolation limits what happens on your computer, not what is in the branch.
- The code that the agent reads goes to the Claude API, as in a chat.
- Docker is not a perfect wall. A bug in Docker or in the kernel can let a program out.
- With network, `setup` runs commands that you wrote, on files of the last commit. Before the agent starts, but still with everything your build tool downloads.
- The final test uses the same folder. A file that Git ignores, or one in the container's home folder, can make a test pass that fails elsewhere.
- A command can fill your disk. There is a limit for processors, memory and time, but not for space.
- A model call that was cut off, by a cancel or a crash, may cost something that we never hear about.
- Your uncommitted changes are not in the copy. The report reminds you.
- "Continue" opens a normal chat in the worktree. **From then on, commands run on your computer again**, after you approve them.

## Experiment: open the door

Free, no API key needed. Docker must be running.

1. In [Container.java](../engine/src/main/java/agent/tools/Container.java), replace `network ? "bridge" : "none"` by `"bridge"`.
2. Run `gradlew :engine:test --tests "*IsolationTest"`.

`cannotUseTheNetworkOrFindTheApiKey` fails, and the message shows the page of example.com that the agent downloaded. All other tests still pass: each wall has its own test. Undo the change afterwards.

## Compare it with the normal mode

`unattended` is also a variant of the [evals](phase-5.md). There, the agent and the hidden test both run in a container. **It has not been run yet.** My estimate for `baseline` and `unattended` is about **$5.20, probably between $2.60 and $10.40**:

```
gradlew :evals:run --args="--variants baseline,unattended"                  only the estimate
gradlew :evals:run --args="--variants baseline,unattended --approve 10.40"  run it
```
