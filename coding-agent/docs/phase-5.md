# Phase 5: Evals

Which parts of the harness really help? An opinion is not enough, because the model gives a different answer each time. So we let the agent solve the same tasks many times and change one thing at a time.

**The comparison has not been run yet.** It costs money and needs your API key. My estimate for everything is about **$13, probably between $6.50 and $26**. So there is no results table here yet.

## The flow

```
for each run, task and variant:

  tasks/<name>/project --copy--> fresh folder --> agent works on it, alone
                                                     |  edits: allowed
                                                     |  bash test.sh: allowed, everything else: denied
                                                     v
  tasks/<name>/hidden --------- copy --------> the hidden test judges the result
                                                     |
                                          results.jsonl --> report.md
```

The agent never learns that a hidden test exists. What it says about its own work does not count.

## Run it

```
gradlew :evals:run                                     shows what it would cost, starts nothing
gradlew :evals:run --args="--runs 1 --variants baseline --approve 2"      a first small try
gradlew :evals:run --args="--runs 3 --approve 26"      the full comparison
```

No run starts that could go over the amount you approve. Each run stops after $0.50 or 40 steps. The results are in `evals/results/`, with the traces of every run.

| Variant | What is different |
|---|---|
| `baseline` | Nothing |
| `no-task-list` | No `TodoWrite` |
| `vague-tools` | Each tool is described by one sentence, its parameters not at all |
| `unhelpful-errors` | A failed call only says "Error: the call failed." |
| `small-model` | `claude-haiku-5-5` instead of `claude-sonnet-5-6` |
| `unattended` | Works like a [background task](background-agents.md): all commands are allowed, in a container. Needs Docker |

Except for `unattended`, a variant is a small settings file in [evals/variants](../evals/variants). To test your own idea, for example another `effort`, add a file.

## Key classes

| Class | Job |
|---|---|
| [EvalTask](../evals/src/main/java/agent/evals/EvalTask.java) | Copies a project and judges the result with the hidden test |
| [EvalRunner](../evals/src/main/java/agent/evals/EvalRunner.java) | Runs everything, watches the budget, writes down each result at once |
| [Stats](../evals/src/main/java/agent/evals/Stats.java) | How much of a difference may be luck |
| [Report](../evals/src/main/java/agent/evals/Report.java) | The tables |

## One design decision: tests judge, not another model

A hidden test gives the same answer every time and cannot be talked into anything.

**The alternative** is to let a model grade the solution. It can judge things a test cannot see, such as readable code or a good explanation. But it makes mistakes too, so you would first have to check the judge. For "does it work?" a test is better.

## Experiment: catch a task that proves nothing

Free, no API key needed. An eval is only worth something if a bad solution fails.

1. In `evals/tasks/wrong-boundary/hidden/HiddenTest.java`, delete the line with `exactly 50.00` and the two lines with `10 kg` and `small and heavy`.
2. Run `gradlew :evals:test`.

`everyTaskFailsWithoutWorkAndPassesWithTheSolution` fails with "wrong-boundary passes although nobody worked on it". This test plays every task twice: once with a model that does nothing, and once with a model that knows the solution. Undo the change afterwards.

## Known limits

- **10 tasks and 3 runs show only large differences.** With these numbers, about 25 percentage points can still be luck. "No clear difference" does not mean "no difference".
- The tasks are small. A task list or a summary may only help in long tasks, and this set would not show it.
- If the baseline solves everything, the pass rate cannot show an improvement. Then compare steps and cost, or add harder tasks.
- **The model's code runs on your computer without asking you**, because `bash test.sh` starts what the agent wrote. For these tasks the risk is small, but it is not zero. In the variant `unattended`, it happens in a container.
