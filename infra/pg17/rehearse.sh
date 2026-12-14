#!/bin/sh
set -eu
umask 077
export LC_ALL=C
unset reference_id stats_pid holder_pid resumed_id
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
here=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
image=pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966
mount_point=/var/lib/postgresql/data
trial_db=workdone_rehearsal
tab=$(printf '\t')

fail() { printf 'PG17: %s\n' "$*" >&2; exit 1; }
d() { docker --host=unix:///var/run/docker.sock "$@"; }
canonical() { (CDPATH= cd -P "$1" && pwd); }
identifier() {
    case "$1" in ''|*[!a-z0-9_]*|[0-9]*) fail 'Use an unquoted lowercase PostgreSQL identifier';; esac
    [ "${#1}" -le 63 ] || fail 'PostgreSQL identifier exceeds 63 characters'
}

source_sql() { d exec -i "$source_id" psql -X -v ON_ERROR_STOP=1 -Atq -F "$tab" -U "$role" -d "$database" "$@"; }
target_sql() { d exec -i "$target_id" psql -X -v ON_ERROR_STOP=1 -Atq -F "$tab" -U "$role" -d "$trial_db" "$@"; }
vector_sql() {
    d exec -i -e 'PGOPTIONS=-c statement_timeout=120s -c lock_timeout=2s' "$target_id" \
        psql -X -v ON_ERROR_STOP=1 -Atq -F "$tab" -U "$role" -d "$trial_db" "$@"
}

source_path() {
    mount=$(d inspect --format '{{range .Mounts}}{{println .Destination .Source}}{{end}}' "$source_id" |
        awk -v target="$1 " 'index($0, target) == 1 {print substr($0, length(target) + 1)}')
    [ -n "$mount" ] || fail 'Expected a direct Docker mount at the live data_directory'
    readlink -f "$mount" || fail 'Cannot resolve the live PGDATA on the Docker host'
}

safe_path() {
    # Compare physical identities too, in case the NAS exposes the same share at two paths.
    production_inode=$(stat -c '%d:%i' "$source_data") || fail 'Cannot stat source PGDATA'
    ancestor=$1
    while [ "$ancestor" != / ]; do
        ancestor_inode=$(stat -c '%d:%i' "$ancestor") || fail "Cannot stat $ancestor"
        if [ "$ancestor_inode" = "$production_inode" ] || [ -e "$ancestor/PG_VERSION" ] || [ -L "$ancestor/PG_VERSION" ]; then
            fail "Rehearsal path is inside PGDATA: $ancestor"
        fi
        ancestor=$(dirname "$ancestor")
    done
}

free_kib() { df -Pk "$1" | awk 'END { print $4 }'; }

tool_container() {
    # Override the image's declared PGDATA volume for one-shot utilities.
    d run --rm --pull never --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
        --tmpfs "$mount_point:ro,noexec,nosuid,nodev,size=1m" "$@"
}

generate_password() {
    if command -v od >/dev/null 2>&1; then
        random_bytes=$(od -An -N32 -tx1 /dev/urandom) || fail 'Could not read random bytes with od'
    else
        random_bytes=$(tool_container --entrypoint od "$image" -An -N32 -tx1 /dev/urandom) \
            || fail 'Could not read random bytes with od in the local PG17 image'
    fi
    password=$(printf '%s' "$random_bytes" | tr -d ' \n')
    printf '%s\n' "$password" | grep -Eq '^[0-9a-f]{64}$' || fail 'Could not generate the rehearsal password'
    printf '%s' "$password" > "$run/password"
}

create_snapshot_pipe() {
    mkdir "$run/snapshot"
    if command -v mkfifo >/dev/null 2>&1; then
        mkfifo -m 600 "$run/snapshot/pipe"
    else
        # Docker parses --mount as CSV. Quote the entire src field.
        mount_source=$(printf '%s' "$run/snapshot" | sed 's/"/""/g')
        snapshot_mount="type=bind,\"src=$mount_source\",dst=/snapshot"
        security_options=$(d info --format '{{range .SecurityOptions}}{{println .}}{{end}}')
        case "$security_options" in
            *name=rootless*|*name=userns*)
                # Read the mapped owner from inside the container's user namespace.
                tool_user=$(tool_container --mount "$snapshot_mount,readonly" \
                    --entrypoint stat "$image" -c '%u:%g' /snapshot)
                ;;
            *) tool_user=$(id -u):$(id -g) ;;
        esac
        tool_container --user "$tool_user" --mount "$snapshot_mount" \
            --entrypoint mkfifo "$image" -m 600 /snapshot/pipe
    fi
    [ -p "$run/snapshot/pipe" ] || fail 'Could not create the snapshot FIFO on the host'
}

space_check() {
    size=$(cat "$run/source.bytes")
    free=$(free_kib "$run")
    case "$free" in ''|*[!0-9]*) fail 'Cannot read available disk space';; esac
    [ "$free" -ge "$((size / 256 + 1048576))" ] || fail 'Allow at least 4x database size plus 1 GiB free'
}

compose() {
    env -i PATH="$PATH" \
        REHEARSAL_POSTGRES_IMAGE="$image" REHEARSAL_PROJECT="$project" REHEARSAL_PGDATA="$run/pgdata" \
        REHEARSAL_ROLE="$role" REHEARSAL_PASSWORD="$(cat "$run/password")" \
        REHEARSAL_INITDB_ARGS="$(cat "$run/initdb.args")" \
        docker --host=unix:///var/run/docker.sock compose --project-name "$project" \
        --project-directory "$here" --env-file /dev/null -f "$here/compose.yml" "$@"
}

prepare() {
    source_id=$(d inspect --type container --format '{{.Id}}' "$1")
    database=$2
    role=$3
    identifier "$database"
    identifier "$role"
    case "$4" in /*) ;; *) fail 'Use an absolute rehearsal parent path';; esac
    parent=$(readlink -f "$4") || fail 'Cannot resolve the rehearsal parent directory'
    [ -d "$parent" ] || fail 'Rehearsal parent must be an existing directory'
    backend=$(d image inspect --format '{{.Id}}' "$5")
    [ "$(uname -m)" = x86_64 ] || fail 'The pinned images require an x86_64 host'
    daemon=$(d info --format '{{.OSType}}/{{.Architecture}}')
    case "$daemon" in linux/x86_64|linux/amd64) ;; *) fail "Unexpected Docker platform: $daemon";; esac
    d compose version >&2
    source_image=$(d inspect --format '{{.Image}}' "$source_id")
    for candidate in "$image" "$backend" "$source_image"; do
        [ "$(d image inspect --format '{{.Os}}/{{.Architecture}}' "$candidate")" = linux/amd64 ] \
            || fail "Expected a local linux/amd64 image: $candidate"
    done
    version_num=$(source_sql -c 'SHOW server_version_num')
    case "$version_num" in 15[0-9][0-9][0-9][0-9]) ;; *) fail "Expected PostgreSQL 15, observed $version_num";; esac
    location=$(source_sql -c 'SHOW data_directory')
    source_data=$(source_path "$location")
    [ "$(d exec "$source_id" cat "$location/PG_VERSION")" = 15 ] || fail 'Mounted source PG_VERSION must be 15'
    safe_path "$parent"

    # No relocation or role/ACL replay is attempted by the rehearsal.
    [ "$(source_sql -c "SELECT count(*) FROM pg_tablespace WHERE spcname NOT IN ('pg_default','pg_global')")" = 0 ] \
        || fail 'Custom tablespaces require a separate migration plan'
    source_sql -f - < "$here/extensions.sql"
    [ "$(source_sql -c "SELECT count(*) FROM pg_namespace WHERE nspname NOT IN ('public','information_schema') AND nspname !~ '^pg_'")" = 0 ] \
        || fail 'Non-public schemas require a separate migration plan'
    [ "$(source_sql -c "SELECT count(*) FROM public.flyway_schema_history WHERE success AND version IS NOT NULL")" -gt 0 ] \
        || fail 'Successful Flyway history is required'
    [ "$(source_sql -c 'SELECT count(*) FROM public.flyway_schema_history WHERE NOT success')" = 0 ] \
        || fail 'Resolve failed Flyway entries before the rehearsal'
    [ "$(source_sql -c "SELECT count(*) FROM pg_authid WHERE rolname=current_user AND rolsuper")" = 1 ] \
        || fail 'Use the source cluster role that owns the WorkDone installation'

    locale=$(source_sql -c "SELECT pg_encoding_to_char(encoding),datcollate,datctype,datlocprovider FROM pg_database WHERE datname=current_database()")
    IFS="$tab" read -r encoding collate ctype provider <<EOF_LOCALE
$locale
EOF_LOCALE
    [ "$provider" = c ] || fail 'Non-libc database locale requires a separate initialization plan'
    for value in "$encoding" "$collate" "$ctype"; do
        case "$value" in ''|*[!a-zA-Z0-9_.@-]*) fail 'Unsupported encoding or locale spelling';; esac
    done
    probe=$(d run --rm --pull never --network none --read-only --entrypoint sh "$image" -ec '
        postgres --version
        share=$(pg_config --sharedir)
        lib=$(pg_config --pkglibdir)
        for extension in plpgsql uuid-ossp vector hstore; do
            control="$share/extension/$extension.control"
            for file in "$control" "$lib/$extension.so"; do
                if [ ! -r "$file" ]; then
                    echo "PG17: Missing target extension file $file" >&2
                    exit 1
                fi
            done
            version=$(grep -E "^default_version[[:space:]]*=" "$control") || {
                echo "PG17: Missing default_version in $control" >&2
                exit 1
            }
            printf "%s:" "$extension"
            printf "%s\n" "$version" | grep -Eo "[0-9]+([.][0-9]+)+"
        done
        for value in "$@"; do
            if ! error=$(LC_ALL="$value" locale charmap 2>&1 >/dev/null) || [ -n "$error" ]; then
                echo "PG17: Target locale $value is unavailable: $error" >&2
                exit 1
            fi
        done
    ' sh "$collate" "$ctype") || fail 'Target image probe failed'
    printf '%s\n' "$probe" | grep -Eq '^postgres \(PostgreSQL\) 17\.' || fail "Expected PostgreSQL 17 image, found $probe"
    for spec in plpgsql:1.0 uuid-ossp:1.1 vector:0.8.2 hstore:1.8; do
        printf '%s\n' "$probe" | grep -Fxq "$spec" \
            || fail "Expected target extension $spec, found $probe"
    done

    available=$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)
    [ "${available:-0}" -ge 1310720 ] || fail 'Require at least 1280 MiB of currently available host RAM'
    run=$(mktemp -d "$parent/workdone-pg17-XXXXXXXX")
    project=$(basename "$run" | tr '[:upper:]' '[:lower:]')
    printf '%s\n' "$source_id" "$database" "$role" "$source_data" "$location" "$project" "$backend" > "$run/run.conf"
    printf '%s\n' "--locale-provider=libc --encoding=$encoding --lc-collate=$collate --lc-ctype=$ctype" > "$run/initdb.args"
    generate_password
    source_sql -c 'SELECT pg_database_size(current_database())' > "$run/source.bytes"
    space_check
    {
        printf 'Source container %s\nSource PGDATA %s\nSource image %s\n' "$source_id" "$source_data" "$source_image"
        printf 'Target image %s\nBackend image %s\nDocker platform %s\n' "$image" "$backend" "$daemon"
        printf 'Host available KiB %s\nSource encoding, collation, ctype, provider: %s\n' "$available" "$locale"
        uname -m
        awk '/^MemTotal:|^SwapTotal:|^SwapFree:/ {print}' /proc/meminfo
        d info --format 'Docker CPUs: {{.NCPU}}; Docker memory bytes: {{.MemTotal}}; Docker storage: {{.DockerRootDir}}'
        printf '%s\n' "$probe"
        df -Pk "$source_data" "$run"
        source_sql -c 'SHOW server_version'
        source_sql -c 'SELECT extname, extversion FROM pg_extension ORDER BY extname'
        source_sql -c 'SELECT installed_rank, version, checksum, success FROM public.flyway_schema_history ORDER BY installed_rank'
        source_sql -c "SELECT datcollversion,pg_database_collation_actual_version(oid),pg_get_userbyid(datdba),datacl FROM pg_database WHERE datname=current_database()"
        source_sql -c "SELECT relname,pg_get_userbyid(relowner),relacl FROM pg_class WHERE relnamespace='public'::regnamespace AND relkind IN ('r','S') ORDER BY relname"
        source_sql -c "SELECT nspacl FROM pg_namespace WHERE nspname='public'; SELECT rolname FROM pg_roles WHERE rolname !~ '^pg_' ORDER BY rolname"
    } > "$run/preflight.log"
    : > "$run/preflight.ok"
    printf '%s\n' "$run"
}

load_run() {
    [ ! -L "$1" ] || fail 'Use the physical rehearsal directory'
    run=$(canonical "$1") || fail 'Cannot locate rehearsal directory'
    [ -f "$run/preflight.ok" ] && [ -f "$run/run.conf" ] || fail 'Missing completed preflight'
    case "$(basename "$run")" in workdone-pg17-????????) ;; *) fail 'Unexpected rehearsal directory name';; esac
    {
        read -r source_id
        read -r database
        read -r role
        read -r source_data
        read -r location
        read -r project
        read -r backend
    } < "$run/run.conf"
    identifier "$role"
    identifier "$database"
    [ "$project" = "$(basename "$run" | tr '[:upper:]' '[:lower:]')" ] || fail 'Invalid rehearsal project'
    [ "$source_data" = "$(source_path "$location")" ] || fail 'Source data mount differs from preflight'
    safe_path "$run"
    if [ "$command" = cancel ]; then return; fi
    mkdir "$run/.lock" || fail 'Session is in use. Inspect it before clearing a stale lock'
    trap finish 0
    trap 'exit 1' HUP INT TERM
}

finish() {
    if [ -n "${stats_pid:-}" ]; then kill "$stats_pid" 2>/dev/null || true; wait "$stats_pid" 2>/dev/null || true; fi
    if [ -n "${holder_pid:-}" ]; then exec 3>&-; wait "$holder_pid" 2>/dev/null || true; fi
    if [ -n "${resumed_id:-}" ]; then d stop -t 60 "$resumed_id" >&2 || true; fi
    if [ -n "${reference_id:-}" ]; then
        d rm -fv "$reference_id" >&2 || printf 'Could not remove temporary reference %s\n' "$reference_id" >&2
    fi
    rmdir "$run/.lock"
}

measure_start() {
    phase=$1
    shift
    started=$(date +%s)
    {
        printf 'started_utc=%s\n' "$(date -u +%FT%TZ)"
        df -Pk "$run"
    } > "$run/$phase.timing"
    (
        while :; do
            date -u +%FT%TZ
            awk '/^cpu / {print}' /proc/stat
            awk '/^MemAvailable:|^SwapFree:/ {print}' /proc/meminfo
            for container do
                if [ "$(d inspect --type container --format '{{.State.Running}}' "$container" 2>/dev/null)" = true ]; then
                    d stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}} {{.BlockIO}}' "$container" || true
                fi
            done
            df -Pk "$source_data" "$run"
            sleep 3
        done
    ) > "$run/$phase.samples" 2>&1 &
    stats_pid=$!
}

measure_end() {
    kill "$stats_pid" 2>/dev/null || true
    wait "$stats_pid" 2>/dev/null || true
    unset stats_pid
    {
        printf 'elapsed_seconds=%s\n' "$(($(date +%s) - started))"
        df -Pk "$run"
    } >> "$run/$phase.timing"
}

write_snapshot() {
    client=$1
    output=$2
    snapshot=${3:-}
    (
        printf 'BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;\n'
        if [ -n "$snapshot" ]; then printf "SET TRANSACTION SNAPSHOT '%s';\n" "$snapshot"; fi
        cat "$here/extensions.sql" "$here/snapshot.sql"
        printf 'COMMIT;\n'
    ) | "$client" > "$output"
}

backup() {
    [ ! -e "$run/backup.started" ] || fail 'Start a new session for another backup'
    [ "$(source_sql -c 'SHOW data_directory')" = "$location" ] || fail 'Source PGDATA changed'
    [ "$(source_sql -c 'SHOW server_version_num' | cut -c1-2)" = 15 ] || fail 'Source major changed'
    source_sql -c 'SELECT pg_database_size(current_database())' > "$run/source.bytes"
    space_check
    : > "$run/backup.started"
    measure_start backup "$source_id"
    create_snapshot_pipe
    source_sql < "$run/snapshot/pipe" > "$run/snapshot.id" 2> "$run/snapshot.log" &
    holder_pid=$!
    exec 3> "$run/snapshot/pipe"
    printf 'BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY; SELECT pg_export_snapshot();\n' >&3
    for attempt in 1 2 3 4 5 6 7 8 9 10; do
        [ ! -s "$run/snapshot.id" ] || break
        sleep 1
    done
    snapshot=$(cat "$run/snapshot.id")
    printf '%s\n' "$snapshot" | grep -Eq '^[0-9A-Fa-f]+-[0-9A-Fa-f]+-[0-9]+$' || fail 'Cannot export source snapshot'
    d exec "$source_id" pg_dump -Fc --lock-wait-timeout=5s --snapshot="$snapshot" -U "$role" -d "$database" \
        > "$run/workdone.dump" 2> "$run/backup.log" 3>&-
    write_snapshot source_sql "$run/source.tsv" "$snapshot" 3>&-
    printf 'COMMIT;\n' >&3
    exec 3>&-
    wait "$holder_pid"
    unset holder_pid
    rm "$run/snapshot/pipe"
    rmdir "$run/snapshot"
    test -s "$run/workdone.dump"
    (cd "$run" && sha256sum workdone.dump > workdone.dump.sha256)
    measure_end
    verify_archive
    : > "$run/backup.ok"
}

check_checksum() {
    [ "$(wc -l < "$run/workdone.dump.sha256")" -eq 1 ] \
        && grep -Eq '^[0-9a-f]{64}  workdone[.]dump$' "$run/workdone.dump.sha256" \
        || fail 'Unexpected checksum manifest'
    (cd "$run" && sha256sum -c workdone.dump.sha256) >&2
}

verify_archive() {
    check_checksum
    toc=${1:-$run/archive.toc}
    d run --rm -i --pull never --network none --read-only --entrypoint pg_restore "$image" --list \
        < "$run/workdone.dump" > "$toc"
    grep -Eq '[[:space:]]TABLE DATA public flyway_schema_history ' "$toc" \
        || fail 'Archive is missing Flyway history'
}


check_target() {
    target_id=$(cat "$run/target.id")
    case "$target_id" in ''|*[!0-9a-f]*) fail 'Invalid target container ID';; esac
    [ "${#target_id}" -ge 12 ] || fail 'Incomplete target container ID'
    target_id=$(d inspect --type container --format '{{.Id}}' "$target_id")
    [ "$target_id" != "$source_id" ] || fail 'The production container cannot be the target'
    labels=$(d inspect --format '{{index .Config.Labels "com.workdone.pg17.rehearsal"}}/{{index .Config.Labels "com.docker.compose.project"}}' "$target_id")
    [ "$labels" = "$project/$project" ] || fail 'Target container identity mismatch'
    expected_image=$(d image inspect --format '{{.Id}}' "$image")
    [ "$(d inspect --format '{{.Image}}' "$target_id")" = "$expected_image" ] || fail 'Unexpected target image'
    isolation=$(d inspect --format '{{.HostConfig.NetworkMode}}/{{len .HostConfig.PortBindings}}' "$target_id")
    [ "$isolation" = none/0 ] || fail 'Target must use network none and publish zero ports'
    mounts=$(d inspect --format '{{range .Mounts}}{{println .Type .Source .Destination .RW}}{{end}}' "$target_id")
    [ "$mounts" = "bind $run/pgdata $mount_point true" ] || fail 'Unexpected target mount'
    [ ! -L "$run/pgdata" ] && [ "$(readlink -f "$run/pgdata")" = "$run/pgdata" ] \
        || fail 'Target PGDATA must be the physical directory created for the rehearsal'
    [ "$(stat -c '%d:%i' "$run/pgdata")" = "$(cat "$run/target.inode")" ] \
        && [ "$(stat -c '%d:%i' "$run/pgdata")" != "$(stat -c '%d:%i' "$source_data")" ] \
        || fail 'Target PGDATA identity changed'
}

target_validate() {
    version=$(target_sql -c 'SHOW server_version_num')
    case "$version" in 17[0-9][0-9][0-9][0-9]) ;; *) fail "Expected target major 17, observed $version";; esac
    [ "$(target_sql -c 'SHOW data_directory')" = "$mount_point" ] || fail 'Unexpected target data_directory'
    [ "$(target_sql -c "SELECT extversion FROM pg_extension WHERE extname='vector'")" = 0.8.2 ] \
        || fail 'Expected restored pgvector 0.8.2'
    target_sql -f - < "$here/validate.sql"
}

wait_for_database() {
    for attempt in $(seq 1 120); do
        if d exec "$1" pg_isready -q -h 127.0.0.1 -U "$role" -d "$trial_db"; then return; fi
        sleep 2
    done
    fail 'Rehearsal database did not become ready'
}

restore() {
    [ -f "$run/backup.ok" ] || fail 'Run backup first'
    [ ! -e "$run/pgdata" ] && [ ! -L "$run/pgdata" ] && [ ! -e "$run/target.id" ] \
        || fail 'Target already exists. Use a fresh session'
    [ -z "$(d ps -aq --filter "label=com.docker.compose.project=$project")" ] || fail 'Compose project is already in use'
    space_check
    verify_archive
    mkdir "$run/pgdata"
    safe_path "$run/pgdata"
    stat -c '%d:%i' "$run/pgdata" > "$run/target.inode"
    compose create --pull never postgres-workdone >&2
    compose ps -aq postgres-workdone > "$run/target.id"
    check_target
    [ -z "$(ls -A "$run/pgdata")" ] || fail 'Target PGDATA must start empty'
    measure_start restore "$target_id"
    d start "$target_id" >&2
    wait_for_database "$target_id"
    [ "$(target_sql -c "SELECT count(*) FROM pg_class WHERE relnamespace='public'::regnamespace")" = 0 ] \
        || fail 'Target database is not empty'
    d exec -i "$target_id" pg_restore --exit-on-error --single-transaction --no-owner --no-acl \
        -U "$role" -d "$trial_db" < "$run/workdone.dump" > "$run/restore.log" 2>&1
    measure_end
    target_validate > "$run/restored.validation"
    write_snapshot target_sql "$run/restored.tsv"
    if ! diff -u "$run/source.tsv" "$run/restored.tsv" > "$run/restore.diff"; then
        fail "Restore comparison differs. Review $run/restore.diff before proceeding"
    fi
    : > "$run/restore.ok"
}

migrate() {
    [ -f "$run/restore.ok" ] || fail 'Complete the restore comparison first'
    [ ! -e "$run/migrate.started" ] || fail 'Flyway has already been attempted in this session'
    check_target
    write_snapshot target_sql "$run/before-flyway.tsv"
    cmp -s "$run/restored.tsv" "$run/before-flyway.tsv" || fail 'Restored data changed before Flyway'
    : > "$run/migrate.started"
    measure_start flyway "$target_id" "$project-flyway"
    REHEARSAL_ROLE=$role REHEARSAL_PASSWORD=$(cat "$run/password") \
        d run --name "$project-flyway" --rm --pull never --network "container:$target_id" --read-only \
        --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m --cap-drop ALL --security-opt no-new-privileges \
        --memory=640m --memory-swap=640m --cpus=1 --entrypoint java \
        -e REHEARSAL_ROLE -e REHEARSAL_PASSWORD "$backend" -Xms64m -Xmx320m -XX:ActiveProcessorCount=1 \
        -Dloader.main=com.workdone.backend.maintenance.RehearsalFlyway -cp /app/app.jar \
        org.springframework.boot.loader.launch.PropertiesLauncher > "$run/flyway.log" 2>&1
    measure_end
    target_validate > "$run/migrated.validation"
    write_snapshot target_sql "$run/migrated.tsv"
    awk -F '\t' '$1 == "flyway" {print}' "$run/before-flyway.tsv" > "$run/flyway-before.tsv"
    while IFS= read -r row; do
        grep -Fxq "$row" "$run/migrated.tsv" || fail 'An existing Flyway history entry changed'
    done < "$run/flyway-before.tsv"
    status=0
    diff -u "$run/before-flyway.tsv" "$run/migrated.tsv" > "$run/flyway.diff" || status=$?
    [ "$status" -le 1 ] || fail 'Could not compare data after Flyway'
    : > "$run/flyway.verified"
    printf 'Review %s and %s for acceptance.\n' "$run/flyway.diff" "$run/migrated.validation"
}

vector_resources() {
    space_check
    available=$(awk '/^MemAvailable:/ {print $2}' /proc/meminfo)
    [ "${available:-0}" -ge 1310720 ] || fail 'Require at least 1280 MiB of currently available host RAM'
}

vector_report() {
    vector_resources
    report=$(mktemp -d "$run/vectors-$1-XXXXXXXX")
    printf 'Vector report: %s\n' "$report" >&2
    (
        cd "$here"
        sha256sum rehearse.sh vector-inventory.sql vector-acceptance.sql
    ) > "$report/scripts.sha256"
    cat "$run/workdone.dump.sha256" > "$report/archive.sha256"
    printf 'command=%s\nstarted_utc=%s\n' "$command" "$(date -u +%FT%TZ)" > "$report/config"
}

inventory() {
    d inspect --format 'id={{.Id}} image={{.Image}} cpus={{.HostConfig.NanoCpus}} memory={{.HostConfig.Memory}} restarts={{.RestartCount}}' \
        "$target_id" >> "$report/config"
    vector_sql -f - < "$here/vector-inventory.sql" > "$report/inventory.tsv"
}

check_stopped() {
    [ -f "$run/flyway.verified" ] && [ -s "$run/migrated.tsv" ] || fail 'Complete the Flyway rehearsal first'
    check_target
    [ "$(d inspect --format '{{.State.Status}}' "$target_id")" = exited ] || fail 'Expected a stopped rehearsal'
    running=$(d ps -q --no-trunc)
    for container in $running; do
        paths=$(d inspect --format '{{range .Mounts}}{{println .Source}}{{end}}' "$container")
        while IFS= read -r path; do
            [ -n "$path" ] || continue
            if [ "$path" = "$run/pgdata" ] || [ "$(stat -c '%d:%i' "$path" 2>/dev/null)" = "$(cat "$run/target.inode")" ]; then
                fail 'Rehearsal PGDATA already mounted'
            fi
        done <<EOF_MOUNTS
$paths
EOF_MOUNTS
    done
    check_checksum
    # Sprawdzenie wewnątrz przestrzeni UID Dockera także na QTS bez dostępu hosta do PGDATA.
    [ "$(d run --rm --pull never --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
        --user postgres --volumes-from "$target_id:ro" \
        --entrypoint cat "$image" "$mount_point/PG_VERSION")" = 17 ] || fail 'Expected existing PGDATA 17'
}

resume() {
    check_stopped
    vector_report inventory
    resumed_id=$target_id
    d start "$target_id" >&2
    wait_for_database "$target_id"
    check_target
    [ "$(target_sql -c 'SHOW data_directory')" = "$mount_point" ] || fail 'Unexpected target data_directory'
    measure_start "$(basename "$report")/postgres" "$target_id"
    write_snapshot vector_sql "$report/resumed.tsv"
    cmp -s "$run/migrated.tsv" "$report/resumed.tsv" || fail 'PG17 snapshot differs from migrated.tsv'
    inventory
    measure_end
    unset resumed_id
    printf '%s\n' "$report"
}

cancel_vectors() {
    check_target
    if [ "$(d inspect --format '{{.State.Running}}' "$target_id")" = false ]; then
        target_id=$(d ps -q --no-trunc --filter "label=com.workdone.vector.reference=$project")
        [ "$target_id" != "$source_id" ] && [ "$(d inspect --format '{{.Name}}/{{.HostConfig.NetworkMode}}' "$target_id")" = "/$project-vector-reference/none" ] \
            || fail 'No isolated reference running'
    fi
    target_sql -v app="wd-vectors-$project" -f - <<'SQL'
SELECT pg_cancel_backend(pid) FROM pg_stat_activity
WHERE datname = current_database() AND usename = current_user AND application_name = :'app'
    AND state = 'active' AND pid <> pg_backend_pid();
SQL
}

measure_vectors() {
    vector_resources
    inventory
    printf 'stage=%s ef=%s iteration=%s limit=%s multiplier=%s offset=%s budget=%s\n' \
        "$stage" "$2" "$iteration" "$scan_limit" "$multiplier" "$offset" "$budget" >> "$report/config"
    if [ -n "$sample" ]; then printf '%s\n' "$sample" | tr ',' '\n' > "$report/ids"; fi
    measure_start "$(basename "$report")/postgres" "$target_id"
    if ! d exec -i -e PGAPPNAME="wd-vectors-$project" "$target_id" psql -X -v ON_ERROR_STOP=1 -Atq \
            -U "$role" -d "$trial_db" -v expected_pg="$1" -v stage="$stage" -v ef_search="$2" \
            -v iteration="$iteration" -v scan_limit="$scan_limit" -v memory_multiplier="$multiplier" \
            -v start_at="$offset" -v sample="$sample" -v budget="$budget" -f - \
            < "$here/vector-acceptance.sql" > "$report/queries.log" 2>&1; then
        fail "Vector measurement failed. Review $report/queries.log"
    fi
    measure_end
    if [ "$stage" = survey ]; then
        sed -n 's/^.*NOTICE:  survey //p' "$report/queries.log" > "$report/survey.tsv"
        test -s "$report/survey.tsv" || fail 'Missing survey'
    else
        sed -n 's/^.*NOTICE:  baseline //p' "$report/queries.log" > "$report/baseline.tsv"
        test -s "$report/baseline.tsv" && grep -q 'NOTICE:  summary ' "$report/queries.log" || fail 'Incomplete measurement'
    fi
    d inspect --format 'oom={{.State.OOMKilled}} restarts={{.RestartCount}}' "$target_id" >> "$report/config"
    : > "$report/measurement.ok"
    printf '%s\n' "$report"
}

read_sample() {
    [ "$1" != - ] || return 0
    sample=$(awk '
        length($0) != 32 || /[^0-9a-f]/ || seen[$0]++ || NR > 48 {exit 1}
        {printf "%s%s", NR == 1 ? "" : ",", $0}
        END {if (!NR) exit 1}' "$1") || fail 'Expected 1..48 distinct cache IDs'
}

probe_ef() {
    case "$1" in 40|100|200|400|800|1000) ;; *) fail 'Unsupported diagnostic ef_search';; esac
}

vectors() {
    [ -f "$run/flyway.verified" ] || fail 'Complete the Flyway rehearsal first'
    check_target
    [ "$(d inspect --format '{{.State.Running}}' "$target_id")" = true ] || fail 'Resume verified PG17 first'
    ef=200
    case "$command" in
        vectors) read_sample "${2:--}" ;;
        survey)
            stage=survey
            budget=45s
            offset=$2
            case "$offset" in ''|*[!0-9]*) fail 'Expected a non-negative offset';; esac
            [ "${#offset}" -le 6 ] || fail 'Offset out of range'
            ;;
        probe)
            stage=probe
            budget=120s
            ef=$2
            probe_ef "$ef"
            iteration=$3
            read_sample "${4:--}"
            case "$iteration:$#" in
                off:3|off:4|strict_order:3|strict_order:4|relaxed_order:3|relaxed_order:4) ;;
                strict_order:6|relaxed_order:6)
                    scan_limit=$5
                    multiplier=$6
                    case "$scan_limit" in 1000|5000|20000|40000) ;; *) fail 'Unsupported scan limit';; esac
                    case "$multiplier" in 1|2) ;; *) fail 'Unsupported scan memory multiplier';; esac
                    ;;
                *) fail 'Expected off, strict_order or relaxed_order [IDS|- [LIMIT MULTIPLIER]]';;
            esac
            ;;
    esac
    vector_report pg17
    measure_vectors 170010 "$ef"
}

vectors_reference() {
    check_target
    [ -f "$run/restore.ok" ] || fail 'Complete the restore comparison first'
    [ "$(d inspect --format '{{.State.Running}}' "$target_id")" = false ] || fail 'Stop rehearsal PG17 before starting the PG15 reference'
    ef=$2
    reference_pg=150004
    reference_image=$(d inspect --format '{{.Image}}' "$source_id")
    case "$command" in
        vectors-reference)
            case "$ef" in ''|*[!0-9]*) fail 'Expected a numeric PG15 ef_search';; esac
            [ "${#ef}" -le 4 ] && [ "$ef" -ge 1 ] && [ "$ef" -le 1000 ] || fail 'PG15 ef_search must be between 1 and 1000'
            read_sample "${3:--}"
            ;;
        probe-reference)
            stage=probe
            budget=120s
            probe_ef "$ef"
            if [ "$3" != - ]; then probe_ef "$3"; fi
            read_sample "${4:--}"
            ;;
        probe-rebuild)
            stage=rebuild
            budget=120s
            probe_ef "$ef"
            case "$3:$4" in 16:64|16:128|24:128) ;; *) fail 'Unsupported HNSW build parameters';; esac
            read_sample "${5:--}"
            reference_pg=170010
            reference_image=$image
            ;;
    esac
    vector_report "$stage-copy"
    verify_archive "$report/archive.toc"

    # Wyłącznie nowy kontener z anonimowym wolumenem, bez sieci ani bind mountów.
    reference_id=$(POSTGRES_PASSWORD=$(cat "$run/password") d create --pull never --network none \
        --name "$project-vector-reference" --label "com.workdone.vector.reference=$project" \
        --memory=384m --cpus=0.75 --mount "type=volume,destination=$mount_point" \
        -e PGDATA="$mount_point" -e POSTGRES_DB="$trial_db" -e POSTGRES_USER="$role" -e POSTGRES_PASSWORD \
        -e POSTGRES_INITDB_ARGS="$(cat "$run/initdb.args")" "$reference_image" postgres \
        -c max_connections=20 -c shared_buffers=64MB -c work_mem=4MB -c maintenance_work_mem=32MB \
        -c log_min_error_statement=panic -c log_error_verbosity=terse)
    target_id=$reference_id
    [ "$(d inspect --format '{{.HostConfig.NetworkMode}}/{{len .HostConfig.PortBindings}}' "$target_id")" = none/0 ] \
        || fail 'Reference must use network none and publish zero ports'
    mounts=$(d inspect --format '{{range .Mounts}}{{println .Type .Destination .RW}}{{end}}' "$target_id")
    [ "$mounts" = "volume $mount_point true" ] || fail 'Unexpected reference mount'
    measure_start "$(basename "$report")/setup" "$target_id"
    d start "$target_id" >&2
    wait_for_database "$target_id"
    [ "$(target_sql -c 'SHOW server_version_num')" = "$reference_pg" ] || fail 'Unexpected reference version'
    d exec -i -e 'PGOPTIONS=-c statement_timeout=180s -c lock_timeout=2s' "$target_id" \
        pg_restore --exit-on-error --single-transaction --no-owner --no-acl \
        -U "$role" -d "$trial_db" < "$run/workdone.dump" > "$report/restore.log" 2>&1
    write_snapshot vector_sql "$report/restored.tsv"
    cmp -s "$run/source.tsv" "$report/restored.tsv" || fail "Reference differs from $run/source.tsv"
    if [ "$stage" = rebuild ]; then
        # Odbudowa tylko na świeżej kopii schematu źródłowego. Błąd cofa całą transakcję.
        vector_sql -c "BEGIN;
            SET LOCAL max_parallel_maintenance_workers=0;
            DROP INDEX public.spring_ai_vector_index;
            CREATE INDEX spring_ai_vector_index ON public.vector_store USING hnsw (embedding vector_cosine_ops)
                WITH (m=$3, ef_construction=$4); COMMIT;"
    fi
    vector_sql -c 'ANALYZE public.vector_store, public.embedding_cache'
    measure_end
    measure_vectors "$reference_pg" "$ef"
    if [ "$stage" = probe ] && [ "$3" != - ]; then
        vector_report pg15
        measure_vectors "$reference_pg" "$3"
    fi
}

command=${1:-}
[ "$#" -gt 0 ] && shift
stage=full
iteration=off
scan_limit=20000
multiplier=1
sample=
offset=0
budget=8min
case "$command:$#" in
    accept-check:1|accept-run:1)
        load_run "$1"
        . "$here/accept.sh"
        acceptance
        ;;
    prepare:5) prepare "$@" ;;
    backup:1|verify:1|restore:1|migrate:1|size:1|stop:1|resume:1|cancel:1)
        load_run "$1"
        case "$command" in
            verify) verify_archive ;;
            cancel) cancel_vectors ;;
            size) check_target; d exec --user postgres "$target_id" du -sk "$mount_point" ;;
            stop) check_target; d stop -t 60 "$target_id" ;;
            *) "$command" ;;
        esac
        ;;
    vectors:1|vectors:2|survey:2|probe:3|probe:4|probe:6)
        load_run "$1"
        vectors "$@"
        ;;
    vectors-reference:2|vectors-reference:3|probe-reference:3|probe-reference:4|probe-rebuild:4|probe-rebuild:5)
        load_run "$1"
        vectors_reference "$@"
        ;;
    *) fail 'Usage: rehearse.sh prepare SOURCE_CONTAINER DB_NAME DB_ROLE EXISTING_PARENT LOCAL_BACKEND_IMAGE | {backup|verify|restore|migrate|size|stop|resume|cancel|accept-check|accept-run} SESSION_DIR | {vectors|vectors-reference|survey|probe|probe-reference|probe-rebuild} SESSION_DIR [options: see infra/pg17/README.md]' ;;
esac
