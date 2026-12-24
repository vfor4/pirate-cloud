# Claude Code setup for a company project

A starting point for a Java / Spring Boot service. The names (`order-service`, `ORD-123`, `YOUR-ORG`) are examples to replace.

## Structure

```text
project/                          copy into your repository and commit
├── CLAUDE.md                     facts Claude cannot see in the code; loaded in every session
├── .claude/
│   ├── settings.json             permissions and hooks: enforced by Claude Code, not by the model
│   ├── rules/                    conventions that load only for matching files
│   │   ├── api.md
│   │   └── testing.md
│   ├── skills/                   team procedures that load only when needed
│   │   ├── fix-bug/SKILL.md
│   │   ├── db-migration/SKILL.md
│   │   └── release/SKILL.md      only a person can start this one, with /release
│   ├── agents/
│   │   └── security-reviewer.md  separate context, read-only tools
│   └── hooks/
│       ├── protect-migrations.sh blocks edits to migrations that are already on main
│       ├── verify-build.sh       Claude cannot finish while the build is broken
│       └── test-hooks.sh         tests for the two hooks
├── .github/
│   ├── CODEOWNERS                changes to the harness need review
│   └── workflows/                @claude in comments, and automatic PR review
└── gitignore-additions.txt       add these lines to your .gitignore

organization/
└── managed-settings.json         for IT: policy that developers cannot override

optional/
├── .mcp.json                     connect a ticket system or other internal tool
└── monorepo/services/payment/CLAUDE.md   one short file per service, next to its code
```

## Where does a new instruction go?

| You want to say | Put it in |
|---|---|
| A fact needed in every task | `CLAUDE.md` |
| A convention for some files only | `.claude/rules/` with `paths` |
| A procedure with several steps | `.claude/skills/` |
| Something that must happen, or never happen, every time | A hook or a `deny` rule |
| A policy for the whole company | Managed settings |
| Your own preference | `CLAUDE.local.md`, not committed |

If Claude could find it by reading the code, do not write it down.

## Introduce it in steps

1. **One team, one repository.** Copy `CLAUDE.md` and `settings.json` with its hooks. Replace every example fact with a true one: a wrong instruction is worse than none.
2. **After two weeks,** add rules and skills for the things people had to correct more than once. Delete the examples nobody uses.
3. **Then CI.** Add the workflows and the `ANTHROPIC_API_KEY` repository secret, and install the [Claude GitHub App](https://github.com/apps/claude). Start with review only.
4. **Then other teams.** Give the setup an owner. Share common skills and hooks as a [plugin from an internal marketplace](https://code.claude.com/docs/en/plugin-marketplaces) instead of copying files between repositories.
5. **MCP last,** when the basics work.

Review the setup every few months and after a new model: remove instructions that are no longer needed.

### Copy it

```sh
cp -rn project/. /path/to/your/repo/     # -n: never overwrites a file you already have
cd /path/to/your/repo
cat gitignore-additions.txt >> .gitignore && rm gitignore-additions.txt
.claude/hooks/test-hooks.sh
```

If the repository already has a `CLAUDE.md`, `CODEOWNERS` or `settings.json`, `-n` keeps yours, so merge those by hand.
Then start `claude` there and run `/context all`, `/hooks` and `/permissions` to see what was loaded.
The hooks need Bash, Git and `jq`.

## What this does not protect against

- **`deny` rules match tool calls, not intent.** They block Claude's file tools and commands it recognizes, such as `cat .env`. They do not stop a script that opens the file. For a hard limit, turn on the [sandbox](https://code.claude.com/docs/en/sandboxing).
- **The migration hook covers the Edit and Write tools,** not a shell command such as `sed -i`. Branch protection and review are the real gate.
- **A hook that crashes lets the action through** by default. When everyone has Claude Code 2.1.295 or later, add `"onFailure": "block"` to the `PreToolUse` hook.
- **Start Claude in the repository root.** Project `settings.json` is not inherited from parent directories.
- **Turn on branch protection** with required CI and one human approval. Nothing in this folder replaces that.

## For IT: `managed-settings.json`

On Linux it goes to `/etc/claude-code/`, on macOS to `/Library/Application Support/ClaudeCode/`, and on Windows to
`C:\Program Files\ClaudeCode\`. Team and Enterprise plans can deliver it from the Claude admin console instead.

- Test it on one machine first. It limits plugins to the two listed marketplaces.
- Do not add `allowManagedHooksOnly` or `allowManagedPermissionRulesOnly` without a plan: they switch off the hooks and permission rules in `project/`.
- Before the rollout, agree with security on the provider (Claude, Amazon Bedrock, Google Cloud or Microsoft Foundry), data retention, and spend limits. See [Set up Claude Code for your organization](https://code.claude.com/docs/en/admin-setup).
- In CI, Anthropic's own repository uses short-lived credentials (Workload Identity Federation) instead of a stored API key. Plan to move to that.

## Sources

Official guidance:
- [Best practices](https://code.claude.com/docs/en/best-practices): short `CLAUDE.md`, hooks for rules without exceptions
- [Claude Code in large codebases](https://claude.com/resources/articles/how-claude-code-works-in-large-codebases-best-practices-and-where-to-start): patterns Anthropic saw in large companies, and the order to build things in
- [Monorepos and large codebases](https://code.claude.com/docs/en/large-codebases)
- [The .claude directory](https://code.claude.com/docs/en/claude-directory), [Hooks](https://code.claude.com/docs/en/hooks), [Permissions](https://code.claude.com/docs/en/permissions), [GitHub Actions](https://code.claude.com/docs/en/github-actions)

Real setups in Anthropic's public repositories:
- [claude-code-action](https://github.com/anthropics/claude-code-action): `CLAUDE.md`, review agents, a format hook, CI workflows
- [claude-cookbooks](https://github.com/anthropics/claude-cookbooks/tree/main/.claude): agents, commands and a skill with its own script
- [claude-code settings examples](https://github.com/anthropics/claude-code/tree/main/examples/settings): strict and relaxed managed settings
