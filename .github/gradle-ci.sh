#!/usr/bin/env bash
set -euo pipefail

log=$(mktemp)
trap 'rm -f "$log"' EXIT
mirror=true
for attempt in 1 2 3; do
    if bash gradlew --no-daemon --build-cache --parallel --max-workers=4 --console=plain -PuseCentralMirror="$mirror" "$@" 2>&1 | tee "$log"; then
        exit 0
    else
        status=$?
    fi

    # Keep compilation, lint and permanent HTTP errors visible on the first failure.
    if (( attempt == 3 )) || ! grep -Eiq '(Received status code |HTTP response code: )(408|429|500|502|503|504)\b|Read timed out|Connect(ion)? timed out|Connection reset|Temporary failure in name resolution' "$log"; then
        exit "$status"
    fi

    # Gradle can disable an entire repository after a transport failure.
    # Bypass a failing mirror for one attempt, then prefer it again.
    if grep -Eq 'Could not (GET|HEAD|get resource).*maven-central\.storage-download\.googleapis\.com/' "$log"; then
        mirror=false
    else
        mirror=true
    fi
    delay=$((10 << (attempt - 1)))
    echo "::warning::Gradle download failed. Retrying in ${delay}s (attempt $((attempt + 1))/3, mirror=$mirror)."
    sleep "$delay"
done
