#!/bin/sh
set -eu

repository=$(printf '%s' "${1:?Set the GitHub repository}" | tr '[:upper:]' '[:lower:]')
commit=${2:?Set the Git commit}
archive=${3:?Set the tested image archive}
expected_id=${4:?Set the expected image ID}
image="ghcr.io/$repository/backend"
infra=$(CDPATH= cd -P "$(dirname "$0")" && pwd)

sh "$infra/load-tested-image.sh" "$archive" "$commit" "$expected_id"
docker tag workdone-ci:smoke "$image:sha-$commit"
docker push "$image:sha-$commit"

current_main=$(git ls-remote --exit-code origin refs/heads/main)
if [ "$current_main" != "$(printf '%s\trefs/heads/main' "$commit")" ]; then
    printf 'Published the immutable tag. Main advanced, so latest was left unchanged.\n'
    exit 0
fi
docker tag workdone-ci:smoke "$image:latest"
docker push "$image:latest"
