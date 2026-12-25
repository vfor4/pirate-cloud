# For your review

You asked me to finish all phases without waiting for you. These are the points where I would have asked. Each one says what I chose, why, and what the other option was. Newest phase last.

## What nobody has tested yet

- **The real Claude API.** There is no API key on this computer. Everything ran against fake servers that follow the documentation. Please run `gradlew :engine:liveTest` first (a few cents).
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
