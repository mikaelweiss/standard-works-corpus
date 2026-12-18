# Standard Works Corpus

An open SQLite database of the LDS standard works (text, original-language words, entities, relationships), plus its Phoenix website and API in `web/` (see `web/README.md`) and iOS, macOS and Android apps.

Never create a branch; work on `main` directly. The only exception is a git worktree.

Keep every id the same from one data release to the next, because the site's page addresses use them.

## Releases

- Data: `scripts/release.sh` zips `scripture.db` and publishes a `data-<timestamp>` GitHub release (`--no-upload` builds `dist/` only).
- Apps: `scripts/release-apps.sh [ios|macos|android|all]` bumps versions and pushes `<platform>-v*` tags that trigger `.github/workflows/`.
