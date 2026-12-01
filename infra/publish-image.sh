#!/bin/sh
set -eu

repository=$(printf '%s' "${1:?Set the GitHub repository}" | tr '[:upper:]' '[:lower:]')
commit=${2:?Set the Git commit}
archive=${3:?Set the tested image archive}
image="ghcr.io/$repository/backend"

docker load --input "$archive"
docker tag workdone-ci:smoke "$image:sha-$commit"
docker tag workdone-ci:smoke "$image:latest"
docker push "$image:sha-$commit"
docker push "$image:latest"
