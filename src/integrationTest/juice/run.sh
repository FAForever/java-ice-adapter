#!/usr/bin/env bash
# Runs the integration tests (integrationTest unless NETLAB_TASK says otherwise) against juice-ice-adapter
# (https://github.com/GodFuper/juice-ice-adapter) instead of the adapter jar, in the network lab container.
# Extra arguments go to Gradle, e.g. --tests '*TwoPeerSessionIT'.
#
#   src/integrationTest/juice/run.sh            # latest release
#   JUICE_TAG=v1.1.0 src/integrationTest/juice/run.sh
#
# The release binary is x86-64; on an arm64 host (e.g. a podman machine on Apple Silicon) it runs under
# qemu-user, which the VM must have registered in binfmt_misc. The image adds the amd64 loader and libraries.
# Logs and test results land in build/netlab-juice/.
set -euo pipefail

repo="$(cd "$(dirname "$0")/../../.." && pwd)"
cli="${ICE_IT_CONTAINER_CLI:-podman}"
tag="${JUICE_TAG:-$(gh release view -R GodFuper/juice-ice-adapter --json tagName --jq .tagName)}"
binary="juice-ice-adapter-$tag-linux"

mkdir -p "$repo/.juice"
if [ ! -x "$repo/.juice/$binary" ]; then
    (cd "$repo/.juice" && gh release download "$tag" -R GodFuper/juice-ice-adapter -p "$binary" -p SHA256SUMS.txt --clobber \
        && grep -- "$binary" SHA256SUMS.txt | shasum -a 256 -c && chmod +x "$binary")
fi

"$cli" build --file "$repo/src/integrationTest/netlab/Containerfile" --tag faf-ice-adapter-netlab "$repo/src/integrationTest/netlab"
"$cli" build --file "$repo/src/integrationTest/juice/Containerfile" --tag faf-ice-adapter-netlab-juice "$repo/src/integrationTest/juice"

out="$repo/build/netlab-juice"
mkdir -p "$out"
exec "$cli" run --rm --privileged --pids-limit=-1 \
    -e NETLAB_TASK="${NETLAB_TASK:-integrationTest}" \
    -e ICE_IT_ADAPTER_BINARY="/work/.juice/$binary" \
    --volume "$repo:/src:ro" \
    --volume "${NETLAB_GRADLE_VOLUME:-faf-ice-adapter-netlab-gradle}:/root/.gradle" \
    --volume "$out:/out" \
    faf-ice-adapter-netlab-juice bash -c 'cp /src/src/integrationTest/netlab/entrypoint.sh /tmp/entrypoint.sh && exec bash /tmp/entrypoint.sh "$@"' \
    entrypoint --continue "$@"
