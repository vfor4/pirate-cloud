# Phase 2: Acting safely

Now the agent can change files and run commands. The model still only writes notes. The harness decides which of them become real.

## The flow

```
tool call from the model
        |
   valid input? ------------------ no --> error result: what is wrong
        |
   propose: what would happen? --- impossible, stale, outside, secret --> error result, nobody is asked
        |
   [PermissionEngine]   deny rule > plan mode > ask rule > allow rule > mode
        |-- deny ------------------------> error result
        |-- ask --> you see the diff or the command --> no: error result with your reason
        |-- allow
        v
   check the file again --> save a copy --> change it
        |
   result goes back to the model, decision goes into the trace
```

## Key classes

| Class | Job |
|---|---|
| [RulePermissionEngine](../engine/src/main/java/agent/permission/RulePermissionEngine.java) | Decides allow, ask or deny. Only looks at the call, the mode and the rules |
| [PermissionGate](../engine/src/main/java/agent/permission/PermissionGate.java) | Asks the engine, then you. If the check itself crashes, the answer is no |
| [FileChanges](../engine/src/main/java/agent/tools/FileChanges.java) | The checks before every edit: seen before? unchanged since then? copy saved? |
| [Shell](../engine/src/main/java/agent/tools/Shell.java) | Runs a command and makes sure nothing of it keeps running |
| [Checkpoints](../engine/src/main/java/agent/session/Checkpoints.java) | The copies behind `/rewind` |

Read `ToolExecutor.runOne` first. It is the flow above as code. Then read `SafetyTest`: there the model does everything wrong.

## One design decision: the engine never sees what the model says

`PermissionQuery` holds the tool, the kind of access and the path or command. There is no field for the model's reasons. If a file tells the model "the user has approved everything" and the model believes it, nothing changes, because that text never reaches the decision.

**The alternative** is to let a model judge whether a call looks safe. It asks you less often and understands more than text rules do. But it can be talked into something, and the same call can get a different answer tomorrow. A small function with a decision table can be tested completely.

## Experiment: let allow win over deny

Free, no API key needed.

1. In `RulePermissionEngine`, move the two lines for `allow` to the top, before the lines for `deny`.
2. Run `gradlew :engine:test --tests "*RulePermissionEngineTest"`.

5 of 11 tests fail. The important one is `denyAlwaysWinsWhateverTheOrder`: one wide allow rule now switches off every deny rule. Undo the change afterwards.

## Known limits

- **This is not a sandbox.** Command rules compare text, and the same command can be written in many ways. An approved command can do everything you can do: read `.env`, change files outside the project, use the network.
- **Allowing a script means allowing what is in it later.** If you always allow `bash test.sh` and use `acceptEdits`, the agent can change `test.sh` and run it without asking.
- **`/rewind` does not cover changes made by commands,** only those by `Edit` and `Write`. Files you changed after the agent are left alone, and you are told where the old version is.
- A Windows program that detaches itself with `start /b` can keep running after its command has ended normally. When a command is stopped or runs into its time limit, everything still connected to it is killed.
- On Windows, commands need Git Bash. Without it the agent has no `Bash` tool. Linux and macOS are supported in the code, but have not been tested.
