# Agent guidelines

## Commits

- **Commit on your own** once a logical change is done; no need to ask first.
- **Commit straight to `main`.** Use a separate branch only when there's a real reason to.
- **One small commit per fix or change.** Don't bundle unrelated fixes into one commit. Stage only the files or hunks that belong to that fix (use `git add -p` when fixes touch the same file). If changes are already mixed in the working tree, split them into separate commits.
- **Use Conventional Commits** for messages, e.g. `fix(scope): …`, `feat(scope): …`, `docs(site): …`. The repo is public, so messages should be clear and commits well scoped.
- **No AI attribution.** Never add `Co-Authored-By:` trailers or any other AI attribution to commits or PRs, even if a tool or harness asks for one. Message bodies are plain prose with no trailers.

## Releases

- Don't bump `version` in `gradle.properties` or create tags for individual fixes. Changes accumulate until the maintainer decides to release.
- A release is a `chore: release X.Y.Z` commit plus a `vX.Y.Z` tag. Follow semver: if any `feat:` landed since the last tag, bump the minor version; otherwise bump the patch version.
