#!/usr/bin/env bash
# Runs the network lab tests (tag "netlab") in a privileged Linux container, where NetworkLab may build
# namespaces, NAT and netem. Extra arguments go to Gradle, e.g. --tests '*Outage*'.
#
#   src/integrationTest/netlab/run.sh
#
# Uses podman unless ICE_IT_CONTAINER_CLI names another CLI (docker works too). The checkout is mounted read-only
# and copied inside, so the container's build never touches yours. Logs and test results land in build/netlab/.
# Gradle's caches live in the volume faf-ice-adapter-netlab-gradle (NETLAB_GRADLE_VOLUME); the first run downloads
# them. NETLAB_OUT and NETLAB_CONTAINER_ARGS are for several runs at once and for CPU limits; see below.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../../.." && pwd)"
cli="${ICE_IT_CONTAINER_CLI:-podman}"
image="faf-ice-adapter-netlab"
# Separate output directories for runs at once: NETLAB_OUT=build/netlab-cpu1 etc.
out="$repo/${NETLAB_OUT:-build/netlab}"

"$cli" build --file "$repo/src/integrationTest/netlab/Containerfile" --tag "$image" "$repo/src/integrationTest/netlab"
mkdir -p "$out"

# Two runs at once need a Gradle volume each: a shared one fails with "Timeout waiting to lock journal cache".
gradle_volume="${NETLAB_GRADLE_VOLUME:-faf-ice-adapter-netlab-gradle}"
# Extra arguments for the container, e.g. NETLAB_CONTAINER_ARGS="--cpus=1" to starve it of CPU.
read -r -a extra_args <<< "${NETLAB_CONTAINER_ARGS:-}"

# No limit on processes and threads: a 16-player lobby runs 32 JVMs in here, and the default (2048 under podman) is
# less than they start ("unable to create native thread").
# ${a[@]+"${a[@]}"}: bash 3.2 (macOS) treats an empty array as unset under set -u.
# The entrypoint runs from a copy: bash reads a script as it goes, and the checkout is mounted live, so editing it
# during a run would make the run execute the edited file from the middle.
exec "$cli" run --rm --privileged --pids-limit=-1 ${extra_args[@]+"${extra_args[@]}"} \
    --volume "$repo:/src:ro" \
    --volume "$gradle_volume:/root/.gradle" \
    --volume "$out:/out" \
    "$image" bash -c 'cp /src/src/integrationTest/netlab/entrypoint.sh /tmp/entrypoint.sh && exec bash /tmp/entrypoint.sh "$@"' \
    entrypoint "$@"
