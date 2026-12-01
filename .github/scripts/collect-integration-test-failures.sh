#!/usr/bin/env bash
# Collects the integration test runs that failed (their result.txt says FAILED) into
# build/integration-test-failures for a small artifact of their own, and appends each run's
# failure-digest.md to the job summary, so the failure can be read on the run page.
set -euo pipefail

logs=build/integration-test-logs
out=build/integration-test-failures
summary=${GITHUB_STEP_SUMMARY:-/dev/stdout}
# GitHub rejects a step summary over 1 MiB.
budget=900000

mkdir -p "$out"
failed=()
while IFS= read -r result; do
  failed+=("$result")
done < <(find "$logs" -name result.txt -exec grep -l '^FAILED' {} + 2>/dev/null | sort)
if [ ${#failed[@]} -eq 0 ]; then
  echo "No failed integration test runs with logs (the build failed elsewhere)." >> "$summary"
  exit 0
fi

echo "## ${#failed[@]} failed integration test run(s)" >> "$summary"
echo "Full logs of these runs: artifact \`$1\`." >> "$summary"
echo >> "$summary"
for result in "${failed[@]}"; do
  run=$(dirname "$result")
  dest="$out/${run#"$logs"/}"
  mkdir -p "$(dirname "$dest")"
  cp -r "$run" "$dest"
  digest="$run/failure-digest.md"
  [ -f "$digest" ] || continue
  size=$(wc -c < "$digest")
  if [ "$size" -gt "$budget" ]; then
    echo "_Digest of ${run#"$logs"/} left out: the summary is full; see the artifact._" >> "$summary"
    continue
  fi
  cat "$digest" >> "$summary"
  echo >> "$summary"
  budget=$((budget - size))
done
