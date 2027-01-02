# GitHub Actions CI Architecture & Invariants

Key facts and invariants for all GitHub Actions workflows under `.github/workflows/`.

## Workflow inventory

| File | Trigger | Purpose |
|---|---|---|
| `gradle-build-on-pr.yml` | `pull_request` | Build + test on Linux (and integrations/i18n verification) |
| `gui-a11y.yml` | `pull_request` (path-filtered to GUI sources/tests/resources) | GUI accessibility tests on Ubuntu, macOS, Windows |
| `pre-commit.yml` | `pull_request` + push to `master` | Run pre-commit hooks with `logToCheckStyle` annotations |
| `auto-triage.yml` | `issues` / `pull_request` opened | Automated labeling, native issue fields, and non-clobbering milestone assignment |
| `create-snapshot.yml` | push to `master` | Build all platform installers and publish to the `SNAPSHOT` release |
| `create-release.yml` | push of `v*` tag | Build all platform installers and publish to the versioned release |
| `docker-nightly.yml` | push to `master` | Build + push multi-arch Docker image tagged `nightly` |
| `docker-release.yml` | GitHub release published | Build + push multi-arch Docker image tagged with semver + `latest` |
| `deploy-pages.yml` | push to `master` (paths: `website/**`) | Deploy static website to GitHub Pages |
| `stale.yml` | daily schedule | Mark inactive issues/PRs stale after 120 days |

## Invariants that must be preserved in all workflows

1. **Explicit `permissions` on every job:** Declare least-privilege `permissions` on every job (`contents: read` for read-only jobs; `contents: write` only on jobs that upload release assets or push packages).
2. **`timeout-minutes` on every job:** Every job must set `timeout-minutes` (Gradle build/test: 30 min; Docker multi-platform: 60 min; stale/pages/triage: 5–10 min).
3. **`chmod +x gradlew` before any `./gradlew` call on Linux/macOS:** Fresh checkouts on GitHub-hosted runners do not preserve execute bits.
4. **`create-snapshot.yml` dependency graph:** Platform build jobs (`build-jar`, `build-ubuntu-x64`, `build-windows-x64`, `build-macos-arm64`) must declare:
   ```yaml
   needs: [ build-and-test, delete-old-snapshot-assets ]
   ```
   Never depend on `delete-old-snapshot-assets` alone, or a failing build can delete existing snapshot assets.
5. **Action versions:**
   - Use `gradle/actions/setup-gradle@v5` (Gradle 9 compatibility and improved caching).
   - Use `actions/stale@v9` (do not downgrade to v5/Node 16, and do not pin to a commit SHA that may break on tag rebases).
6. **Auto-triage milestone preservation:** `scripts/triage/auto-triage.py` must re-query the live PR/issue milestone via `gh` before defaulting to `"Future"`, because `gh pr create --milestone ...` dispatches the `opened` webhook before attaching the milestone.
