# CLAUDE.md: java-ice-adapter

## Build and unit tests

- Needs JDK 25, pinned in `.sdkmanrc`. Run `sdk env install` once, then `sdk env` (or enable
  `sdkman_auto_env`) before calling Gradle. A shell you call through a tool doesn't keep state, so run
  `source ~/.sdkman/bin/sdkman-init.sh && sdk env` in the same command as Gradle.
- `./gradlew test` runs the unit tests.
- `./gradlew spotlessApply` fixes formatting; `check` fails on `spotlessCheck`.

## Integration tests (`src/integrationTest`, package `com.faforever.iceadapter.it`)

The tests start the real adapter jar (`shadowJar`) and faf-test-harness mock games (`downloadMockGame`)
as subprocesses. They talk to the adapter over its JSON-RPC port and to the games over GPGNet.

- `./gradlew integrationTest` runs everything except `@Tag("turn")`. It needs no containers and runs on
  Linux, Windows and macOS CI.
- `./gradlew turnIntegrationTest` runs only `@Tag("turn")` (`TurnRelayIT`). It starts a coturn container
  (`CoturnServer`) with `docker compose`. Set `ICE_IT_CONTAINER_CLI=podman` to use Podman instead; it
  needs a compose provider. Add `ICE_IT_REQUIRE_TURN=1` so a missing coturn fails the run instead of
  skipping it.
- Pick a subset with `--tests '*ReconnectIT'`. Pass `--rerun` when repeating a run, because the task is
  otherwise up to date.

Building blocks:
- `Lobby` is the JUnit extension that owns the processes of a test.
- `Player` is an adapter plus a mock game, with assertion helpers.
- `IceAdapterProcess` / `MockGameProcess` wrap `ManagedProcess`.
- `RpcClient` / `AdapterControl` talk to the adapter.
- `Signalling` / `SignallingFaults` relay and disturb the ICE messages.
- `Mark` marks a point in the logs so assertions only look at what came after it.

## Logs of a run

- Each test run gets its own directory:
  `build/integration-test-logs/<Class>/<method>/<yyyyMMdd-HHmmss-SSS>/`.
  - It holds one log per adapter and per game.
  - `result.txt` says `PASSED`, or `FAILED` plus the stack trace.
- Only the last 3 passed runs of each test are kept. Failed runs stay until `gradle clean`.
- After each test task, `<task>FailureReport` (e.g. `integrationTestFailureReport`):
  - lists the runs that failed in that build
  - copies them to `build/integration-test-failures/<task>/`
  - on GitHub Actions, writes the list to the step summary
- CI uploads that folder as the "failed test runs" artifact, and the full logs for 14 days.
- Once PR #117 is merged:
  - adapters run with a JFR recording named `it`, kept for failed runs only
  - when an RPC call goes unanswered, `jcmd` writes thread dumps, plus a JFR dump, next to the adapter
    log, and the timeout message names the files
  - open a `.jfr` with `jfr print --events ... file.jfr` or JDK Mission Control

## Hunting flaky tests

- Loop runs in a separate git worktree (`git worktree add ../ice-loop <branch>`), not in the main checkout.
  Switching branches in the main checkout would otherwise change the code mid-loop.
- Always pass `--rerun` in the loop.
- Remove the worktree afterwards.
- The Windows CI runners hit flakes that never show locally, so read the logs CI uploads.

## Repo conventions

- Commit and push only when asked. Branch off `master`, one PR per topic.
- CodeRabbit reviews PRs. Reply in the comment thread once a finding is fixed. Its free tier runs out
  after a few reviews and resets after about an hour.
- Force pushes may be blocked by the permission check; then ask the maintainer to run them with
  `! git push --force-with-lease=...`.

## Before creating a PR

- Run `git fetch origin` and check for new commits on the base branch:
  `git log --oneline HEAD..origin/master`.
- If there are any, rebase onto them with `git rebase origin/master`.
- After rebasing, run the tests again. If the branch was already pushed, push with
  `--force-with-lease`.
- For a PR based on another PR's branch, rebase onto that branch instead. Once that PR is merged,
  rebase onto `master` and change the PR's base.

## ice4j behaviour worth knowing

- The component socket fixes its active socket at the first nominated pair.
- It drops packets from addresses that are not on a SUCCEEDED pair, and logs "Discarded N packets" every
  100 drops.
- The default nominator can nominate two pairs.
- The adapter therefore sends game data on the selected pair's own socket (`PeerIceModule.selectDataPath`).
- TURN allocations get at least 600 s (RFC 5766/8656). coturn applies that floor on Allocate but not on
  Refresh.
