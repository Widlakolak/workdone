#!/bin/sh
set -eu
[ "$#" -ge 1 ] && [ "$#" -le 3 ] || {
    printf 'Użycie: %s KATALOG_MODELU [OBRAZ_WORKERA [WYNIKI_HASH_JSON]]\n' "$0" >&2
    exit 2
}
root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
model=$(CDPATH= cd -- "$1" && pwd)
image=${2:-workdone-embedding-worker:05b}
baseline=${3:-$root/backend/build/reports/semantic-hash-v1.json}
baseline=$(realpath "$baseline")
test -r "$baseline"
python3 "$root/embedding-worker/artifacts.py" verify "$model" >/dev/null
docker image inspect --format 'image={{.Id}} platform={{.Os}}/{{.Architecture}} imageBytes={{.Size}}' "$image"
started=$(date +%s.%N)
container=$(docker run --pull never -d --network none --read-only --tmpfs /tmp:rw,noexec,nosuid,nodev,size=16m \
    --memory=512m --memory-swap=512m --cpus=0.75 --pids-limit=32 --user 10001:10001 \
    --cap-drop=ALL --security-opt=no-new-privileges \
    --mount "type=bind,src=$model,dst=/model,readonly" \
    --mount "type=bind,src=$baseline,dst=/baseline.json,readonly" \
    --mount "type=bind,src=$root/backend/src/test/resources/matching/semantic-corpus-v1.json,dst=/corpus.json,readonly" \
    "$image")
cleanup() {
    docker inspect --format 'oomKilled={{.State.OOMKilled}} running={{.State.Running}} exitCode={{.State.ExitCode}} memoryLimit={{.HostConfig.Memory}} cpuQuota={{.HostConfig.NanoCpus}}' "$container" >&2
    docker rm -f "$container" >/dev/null
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
docker exec -i "$container" python - --corpus /corpus.json --baseline /baseline.json --started-at "$started" \
    < "$root/embedding-worker/benchmark.py"
