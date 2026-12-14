#!/bin/sh
# Restore the saved V18 archive to a fresh, isolated PG15.4 instance.
set -eu
umask 077
export LC_ALL=C
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
here=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
app_ref=ghcr.io/widlakolak/workdone/backend@sha256:9e53651a3d688ef55f80d9826ab37d75abda2b1b5da5f18cbb6fa74825511acf
app_image=sha256:fb767b367826f9d5da37cdd38fb045b471559cc067688ca6845d77f40a7bb4b7
revision=2a0ea0c38411b25f1ca2550e8fc6cf4f02e399d3
label=com.workdone.pg15.rollback
database=workdone_rollback
mount_point=/var/lib/postgresql/data
pg= app= trial= phase=preflight

d() { docker --host=unix:///var/run/docker.sock "$@"; }
inspect() { d inspect --type container --format "$2" "$1"; }
fail() { printf 'Rollback: %s\n' "$*" >&2; exit 1; }
pass() { printf 'PASS %s\n' "$1" | tee -a "$trial/results"; }
uint() { case "$1" in ''|*[!0-9]*) return 1;; esac; }
owned() {
    [ "${#1}" = 64 ] &&
        [ "$(inspect "$1" '{{.Id}}/{{index .Config.Labels "com.workdone.pg15.rollback"}}')" = "$1/$tag" ]
}
stop_own() {
    [ -n "$1" ] || return 0
    owned "$1" || return 1
    if [ "$(inspect "$1" '{{.State.Running}}')" = true ]; then d stop -t 45 "$1" >/dev/null || return 1; fi
    state=$(inspect "$1" '{{.State.Running}}/{{.State.ExitCode}}/{{.State.OOMKilled}}/{{.RestartCount}}') || return 1
    printf '%s %s\n' "$1" "$state" >> "$trial/states"
    case "$state" in
        false/0/false/0) ;;
        false/143/false/0) [ "$1" = "$app" ] || return 1 ;;
        *) return 1 ;;
    esac
}
finish() {
    rc=$?
    trap - EXIT
    trap '' HUP INT TERM
    for id in "$app" "$pg"; do
        stop_own "$id" || { printf 'Check trial container %s manually\n' "$id" >&2; rc=1; }
    done
    rmdir "$session/.lock" || rc=1
    if [ -n "$trial" ]; then
        if [ "$rc" -eq 0 ]; then pass stopped; else printf 'FAIL %s\n' "$phase" >> "$trial/results"; fi
    fi
    exit "$rc"
}

guard() {
    owned "$1" || fail 'Container identity mismatch'
    facts=$(inspect "$1" '{{.Image}} {{.HostConfig.NetworkMode}} {{len .HostConfig.PortBindings}} {{.HostConfig.PublishAllPorts}} {{.HostConfig.Privileged}} {{.HostConfig.Memory}} {{.HostConfig.MemorySwap}} {{.HostConfig.NanoCpus}}')
    [ "$facts" = "$2 $3 0 false false $4 $4 $5" ] || fail 'Unexpected image, network or limits'
    mounts=$(inspect "$1" '{{range .Mounts}}{{println .Type .Source .Destination .RW}}{{end}}')
    [ "$mounts" = "$6" ] || fail 'Unexpected mounts'
}
check_host() {
    [ ! -f "$trial/STOP" ] || fail 'STOP requested'
    awk -v reserve="$1" '/^MemAvailable:/ {ok=($2>=reserve)} END {exit !ok}' /proc/meminfo ||
        fail 'Insufficient host memory'
    { date -u +%FT%TZ; awk '/^MemAvailable:|^SwapTotal:|^SwapFree:|^pswpin |^pswpout /' /proc/meminfo /proc/vmstat; } >> "$trial/host"
}
clock_seconds() { awk '{print int($1)}' /proc/uptime; }
sql() {
    d exec -i "$pg" psql -X -v ON_ERROR_STOP=1 -Atq -F "$(printf '\t')" -U "$role" -d "$database" "$@"
}
snapshot() {
    {
        printf 'BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;\n'
        cat "$here/extensions.sql" "$here/snapshot.sql"
        printf 'COMMIT;\n'
    } | sql > "$trial/$1.tsv" 2>> "$trial/sql.log"
    cmp -s "$session/source.tsv" "$trial/$1.tsv" || fail 'Snapshot differs from the saved V18 source'
}
wait_ready() {
    started=$(clock_seconds)
    while :; do
        check_host 1310720
        [ "$(inspect "$1" '{{.State.Running}}/{{.State.OOMKilled}}/{{.RestartCount}}')" = true/false/0 ] ||
            fail 'Trial container exited, restarted or was OOM killed'
        elapsed=$(($(clock_seconds) - started))
        [ "$elapsed" -le 240 ] || fail 'Startup timed out'
        if "$2"; then break; fi
        sleep 2
    done
}
pg_ready() { d exec "$pg" pg_isready -q -h 127.0.0.1 -U "$role" -d "$database"; }
app_ready() {
    [ "$(d exec "$app" wget -q -Y off -T 4 -O - http://127.0.0.1:8080/actuator/health 2>/dev/null)" = '{"status":"UP"}' ]
}
http() {
    # Only emit success/failure, including on wget errors. Read bodies are discarded.
    d exec "$app" sh -ec '
        expected=$1
        url=http://127.0.0.1:8080$2
        set -- -Y off -T 8 -S -O /dev/null
        if [ "$expected" = 200 ]; then
            set -- "$@" --header="X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN"
        fi
        rc=0
        headers=$(wget "$@" "$url" 2>&1) || rc=$?
        if [ "$expected" = 200 ]; then test "$rc" = 0; else test "$rc" != 0; fi
        test "$(printf "%s\n" "$headers" | awk '\''$1 ~ /^HTTP\// {print $2}'\'')" = "$expected"
    ' sh "$1" "$2" >/dev/null 2>&1 || fail 'Unexpected HTTP status'
}

[ "$#" = 1 ] && [ ! -L "$1" ] || fail 'Usage: rollback.sh /absolute/path/to/workdone-pg17-session'
case "$1" in /*) ;; *) fail 'Use an absolute session path';; esac
session=$(CDPATH= cd -P "$1" && pwd)
case "$(basename "$session")" in workdone-pg17-????????) ;; *) fail 'Unexpected session directory';; esac
parent=$(dirname "$session")
ancestor=$session
while [ "$ancestor" != / ]; do
    [ ! -e "$ancestor/PG_VERSION" ] && [ ! -L "$ancestor/PG_VERSION" ] || fail 'Session must be outside PGDATA'
    ancestor=$(dirname "$ancestor")
done
mkdir "$session/.lock" || fail 'Session in use. Inspect a stale lock before clearing it.'
trap finish EXIT
trap 'exit 1' HUP INT TERM

for file in preflight.ok preflight.log backup.ok restore.ok run.conf initdb.args source.bytes source.tsv restored.tsv workdone.dump workdone.dump.sha256; do
    [ -f "$session/$file" ] && [ ! -L "$session/$file" ] || fail "Missing or redirected session file: $file"
done
awk -F '\t' '$1=="flyway" {n++; if ($2!=n || $3!=n || $5!="t") bad=1} END {exit(bad || n!=18)}' "$session/source.tsv" &&
    cmp -s "$session/source.tsv" "$session/restored.tsv" || fail 'Expected verified V18 snapshot'
role=$(sed -n '3p' "$session/run.conf")
case "$role" in ''|*[!a-z0-9_]*|[0-9]*) fail 'Unexpected application role';; esac
[ "${#role}" -le 63 ] || fail 'Role name too long'
initdb_args=$(cat "$session/initdb.args")
printf '%s\n' "$initdb_args" | grep -Eq '^--locale-provider=libc --encoding=[A-Za-z0-9_.@-]+ --lc-collate=[A-Za-z0-9_.@-]+ --lc-ctype=[A-Za-z0-9_.@-]+$' ||
    fail 'Unexpected initdb options'
pg_image=$(sed -n 's/^Source image //p' "$session/preflight.log")
printf '%s\n' "$pg_image" | grep -Eq '^sha256:[a-f0-9]{64}$' || fail 'Expected the saved local PG15 image ID'
[ "$(d image inspect --format '{{.Id}}/{{.Os}}/{{.Architecture}}/{{index .Config.Labels "org.opencontainers.image.revision"}}' "$app_ref")" = "$app_image/linux/amd64/$revision" ] ||
    fail 'Old backend digest, ID, platform or revision mismatch'
[ "$(d image inspect --format '{{.Os}}/{{.Architecture}}' "$pg_image")" = linux/amd64 ] || fail 'Expected local PG15 image'
size=$(cat "$session/source.bytes")
free=$(df -Pk "$parent" | awk 'END {print $4}')
uint "$size" && uint "$free" && [ "$free" -ge "$((size / 256 + 1048576))" ] || fail 'Allow 4x database size plus 1 GiB free'
(cd "$session" && [ "$(wc -l < workdone.dump.sha256)" -eq 1 ] &&
    grep -Eq '^[0-9a-f]{64}  workdone[.]dump$' workdone.dump.sha256 &&
    sha256sum -c workdone.dump.sha256) || fail 'Archive checksum failed'

trial=$(mktemp -d "$parent/workdone-rollback-XXXXXXXX")
tag=$(basename "$trial")
printf 'Private rollback report: %s\n' "$trial"
cp "$session/workdone.dump.sha256" "$trial/archive.sha256"
(cd "$here" && sha256sum rollback.sh no-scheduling.xml extensions.sql snapshot.sql) > "$trial/tools.sha256"
printf '%s\n' "$pg_image" "$app_ref" "$app_image" "$revision" > "$trial/images"
mkdir "$trial/pgdata"
cp "$here/no-scheduling.xml" "$trial/offline.xml"
chmod 444 "$trial/offline.xml"
csv_trial=$(printf '%s' "$trial" | sed 's/"/""/g')
random_hex() {
    if command -v od >/dev/null 2>&1; then
        od -An -N32 -tx1 /dev/urandom | tr -d ' \n'
    else
        openssl rand -hex 32
    fi
}
password=$(random_hex)
token=$(random_hex)
[ "${#password}/${#token}" = 64/64 ] || fail 'Could not generate trial credentials'
check_host 2359296

phase=restore
pg=$(POSTGRES_PASSWORD=$password d create --pull never --network none --restart=no --label "$label=$tag" \
    --memory=384m --memory-swap=384m --cpus=0.75 --log-driver json-file --log-opt max-size=5m --log-opt max-file=3 \
    --mount "type=bind,\"src=$csv_trial/pgdata\",dst=$mount_point" \
    -e "PGDATA=$mount_point" -e "POSTGRES_DB=$database" -e "POSTGRES_USER=$role" -e POSTGRES_PASSWORD \
    -e "POSTGRES_INITDB_ARGS=$initdb_args" -e POSTGRES_HOST_AUTH_METHOD=scram-sha-256 \
    "$pg_image" postgres -c listen_addresses=127.0.0.1 -c max_connections=20 \
    -c shared_buffers=64MB -c maintenance_work_mem=32MB -c log_min_error_statement=panic)
printf '%s\n' "$pg" > "$trial/pg.id"
guard "$pg" "$pg_image" none 402653184 750000000 "bind $trial/pgdata $mount_point true"
restore_start=$(clock_seconds)
d start "$pg" >/dev/null
wait_ready "$pg" pg_ready
[ "$(sql -c 'SHOW server_version_num')" = 150004 ] || fail 'Expected PG15.4'
d exec -i "$pg" pg_restore --list < "$session/workdone.dump" > "$trial/archive.toc" 2> "$trial/restore.log"
grep -Eq '[[:space:]]TABLE DATA public flyway_schema_history ' "$trial/archive.toc" || fail 'Archive lacks Flyway history'
d exec -i "$pg" pg_restore --exit-on-error --single-transaction --no-owner --no-acl \
    -U "$role" -d "$database" < "$session/workdone.dump" >> "$trial/restore.log" 2>&1
printf 'restore_seconds=%s\n' "$(($(clock_seconds) - restore_start))" | tee "$trial/timing"
[ "$(sql -c "SELECT current_user=pg_get_userbyid(datdba) AND
    (SELECT extversion='0.5.1' FROM pg_extension WHERE extname='vector')
    FROM pg_database WHERE datname=current_database()")" = t ] || fail 'Unexpected owner or pgvector version'
snapshot restored
pass restore-v18

phase=backend
app=$(DB_PASSWORD=$password WORKDONE_OWNER_TOKEN=$token d create --pull never --network "container:$pg" \
    --restart=no --label "$label=$tag" --memory=640m --memory-swap=640m --cpus=1 --read-only \
    --cap-drop ALL --security-opt no-new-privileges --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m \
    --log-driver json-file --log-opt max-size=5m --log-opt max-file=3 \
    --mount "type=bind,\"src=$csv_trial/offline.xml\",dst=/offline.xml,readonly" \
    -e DB_HOST=127.0.0.1 -e DB_PORT=5432 -e "DB_NAME=$database" -e "DB_USERNAME=$role" -e DB_PASSWORD \
    -e WORKDONE_OWNER_TOKEN -e SPRING_PROFILES_ACTIVE=production -e SPRING_MAIN_SOURCES=file:/offline.xml \
    -e SPRING_AI_VECTORSTORE_PGVECTOR_REMOVEXISTINGVECTORSTORETABLE=false \
    -e WORKDONE_INGESTION_CRON=- -e WORKDONE_DIGEST_CRON=- -e WORKDONE_SEMANTIC_ENABLED=false \
    -e DISCORD_INSTANT_ENABLED=false -e DISCORD_DIGEST_ENABLED=false -e WORKDONE_OFFER_AI_MAX_ATTEMPTS=0 \
    -e LOGGING_LEVEL_ORG_FLYWAYDB=INFO -e LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_BEANS_FACTORY_XML=DEBUG "$app_image")
printf '%s\n' "$app" > "$trial/app.id"
guard "$app" "$app_image" "container:$pg" 671088640 1000000000 "bind $trial/offline.xml /offline.xml false"
backend_start=$(clock_seconds)
d start "$app" >/dev/null
wait_ready "$app" app_ready
printf 'startup_seconds=%s\n' "$(($(clock_seconds) - backend_start))" | tee -a "$trial/timing"
d logs "$app" > "$trial/backend.log" 2>&1
awk '
    /Successfully validated 18 migrations/ {flyway=1}
    /Loaded 1 bean definitions from .*offline.xml/ {xml=1}
    / ERROR |Ingestion completed=|Discord digest/ {bad=1}
    END {exit(bad || !flyway || !xml)}
' "$trial/backend.log" || fail 'Missing Flyway V18 or scheduler evidence, or unexpected backend activity'
pass health-and-startup

phase=reads-and-authorization
offer=$(sql -c 'SELECT offer_id FROM offer_lifecycle ORDER BY current_revision_id LIMIT 1')
printf '%s\n' "$offer" | grep -Eq '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$' || fail 'No offer to read'
http 401 /api/admin/config/active
http 200 /api/admin/config/active
http 200 /api/profile/status
http 200 "/api/admin/assessments/$offer"
stop_own "$app" || fail 'Backend did not stop cleanly'
app=
snapshot after
check_host 1310720
pass reads-authorization-and-integrity
phase=shutdown
