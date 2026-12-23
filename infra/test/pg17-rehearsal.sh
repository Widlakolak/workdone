#!/bin/sh
set -eu
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
infra=$(CDPATH= cd -P "$(dirname "$0")/.." && pwd)
backend=${1:?Usage: pg17-rehearsal.sh LOCAL_BACKEND_IMAGE PG17_FIXTURE_IMAGE}
pg17=${2:?Provide the PostgreSQL 17 fixture image from the regression workflow}
pg15=ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7
sh "$infra/test/vector-sample.sh"
sh "$infra/test/pg17-accept.sh"
scratch=$(mktemp -d)
qts_parent="$scratch/QTS, fixture"
source=workdone-pg15-fixture-$$
app=$source-backend
password=synthetic-db-password-for-07a

d() { docker --host=unix:///var/run/docker.sock "$@"; }
sql() { d exec -i "$source" psql -X -v ON_ERROR_STOP=1 -Atq -U fixture -d workdone "$@"; }
rehearse() { sh "$infra/pg17/rehearse.sh" "$@"; }

cleanup() {
    result=$?
    if [ "$result" -ne 0 ]; then
        printf 'PostgreSQL 17 rehearsal fixture failed. Diagnostics: %s\n' "$scratch" >&2
        d logs --tail 20 "$app" >&2 2>/dev/null || true
        for log in "$qts_parent"/workdone-pg17-*/*.log; do
            case "$log" in */preflight.log) continue;; esac
            [ ! -s "$log" ] || tail -20 "$log" >&2
        done
    fi
    if [ -n "${target:-}" ]; then d rm -f "$target" >/dev/null 2>&1 || true; fi
    d rm -f "$app" "$source" >/dev/null 2>&1 || true
    if [ "$result" -eq 0 ]; then
        # Both PostgreSQL mounts are disposable CI fixtures under this mktemp directory.
        d run --rm --pull never --network none --entrypoint sh -v "$scratch:/fixture" "$pg17" \
            -ec 'rm -rf /fixture/pg15 "/fixture/QTS, fixture"' >/dev/null
        rm -rf "$scratch"
    fi
}
trap cleanup 0
trap 'exit 1' HUP INT TERM

reject() {
    expected=$1
    shift
    if rehearse "$@" > "$scratch/refusal" 2>&1; then
        printf 'Expected refusal: %s\n' "$expected" >&2
        exit 1
    fi
    grep -F "$expected" "$scratch/refusal"
}

d image inspect "$pg15" >/dev/null 2>&1 || d pull "$pg15" >/dev/null
mkdir "$scratch/pg15"
d run -d --name "$source" --network none --pull never --memory=384m --cpus=0.75 \
    -e POSTGRES_USER=fixture -e POSTGRES_PASSWORD="$password" -e POSTGRES_DB=workdone \
    -v "$scratch/pg15:/var/lib/postgresql/data" "$pg15" >/dev/null
for attempt in $(seq 1 60); do
    if d exec "$source" pg_isready -qh 127.0.0.1 -U fixture -d workdone; then break; fi
    sleep 1
done
d run -d --name "$app" --network "container:$source" --pull never --memory=640m --cpus=1 \
    -e SPRING_PROFILES_ACTIVE=production -e SPRING_FLYWAY_TARGET=24 \
    -e DB_HOST=127.0.0.1 -e DB_NAME=workdone -e DB_USERNAME=fixture -e DB_PASSWORD="$password" \
    -e WORKDONE_OWNER_TOKEN=synthetic-owner-for-stage-07a-smoke \
    -e WORKDONE_INGESTION_CRON=- -e WORKDONE_DIGEST_CRON=- "$backend" >/dev/null
for attempt in $(seq 1 90); do
    if d exec "$app" wget -q -Y off -O /dev/null http://127.0.0.1:8080/actuator/health; then break; fi
    [ "$(d inspect --format '{{.State.Running}}' "$app")" = true ]
    sleep 2
done
d exec "$app" wget -q -Y off -O /dev/null http://127.0.0.1:8080/actuator/health
d stop "$app" >/dev/null
d rm "$app" >/dev/null
[ "$(sql -c 'SELECT max(version::integer) FROM flyway_schema_history')" = 24 ]
sql -f - < "$infra/test/current-offer-fixture.sql"
sql -f - < "$infra/test/pg17-rehearsal-fixture.sql"
[ "$(sql -c "SELECT vector_dims(embedding) FROM job_offers WHERE fingerprint='fixture-07a-embedding'")" = 1024 ]

# Probe extension policy in a separate database. The real source includes Spring AI's hstore.
sql -c 'CREATE DATABASE extension_fixture'
extension_sql() {
    d exec -i "$source" psql -X -v ON_ERROR_STOP=1 -Atq -U fixture -d extension_fixture "$@"
}
reject 'Missing required extension uuid-ossp' prepare "$source" extension_fixture fixture "$scratch" "$backend"
extension_sql -c 'CREATE EXTENSION "uuid-ossp"'
reject 'Missing required extension vector' prepare "$source" extension_fixture fixture "$scratch" "$backend"
extension_sql -c 'CREATE EXTENSION vector'
extension_sql -f - < "$infra/pg17/extensions.sql"
extension_sql -c 'CREATE EXTENSION pgcrypto'
reject 'Unreviewed extension pgcrypto version 1.3 in schema public' prepare "$source" extension_fixture fixture "$scratch" "$backend"

ln -s "$scratch/pg15" "$scratch/production-alias"
reject 'inside PGDATA' prepare "$source" workdone fixture "$scratch/production-alias" "$backend"

# Simulate QTS without git, od or mkfifo. Leave the host PATH intact outside prepare/backup.
qts_path=$scratch/qts-bin
mkdir "$qts_path" "$qts_parent"
for utility in awk basename cat cut date df dirname docker grep id mkdir mktemp readlink rm rmdir sed seq sha256sum sh sleep stat tr uname wc; do
    ln -s "$(command -v "$utility")" "$qts_path/$utility"
done
run=$(PATH="$qts_path" rehearse prepare "$source" workdone fixture "$qts_parent" "$backend")
[ "$(stat -c '%a:%s' "$run/password")" = 600:64 ]
PATH="$qts_path" rehearse backup "$run"
test ! -e "$run/snapshot"

# A different checksum prevents startup. An existing PGDATA or alias is rejected too.
mv "$run/workdone.dump.sha256" "$run/checksum.original"
sed 's/^[0-9a-f]\{64\}/0000000000000000000000000000000000000000000000000000000000000000/' "$run/checksum.original" > "$run/workdone.dump.sha256"
reject 'workdone.dump: FAILED' restore "$run"
mv "$run/checksum.original" "$run/workdone.dump.sha256"
ln -s "$scratch/pg15" "$run/pgdata"
reject 'Target already exists' restore "$run"
unlink "$run/pgdata"
rehearse restore "$run"
target=$(cat "$run/target.id")
[ "$(d inspect --format '{{.HostConfig.NetworkMode}}' "$target")" = none ]
[ "$(d exec "$target" psql -X -Atqc 'SHOW server_version_num' -U fixture -d workdone_rehearsal | cut -c1-2)" = 17 ]
grep -Fxq "$(printf 'extension\thstore\t1.8')" "$run/restored.validation"
grep -Fq "$(printf 'state\tnotification_outbox.state\tUNKNOWN\t1')" "$run/restored.tsv"
grep -Fq "$(printf 'state\toffer_ai_attempt.state\tUNKNOWN\t1')" "$run/restored.tsv"
pgdata_permissions=$(stat -c '%u:%g:%a' "$run/pgdata")
pgdata_size=$(rehearse size "$run")
printf '%s\n' "$pgdata_size" | grep -Eq '^[1-9][0-9]*[[:space:]]+/var/lib/postgresql/data$'
[ "$(stat -c '%u:%g:%a' "$run/pgdata")" = "$pgdata_permissions" ]
reject 'Target already exists' restore "$run"
reject 'Complete the Flyway rehearsal first' vectors "$run"
reject 'Stop rehearsal PG17' vectors-reference "$run" 40

d inspect --format '{{.Id}}' "$source" > "$run/target.id"
reject 'production container cannot be the target' size "$run"
reject 'production container cannot be the target' stop "$run"
printf '%s\n' "$target" > "$run/target.id"

# Change one value without changing row counts.
d exec "$target" psql -X -v ON_ERROR_STOP=1 -U fixture -d workdone_rehearsal -c \
    "UPDATE embedding_cache SET vector=array_fill(2::real, ARRAY[1024])::vector WHERE text_hash='fixture-07a'" >/dev/null
reject 'Restored data changed before Flyway' migrate "$run"
d exec "$target" psql -X -v ON_ERROR_STOP=1 -U fixture -d workdone_rehearsal -c \
    "UPDATE embedding_cache SET vector=array_fill(1::real, ARRAY[1024])::vector WHERE text_hash='fixture-07a'" >/dev/null
accept_sql() {
    d exec -i "$target" psql -X -v ON_ERROR_STOP=1 -Atq -F "$(printf '\t')" -v app=fixture -v flyway_version="$1" \
        -U fixture -d workdone_rehearsal < "$infra/pg17/accept.sql"
}
accept_sql 24 > "$scratch/v24"
grep -Eq '^flyway[[:space:]]t$' "$scratch/v24"
accept_sql 31 > "$scratch/before-v31"
grep -Eq '^flyway[[:space:]]f$' "$scratch/before-v31"
rehearse migrate "$run"
accept_sql 31 > "$scratch/v31"
grep -Eq '^flyway[[:space:]]t$' "$scratch/v31"
grep -Fq 'Flyway before: 24' "$run/flyway.log"
grep -Fq 'Flyway validated through: 31' "$run/flyway.log"
test -f "$run/flyway.verified"
grep -Fq 'HNSW cosine query and extensions verified' "$run/migrated.validation"
grep -Eq '^elapsed_seconds=[0-9]+$' "$run/flyway.timing"
printf '%s\n' "$(d inspect --format '{{.Id}}' "$source")" > "$run/target.id"
reference_id=$source reject 'production container cannot be the target' vectors "$run"
reject 'production container cannot be the target' accept-check "$run"
reject 'production container cannot be the target' resume "$run"
reject 'production container cannot be the target' probe-rebuild "$run" 200 16 64
reject 'production container cannot be the target' vectors-reference "$run" 40
printf '%s\n' "$target" > "$run/target.id"

reject 'Expected a stopped rehearsal' resume "$run"
reject 'Unsupported diagnostic ef_search' probe "$run" 1001 off
reject 'Expected off, strict_order' probe "$run" 200 invalid
reject 'Unsupported scan memory' probe "$run" 200 strict_order - 1000 32
sh "$infra/test/vector-metrics.sh" "$target"
pg17_report=$(rehearse vectors "$run")
test -f "$pg17_report/measurement.ok"
grep -F '"ef_search": 200' "$pg17_report/queries.log" | grep -F '"read_only": "on"' | grep -F '"iterative_scan": "off"'
grep -F 'NOTICE:  plan ' "$pg17_report/queries.log" | grep -F '"Shared Hit Blocks":' > /dev/null
summary() {
    grep -F 'NOTICE:  summary ' "$1/queries.log" | grep -F "\"mode\": \"$2\"" |
        grep -F "\"variant\": \"$3\"" | grep -F '"cohort": "cache"'
}
summary "$pg17_report" exact filtered | grep -F '"hnsw_plans": 0'
summary "$pg17_report" hnsw filtered | grep -F '"incomplete": 0' | grep -F '"positives": 1' |
    grep -F '"inputs": 3' | grep -F '"recall_at_1": 1' | grep -F '"hnsw_plans": 9'
summary "$pg17_report" hnsw unfiltered | grep -F '"positives": 3'
grep -F '"outcome": "empty"' "$pg17_report/queries.log" > /dev/null
grep -F '"extra_rows": 1' "$pg17_report/inventory.tsv"
sha256sum "$run/archive.toc" "$pg17_report/queries.log" > "$scratch/old.sha256"
rehearse stop "$run" >/dev/null
reject 'Resume verified PG17' probe "$run" 200 off
resume_report=$(rehearse resume "$run")
cmp "$run/migrated.tsv" "$resume_report/resumed.tsv"
survey=$(rehearse survey "$run" 0)
awk -f "$infra/pg17/vector-sample.awk" "$survey/survey.tsv" > "$scratch/ids"
strict=$(rehearse probe "$run" 100 strict_order "$scratch/ids" 5000 2)
grep -F '"iterative_scan": "strict_order"' "$strict/queries.log" | grep -F '"max_scan_tuples": "5000"' | grep -F '"scan_mem_multiplier": "2"'
compare() { awk -f "$infra/pg17/vector-compare.awk" "$1/baseline.tsv" "$2/baseline.tsv"; }
compare "$pg17_report" "$strict"
relaxed=$(rehearse probe "$run" 100 relaxed_order)
grep -q '"iterative_scan": "relaxed_order"' "$relaxed/queries.log"
compare "$strict" "$relaxed"
rehearse cancel "$run"
printf '%032d\n' 0 > "$scratch/unknown"
reject 'Vector measurement failed' probe "$run" 200 off "$scratch/unknown"
reject 'Expected 1..48' probe "$run" 200 off "$run/run.conf"

[ "$(sql -c 'SELECT max(version::integer) FROM flyway_schema_history')" = 24 ]
rehearse stop "$run" >/dev/null
pg15_report=$(rehearse vectors-reference "$run" 40)
test -f "$pg15_report/measurement.ok"
grep -F '"ef_search": 40' "$pg15_report/queries.log"
summary "$pg15_report" hnsw filtered | grep -F '"incomplete": 0' | grep -F '"positives": 1'
compare "$pg17_report" "$pg15_report"
pair=$(rehearse probe-reference "$run" 40 200)
first=$(printf '%s\n' "$pair" | sed -n 1p)
second=$(printf '%s\n' "$pair" | sed -n 2p)
test "$first" != "$second"
test "$(grep '^id=' "$first/config")" = "$(grep '^id=' "$second/config")"
compare "$first" "$second"
reject 'Unsupported HNSW build' probe-rebuild "$run" 200 24 1
build=$(rehearse probe-rebuild "$run" 200 16 128)
grep -F 'ef_construction' "$build/inventory.tsv" | grep -F '128'
compare "$pg17_report" "$build"
# Run the complete offline acceptance on this job's disposable fixture.
# Use the image verified by load-tested-image.sh only in a private CI copy.
if [ -n "${GITHUB_SHA:-}" ]; then
    test "$backend" = workdone-ci:smoke
    echo "$GITHUB_SHA" | grep -Eq '^[0-9a-f]{40}$'
    id=$(d image inspect -f '{{.Id}}' "$backend")
    echo "$id" | grep -Eq '^sha256:[0-9a-f]{64}$'
    mkdir "$scratch/tools"
    for file in rehearse.sh accept.sql no-scheduling.xml extensions.sql snapshot.sql; do
        cp "$infra/pg17/$file" "$scratch/tools/"
    done
    sed -e "s|^app_image=.*|app_image=$backend|" -e "s/^app_id=.*/app_id=$id/" \
        -e "s/^revision=.*/revision=$GITHUB_SHA/" -e 's/^flyway_version=.*/flyway_version=31/' \
        "$infra/pg17/accept.sh" > "$scratch/tools/accept.sh"
    sha256sum "$run/workdone.dump" "$run/migrated.tsv" > "$scratch/preserved"
    sh "$scratch/tools/rehearse.sh" accept-run "$run"
    grep -Fxq 'PASS catalog-and-shutdown' "$qts_parent"/workdone-accept-*/results
    test "$(d inspect -f '{{.State.Status}}' "$target")" = exited
    sha256sum -c "$scratch/preserved"
fi
sha256sum -c "$scratch/old.sha256"
test -z "$(d ps -aq --filter "label=com.workdone.vector.reference=$(basename "$run" | tr '[:upper:]' '[:lower:]')")"
[ "$(sql -c 'SELECT count(*) FROM vector_store')" = 2 ]
test -s "$run/workdone.dump"
test -d "$run/pgdata"
printf 'PostgreSQL 15.4 → 17, isolated restore, Flyway V24 → V31 and vector measurement on both copies verified.\n'
