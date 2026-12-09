# java-ice-adapter's integration tests against juice-ice-adapter (experimental)

`run.sh` runs this repo's integration tests (`integrationTest`) with
[juice-ice-adapter](https://github.com/GodFuper/juice-ice-adapter)'s Linux release binary in place of the adapter jar.
The tests start each adapter the way the FAF client does, drive it over JSON-RPC, and connect it to mock games over
GPGNet. Nothing here is meant for master; it is a branch to share the results.

## How the binary is plugged in

- `ICE_IT_ADAPTER_BINARY` makes `IceAdapterProcess` start that binary instead of `java -cp <jar>`, with the jar's
  options rewritten: `--key=value` becomes `--key value`, `--force-turn-relay` becomes `--force-relay`. juice ignores
  the options it does not know (e.g. `--telemetry-server`).
- `ClientCommandLineIT` still starts the jar, so its results say nothing about juice.
- The release binary is x86-64. On an arm64 host it runs under qemu-user while the test JVMs run natively.

## JSON-RPC differences found

Before the harness accepted both forms, every test failed before ICE started:

| | jar | juice v1.1.0 |
|---|---|---|
| `status` result | JSON **string** holding the status object | the object itself |
| `onIceMsg` payload (3rd param) | JSON **string** | object |
| `iceMsg` payload accepted | string (or object) | object only; a string is dropped silently |

The FAF client relays the message between the two adapters, so a jar player and a juice player in one lobby most
likely never exchange candidates. That mix has not been tested.

## Results, juice-ice-adapter v1.1.0 (2026-12-09)

37 tests: 11 passed, 26 failed (2 of the passes are `ClientCommandLineIT`, which ran the jar).

Passed: GPGNet handshake, `sendToGpgNet` reaching the game, unknown RPC method answered with an error, `quit`,
`setLobbyInitMode` shown in the status, connecting despite 1–4 s signalling latency each way.

Failed, behaviour differences:
- **No `onConnected(false)`** when a peer is dropped (`disconnectFromPeer`) or the game exits/crashes: the test never
  sees the link go down (FourPlayerSessionIT, LobbyDepartureIT ×2, ReconnectIT gameCrash..., SignallingFaultsIT
  iceMessageForAPeerThatWasDropped...).
- **Peers kept after the game exits**: `status` still lists the relay as `Completed` (MatchLifecycleIT matchPlaysOut...).
- **Reconnect never comes up**: a repeated `connectToPeer`, or a player who crashed and rejoined, is not connected
  again within 30 s (ReconnectIT ×2).
- **No new offer when the offer or the answer is lost**: one lost ICE message leaves the pair unconnected
  (SignallingFaultsIT ×3, SignallingLatencyIT connectsWithinTwoOffers...).
- **Keeps running when the FAF client goes away**: the jar quits when the client closes or resets the RPC connection
  in the lobby, or sends malformed JSON. juice runs on (GpgNetHandshakeIT ×4). Running on is only intended while a
  match runs.
- **A second game connection** after the first was dropped shows as gpgnet not connected in `status` (GameReplacedIT).
- **Selected pair's candidate types not reported**: connected pairs fail on `local candidate type expected "host" but
  was ""` (TwoPeerSessionIT ×2, FourPlayerSessionIT, LobbyDepartureIT ×2).

Failed only because they wait for a jar log line: GPGNet port taken (juice does exit 1, as it should),
"Not connecting: the game is Launching", "Lost the connection to the FAF client while the game runs...",
"Didn't receive any answer to echo requests".

juice also logged `ICE role conflict (both controlling)` on every pair. It resolved the conflict, but both sides
started as controlling.

## Running it

```
src/integrationTest/juice/run.sh                      # all of integrationTest, latest release
src/integrationTest/juice/run.sh --tests '*TwoPeerSessionIT'
JUICE_TAG=v1.1.0 src/integrationTest/juice/run.sh
```

Needs podman (or `ICE_IT_CONTAINER_CLI=docker`) and `gh`. Each test's adapter and game logs are in
`build/netlab-juice/integration-test-logs/<Class>/<method>/<timestamp>/`, and `result.txt` holds the failure.
