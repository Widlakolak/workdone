#!/bin/sh
set -eu

archive=${1:?Set the tested image archive}
commit=${2:?Set the tested Git commit}
expected_id=${3:?Set the expected image ID}

[ -s "$archive" ] || { printf 'Tested image archive is missing or empty.\n' >&2; exit 1; }
printf '%s\n' "$commit" | grep -Eq '^[0-9a-f]{40}$'
printf '%s\n' "$expected_id" | grep -Eq '^sha256:[0-9a-f]{64}$'
docker load --input "$archive"
identity=$(docker image inspect --format '{{.Id}} {{.Os}}/{{.Architecture}} {{index .Config.Labels "org.opencontainers.image.revision"}}' workdone-ci:smoke)
[ "$identity" = "$expected_id linux/amd64 $commit" ] || {
    printf 'Loaded image has an unexpected ID, platform or revision.\n' >&2
    exit 1
}
printf 'Verified backend image %s for %s.\n' "$expected_id" "$commit"
