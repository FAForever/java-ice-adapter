#!/usr/bin/env bash
# Inside the network lab container (see run.sh): copies the checkout, runs netlabIntegrationTest, and hands the
# logs and results back through /out.
set -euo pipefail

# .netlab-gradle: the Gradle cache CI keeps in the checkout (NETLAB_GRADLE_VOLUME), mounted at /root/.gradle anyway.
rsync -a --exclude /build --exclude /.gradle --exclude /.git --exclude /.netlab-gradle /src/ /work/
# The pinned mock game, if the host already has it, so the run needs no download for it.
if [ -d /src/build/test-harness ]; then
    mkdir -p /work/build
    cp -a /src/build/test-harness /work/build/
fi

cd /work
# NETLAB_CPU_HOGS=N busy loops pinned to ICE_IT_ADAPTER_CPUS (default 0), which the adapters and games share: a
# player's CPU busy with the game. Pass both with -e through NETLAB_CONTAINER_ARGS.
if [ "${NETLAB_CPU_HOGS:-0}" -gt 0 ]; then
    export ICE_IT_ADAPTER_CPUS="${ICE_IT_ADAPTER_CPUS:-0}"
    for _ in $(seq "$NETLAB_CPU_HOGS"); do
        taskset -c "$ICE_IT_ADAPTER_CPUS" sh -c 'while :; do :; done' &
    done
    echo "Started $NETLAB_CPU_HOGS CPU hogs on CPUs $ICE_IT_ADAPTER_CPUS"
fi
status=0
# NETLAB_TASK=netlabWarmUp (through NETLAB_CONTAINER_ARGS="-e NETLAB_TASK=netlabWarmUp") only fills Gradle's cache.
ICE_IT_NETLAB=1 ./gradlew --no-daemon -PjavafxClasspath=compileOnly "${NETLAB_TASK:-netlabIntegrationTest}" "$@" \
    || status=$?

rm -rf /out/integration-test-logs /out/integration-test-failures /out/test-results
mkdir -p /out
for dir in integration-test-logs integration-test-failures test-results/netlabIntegrationTest; do
    if [ -d "build/$dir" ]; then
        mkdir -p "/out/$(dirname "$dir")"
        cp -a "build/$dir" "/out/$dir"
    fi
done
echo "Logs and results: build/netlab/ on the host"
exit "$status"
