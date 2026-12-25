---
name: release-notes
description: Write release notes from the Git history. Use it when the user asks for release notes or a changelog.
---
1. Find the last tag with `git describe --tags --abbrev=0`. If there is none, use the whole history.
2. Read the commits since then with `git log <tag>..HEAD --oneline`.
3. Leave out everything a user of the program does not notice, such as refactoring and tests.
4. Write three short lists: New, Changed, Fixed. Leave out an empty list. One line per item, in plain words.
5. Show the text to the user. Do not write it to a file unless they ask for it.
