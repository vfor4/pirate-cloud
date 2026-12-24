---
name: release
description: Prepare a release by updating the changelog and pushing a version tag, which makes CI deploy.
argument-hint: "[version, for example 1.8.0]"
disable-model-invocation: true
---
Release version $ARGUMENTS.

1. Check that you are on `main`, up to date with origin, with no local changes. If not, stop.
2. Check with `gh run list --branch main --limit 1` that the last CI run passed. If not, stop.
3. List the changes since the last tag. Point out migrations and API changes.
4. Show the changelog entry and wait for approval.
5. After approval, add it to `CHANGELOG.md` through a pull request, and wait until a person has merged it.
6. Tag the merged commit `v$ARGUMENTS` and push the tag. CI deploys; never deploy from this machine.
