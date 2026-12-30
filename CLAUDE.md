# CLAUDE.md: java-ice-adapter

## Build

- `check` fails on `spotlessCheck`, so run `./gradlew spotlessApply` before committing.

## Code layout (`com.faforever.iceadapter`)

| Package | Holds |
|---|---|
| `app` | `Main` (command line) and `IceAdapter`, which builds and wires everything |
| (root) | Only `IceAdapter`, the main class the FAF client names on its command line (`-cp <jar> com.faforever.iceadapter.IceAdapter`). It calls `app.Main`; keep it until the client changes |
| `config` | `AdapterConfig`, `IceOptions` |
| `model` | Plain values shared across packages: candidates messages, `PeerSnapshot`, `IceState`, `GameState`, `GpgnetMessage`, `Version`, ... |
| `port` | Interfaces between the parts: `ClientEvents`, `GameConnection`, `FafRpcCallbacks`, `AdapterObserver(s)`, `AdapterControl`, ... |
| `client` | JSON-RPC server for the FAF client (`RPCService`, `RPCHandler`) |
| `game` | GPGNet server for the game (`GPGNetServer`) |
| `peer` | One connection per remote player: `GameSession`, `Peer`, `PeerIceModule`, `GameDataBridge`, `WireProtocol`, ... |
| `ice4j` | Everything that drives ice4j: `IceAttempt`, `CandidateUtil`, harvesters, TURN refresh, `IceServer(Registry)` |
| `diagnostics` | Debug and info windows, tray icon, telemetry (`diagnostics.telemetry`); they watch via `AdapterObserver` and act (reconnect a peer, stop) via `AdapterControl` |
| `util` | Executors and small helpers without dependencies on the rest |

Dependencies point one way (computed from the imports):

```
app          -> everything
client       -> config, ice4j, model, port, util
diagnostics  -> config, model, port, util
game         -> config, model, port, util
peer         -> config, ice4j, model, port, util
ice4j        -> model, port, util
config       -> util
port         -> model
model, util  -> nothing of the adapter
```

So `config` and `util` may be used from anywhere below `app`, `model` and `port` by everything, and no package
cycles. Only `app` imports `diagnostics`, to start the windows and the tray icon; the rest of the adapter reports
through `AdapterObservers` and is controlled through `AdapterControl`.

`ArchitectureTest` (part of `./gradlew test`) enforces this table; change both together. It also bans
`getHostName()` and `getCanonicalHostName()` on addresses, because the reverse DNS lookup can block for seconds.

## Integration tests (`src/integrationTest`, package `com.faforever.iceadapter.it`)

The tests start the real adapter jar (`shadowJar`) and faf-test-harness mock games (`downloadMockGame`)
as subprocesses. They talk to the adapter over its JSON-RPC port and to the games over GPGNet.

- `./gradlew integrationTest` runs everything except `@Tag("turn")`. It needs no containers and runs on
  Linux, Windows and macOS CI.
- `./gradlew turnIntegrationTest` runs only `@Tag("turn")` (`TurnRelayIT`). It starts a coturn container
  (`CoturnServer`) with `docker compose`. Set `ICE_IT_CONTAINER_CLI=podman` to use Podman instead; it
  needs a compose provider. Add `ICE_IT_REQUIRE_TURN=1` so a missing coturn fails the run instead of
  skipping it.
- Pass `--rerun` to repeat a run, because Gradle otherwise considers the task up to date.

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

## Hunting flaky tests

- Loop runs in a separate git worktree, not in the main checkout. Switching branches in the main checkout
  would otherwise change the code mid-loop.
- The Windows CI runners hit flakes that never show locally, so read the logs CI uploads.

## Repo conventions

- Commit and push only when asked. Branch off `master`, one PR per topic.
- CodeRabbit reviews PRs. Reply in the comment thread once a finding is fixed. Its free tier runs out
  after a few reviews and resets after about an hour.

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
- The default nominator can nominate two pairs when their priorities are equal, e.g. an IPv4 and an IPv6 host
  candidate ([jitsi/ice4j#328](https://github.com/jitsi/ice4j/issues/328), reproduction:
  https://github.com/Brutus5000/ice4j-double-nomination).
- The adapter therefore sends game data on the selected pair's own socket (`PeerIceModule.selectDataPath`).
- TURN allocations get at least 600 s (RFC 5766/8656). coturn applies that floor on Allocate but not on
  Refresh.
