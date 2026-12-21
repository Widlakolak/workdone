# Sourced only by rehearse.sh after load_run and the session lock.
app_image=ghcr.io/widlakolak/workdone/backend@sha256:9739d6e8d2c05010bd6074baed441561ff395bd6965e841ca87d11d5357fc6b8
app_id=sha256:78d3c8f6d5e7b8249322b07661626620766342caeca2133774acca7d5cf86d89
revision=be75e31a13e8ab82c9df5d7bb0dbb9ccbf602c03
flyway_version=24
xml_hash=e5bcd4928f7a0a1ba4be293f136a30f217d636a4ef3040419d701bbf22ae4a05
label=com.workdone.pg17.acceptance
unset app pg copier watcher trial
inspect() { d inspect --type container --format "$2" "$1"; }

check_image() {
    actual=$(d image inspect --format '{{.Id}}/{{.Os}}/{{.Architecture}}/{{index .Config.Labels "org.opencontainers.image.revision"}}' "$app_image")
    [ "$actual" = "$app_id/linux/amd64/$revision" ] || fail 'Wrong backend ID/platform/revision'
    [ "$backend" = "$app_id" ] || fail 'Check which backend migrated this session'
    [ "$(sha256sum "$here/no-scheduling.xml" | cut -d ' ' -f1)" = "$xml_hash" ] || fail 'Unexpected scheduler XML'
}

resource_page_size() {
    # Some QTS installations lack getconf. The shell's stack uses base pages.
    page_bytes=$(getconf PAGESIZE 2>/dev/null) ||
        page_bytes=$(awk '/^[[:xdigit:]]+-[[:xdigit:]]+ / {stack=($NF=="[stack]")}
            stack && $1=="KernelPageSize:" && $2 ~ /^[1-9][0-9]*$/ && $3=="kB" && NF==3 {
                print $2*1024
            }' "/proc/$$/smaps") || return 1
    case "$page_bytes" in
        1024|2048|4096|8192|16384|32768|65536) page_kib=$((page_bytes / 1024)) ;;
        *) return 1 ;;
    esac
}

parse_resource_sample() {
    # Keep counters exact in awk and reject missing, duplicate or malformed fields.
    awk '
        function uint(s) {return s ~ /^(0|[1-9][0-9]*)$/ && length(s)<=15}
        FILENAME==ARGV[1] && $1 ~ /^(MemAvailable:|SwapTotal:|SwapFree:)$/ {
            if (++seen[$1]!=1 || NF!=3 || !uint($2) || $3!="kB") bad=1
            mem[$1]=$2+0
        }
        FILENAME==ARGV[2] && $1 ~ /^(pswpin|pswpout)$/ {
            if (++seen[$1]!=1 || NF!=2 || !uint($2)) bad=1
            pages[$1]=$2+0
        }
        FILENAME==ARGV[3] {
            if (++clocks!=1 || NF!=2 || split($1, t, "[.]")!=2 ||
                !uint(t[1]) || length(t[1])>13 || t[2] !~ /^[0-9][0-9]$/) bad=1
        }
        END {
            ram=mem["MemAvailable:"]; total=mem["SwapTotal:"]; free=mem["SwapFree:"]
            if (bad || !seen["MemAvailable:"] || !seen["SwapTotal:"] || !seen["SwapFree:"] ||
                !seen["pswpin"] || !seen["pswpout"] || clocks!=1 || free>total) exit 1
            printf "%.0f %.0f %.0f %.0f %.0f %.0f %.0f\n", ram, total, free, total-free,
                pages["pswpin"], pages["pswpout"], t[1]*100+t[2]
        }' "$@"
}

read_resource_sample() {
    values=$(parse_resource_sample /proc/meminfo /proc/vmstat /proc/uptime) || return 1
    read -r mem_available swap_total swap_free swap_used swap_in swap_out uptime_cs <<EOF_RESOURCES
$values
EOF_RESOURCES
}

resource_baseline() {
    resource_failure=invalid-resource-sample
    resource_page_size && read_resource_sample || return 1
    if [ "$mem_available" -lt 2359296 ]; then resource_failure=insufficient-memory; return 1; fi
    if [ "$swap_used" -gt 4096 ]; then resource_failure=excessive-initial-swap; return 1; fi
    initial_swap=$swap_used
    initial_total=$swap_total
    initial_uptime=$uptime_cs
    previous_uptime=$uptime_cs
    previous_in=$swap_in
    previous_out=$swap_out
    previous_activity=0
}

write_resource_sample() {
    sample_utc=$(date -u +%FT%TZ) && awk '/^cpu / {print; n++} END {exit (n!=1)}' /proc/stat &&
        printf '%s uptime_cs=%s MemAvailable=%s SwapTotal=%s SwapFree=%s SwapUsed=%s initial_swap=%s pswpin=%s pswpout=%s page_kib=%s\n' \
            "$sample_utc" "$uptime_cs" "$mem_available" "$swap_total" "$swap_free" "$swap_used" \
            "$initial_swap" "$swap_in" "$swap_out" "$page_kib"
}

preflight_accept() {
    check_stopped
    check_image
    [ "$(inspect "$target_id" '{{.State.ExitCode}}/{{.State.OOMKilled}}')" = 0/false ] || fail 'Unclean rehearsal exit'
    [ -s "$run/source.tsv" ] && [ -f "$run/backup.ok" ] && [ -f "$run/restore.ok" ] &&
        cmp -s "$run/source.tsv" "$run/restored.tsv" && cmp -s "$run/restored.tsv" "$run/before-flyway.tsv" ||
        fail 'Missing or inconsistent restore snapshots'
    grep -Eq '^[0-9a-f]{64}$' "$run/password" || fail 'Invalid rehearsal credential'
    awk -F '\t' -v version="$flyway_version" \
        '$1=="flyway" {n++; if ($2!=n || $3!=n || $5!="t") exit 1} END {if(n!=version) exit 1}' "$run/migrated.tsv" ||
        fail "Expected verified V$flyway_version snapshot"
    d run --rm --pull never --network none --read-only --cap-drop ALL --security-opt no-new-privileges \
        --user postgres --volumes-from "$target_id:ro" --entrypoint sh "$image" -ec '
        cd "$PGDATA"
        test ! -e postmaster.pid
        test -z "$(find . -type l -print -quit)"
        LC_ALL=C pg_controldata | grep -Eq "^Database cluster state: +shut down$"
    ' || fail 'Cold copy requires a cleanly stopped, self-contained PGDATA'
    space_check
    if ! resource_baseline; then
        printf 'FAIL %s\n' "$resource_failure" >&2
        exit 1
    fi
}

# Only IDs returned by our own docker create. Never stop the original session.
owned() {
    [ "${#1}" = 64 ] && [ "$1" != "$source_id" ] && [ "$1" != "$target_id" ] &&
        [ "$(inspect "$1" '{{.Id}}/{{index .Config.Labels "com.workdone.pg17.acceptance"}}')" = "$1/$tag" ]
}
stop_own() {
    [ -n "$1" ] || return 0
    owned "$1" || return 1
    if [ "$(inspect "$1" '{{.State.Running}}')" = true ]; then d stop -t 45 "$1" >/dev/null || return 1; fi
    [ "$(inspect "$1" '{{.State.Running}}')" = false ]
}
end_accept() {
    rc=$?
    trap - EXIT
    trap '' HUP INT TERM
    if [ -n "${watcher:-}" ]; then kill "$watcher" 2>/dev/null || :; wait "$watcher" 2>/dev/null || :; fi
    for id in "${app:-}" "${pg:-}" "${copier:-}"; do
        stop_own "$id" || { echo 'Check trial containers manually' >&2; rc=1; }
    done
    if [ "$rc" -ne 0 ]; then echo "FAIL $phase" >> "$trial/results"; fi
    finish
    exit "$rc"
}
guard() {
    owned "$1" || fail 'Container identity mismatch'
    facts=$(inspect "$1" '{{.Image}} {{.HostConfig.NetworkMode}} {{len .HostConfig.PortBindings}} {{.HostConfig.PublishAllPorts}} {{.HostConfig.Privileged}} {{.HostConfig.Memory}} {{.HostConfig.MemorySwap}} {{.HostConfig.NanoCpus}}')
    [ "$facts" = "$2 $3 0 false false $4 $4 $5" ] || fail 'Wrong container image, isolation or limits'
    mounts=$(inspect "$1" '{{range .Mounts}}{{println .Type .Source .Destination .RW}}{{end}}')
    [ "$mounts" = "$6" ] || fail 'Unexpected mount'
}
live() {
    state=$(inspect "$1" '{{.State.Running}}/{{.State.OOMKilled}}/{{.RestartCount}}')
    echo "$1 $state" >> "$trial/states"
    [ "$state" = true/false/0 ] || fail 'Exit, OOM or restart'
}
pass() { printf 'PASS %s\n' "$1" >> "$trial/results"; }
sample() {
    if [ -f "$trial/STOP" ]; then resource_failure=manual-stop; return 1; fi
    resource_failure=invalid-resource-sample
    read_resource_sample && write_resource_sample >> "$trial/host" || return 1
    result=$(printf '%s\n' "$values" | awk -v initial_swap="$initial_swap" -v total="$initial_total" \
        -v start="$initial_uptime" -v last="$previous_uptime" -v pin="$previous_in" \
        -v pout="$previous_out" -v active="$previous_activity" -v page="$page_kib" '
        {
            elapsed=$7-last; in_pages=$5-pin; out_pages=$6-pout
            traffic=in_pages+out_pages
            if ($2!=total || elapsed<=0 || in_pages<0 || out_pages<0) print "invalid-resource-sample"
            else if ($7-start>=90000) print "timeout"
            else if (elapsed>600) print "invalid-resource-sample"
            else if ($1<1310720) print "insufficient-memory"
            else if ($4-initial_swap>4096) print "excessive-swap-growth"
            else if (traffic*page*100>=1024*elapsed || (traffic>0 && active)) print "active-swapping"
            else print (traffic>0 ? 1 : 0)
        }') || return 1
    case "$result" in
        0|1) previous_activity=$result ;;
        *) resource_failure=${result:-invalid-resource-sample}; return 1 ;;
    esac
    previous_uptime=$uptime_cs
    previous_in=$swap_in
    previous_out=$swap_out
}
monitor() {
    while sleep 2; do
        final_sample=0
        if [ -f "$trial/monitor.done" ]; then final_sample=1; fi
        sample || break
        if [ "$final_sample" -eq 1 ]; then return 0; fi
    done
    printf 'FAIL %s\n' "$resource_failure" >> "$trial/results" || :
    kill -TERM "$$"
    return 1
}
stats() {
    live "$pg"
    live "$app"
    d stats --no-stream --format '{{.ID}} {{.CPUPerc}} {{.MemUsage}}' "$pg" "$app" >> "$trial/states"
    inspect "$app" '{{.State.Health.Status}}' >> "$trial/states"
}
copy_cluster() {
    # Never follow links out of the verified PGDATA. Only the empty destination is writable.
    mkdir "$trial/cold"
    csv_trial=$(printf '%s' "$trial" | sed 's/"/""/g')
    copier=$(d create --pull never --network none --read-only --label "$label=$tag" \
        --memory=384m --memory-swap=384m --cpus=0.75 --security-opt no-new-privileges \
        --volumes-from "$target_id:ro" --mount "type=bind,\"src=$csv_trial/cold\",dst=/out" \
        --entrypoint cp "$image" -a "$mount_point" /out/data)
    echo "$copier" > "$trial/copy.id"
    owned "$copier" || fail 'Foreign copier'
    [ "$(inspect "$copier" '{{.HostConfig.NetworkMode}}/{{len .HostConfig.PortBindings}}/{{len .Mounts}}')" = none/0/2 ] ||
        fail 'Copy isolation'
    mounts=$(inspect "$copier" '{{range .Mounts}}{{println .Type .Source .Destination .RW}}{{end}}')
    printf '%s\n' "$mounts" | grep -Fxq "bind $run/pgdata $mount_point false" || fail 'Copy source'
    printf '%s\n' "$mounts" | grep -Fxq "bind $trial/cold /out true" || fail 'Copy destination'
    d start -a "$copier"
    [ "$(inspect "$copier" '{{.State.ExitCode}}/{{.State.OOMKilled}}/{{.RestartCount}}')" = 0/false/0 ] || fail 'Copy failed'
    data=$trial/cold/data
    [ -d "$data" ] && [ ! -L "$data" ] && [ "$(stat -c '%d:%i' "$data")" != "$(cat "$run/target.inode")" ] || fail 'Copy identity'
    check_target
    [ "$(inspect "$target_id" '{{.State.Status}}')" = exited ] || fail 'Rehearsal was restarted'
}
start_pg() {
    pg=$(d create --pull never --network none --label "$label=$tag" --restart=no \
        --memory=384m --memory-swap=384m --cpus=0.75 --mount "type=bind,\"src=$csv_trial/cold/data\",dst=$mount_point" \
        --user postgres --entrypoint postgres "$image" -c listen_addresses=127.0.0.1 \
        -c max_connections=20 -c shared_buffers=64MB -c work_mem=4MB -c maintenance_work_mem=32MB \
        -c logging_collector=on -c log_directory=/dev/shm -c log_filename=accept.log \
        -c log_rotation_age=0 -c log_rotation_size=0 -c log_statement=all -c log_parameter_max_length=0 \
        -c log_min_error_statement=panic -c log_error_verbosity=terse)
    echo "$pg" > "$trial/pg.id"
    guard "$pg" "$expected_image" none 402653184 750000000 "bind $data $mount_point true"
    d start "$pg" >/dev/null
    wait_for_database "$pg"
    live "$pg"
}
sql_copy() {
    d exec -i -e 'PGOPTIONS=-c statement_timeout=120s -c lock_timeout=2s -c default_transaction_read_only=on' \
        "$pg" psql -X -v ON_ERROR_STOP=1 -Atq -F "$tab" -U "$role" -d "$trial_db" \
        -v app="$role" -v flyway_version="$flyway_version" "$@"
}
check_rows() {
    awk -F '\t' 'BEGIN {split("server extensions flyway dimensions indexes role v19_v24 offers cache",k," ")}
        NR<=9 {if ($1!=k[NR] || $2!="t") {print "FAIL " k[NR]; bad=1} else print "PASS " k[NR]}
        NR==10 {if($1!="catalog" || length($2)!=64) bad=1}
        END {exit (bad || NR!=10)}' "$1"
}
database_checks() {
    sql_copy < "$here/accept.sql" > "$trial/$1.checks"
    check_rows "$trial/$1.checks" >> "$trial/results" || fail 'Database check failed'
    write_snapshot sql_copy "$trial/$1.tsv"
    cmp -s "$run/migrated.tsv" "$trial/$1.tsv" || fail 'Data or definitions changed'
    pass "$1-integrity"
}
start_app() {
    cp "$here/no-scheduling.xml" "$trial/offline.xml"
    chmod 444 "$trial/offline.xml"
    [ "$(sha256sum "$trial/offline.xml" | cut -d ' ' -f1)" = "$xml_hash" ] || fail 'Scheduler file changed'
    token=$(d exec "$pg" od -An -N32 -tx1 /dev/urandom | tr -d ' \n')
    [ "${#token}" = 64 ] || fail 'Test token generation failed'
    app=$(DB_PASSWORD=$(cat "$run/password") WORKDONE_OWNER_TOKEN=$token \
        d create --pull never --network "container:$pg" --restart=no --label "$label=$tag" \
        --memory=640m --memory-swap=640m --cpus=1 --read-only --cap-drop ALL --security-opt no-new-privileges \
        --mount "type=bind,\"src=$csv_trial/offline.xml\",dst=/offline.xml,readonly" --tmpfs /tmp:rw,noexec,nosuid,nodev,size=64m \
        --health-cmd 'wget -q -Y off -T 4 -O /dev/null http://127.0.0.1:8080/actuator/health' \
        --health-interval=10s --health-timeout=6s --health-retries=3 --health-start-period=210s \
        -e DB_HOST=127.0.0.1 -e DB_PORT=5432 -e DB_NAME="$trial_db" -e DB_USERNAME="$role" -e DB_PASSWORD \
        -e WORKDONE_OWNER_TOKEN -e SPRING_PROFILES_ACTIVE=production -e SPRING_MAIN_SOURCES=file:/offline.xml \
        -e SPRING_AI_VECTORSTORE_PGVECTOR_REMOVEXISTINGVECTORSTORETABLE=false \
        -e WORKDONE_INGESTION_CRON=- -e WORKDONE_DIGEST_CRON=- -e WORKDONE_DISCORD_DISPATCHER_ENABLED=false \
        -e DISCORD_INSTANT_ENABLED=false -e DISCORD_DIGEST_ENABLED=false -e WORKDONE_SEMANTIC_ENABLED=false \
        -e WORKDONE_OFFER_AI_MAX_ATTEMPTS=0 -e LOGGING_LEVEL_ORG_FLYWAYDB=INFO \
        -e LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_AI_VECTORSTORE=INFO \
        -e LOGGING_LEVEL_ORG_SPRINGFRAMEWORK_BEANS_FACTORY_XML=DEBUG "$app_image")
    echo "$app" > "$trial/app.id"
    guard "$app" "$app_id" "container:$pg" 671088640 1000000000 "bind $trial/offline.xml /offline.xml false"
    start=$(date +%s)
    d start "$app" >/dev/null
    while :; do
        stats
        elapsed=$(($(date +%s)-start))
        [ "$elapsed" -le 240 ] || fail 'Health timeout'
        case "$(inspect "$app" '{{.State.Health.Status}}')" in
            healthy) break ;;
            starting) sleep 3 ;;
            *) fail 'Unhealthy backend' ;;
        esac
    done
    echo "startup_seconds=$elapsed" >> "$trial/states"
    health
    pass health
}
health() {
    [ "$(inspect "$app" '{{.State.Health.Status}}')" = healthy ] &&
    [ "$(d exec "$app" wget -q -Y off -T 4 -O - http://127.0.0.1:8080/actuator/health)" = '{"status":"UP"}' ] ||
        fail 'Health failed'
}
http() {
    # Never print a response body, a private identifier or a token.
    d exec "$app" sh -ec '
        url=http://127.0.0.1:8080$2
        expected=$1
        mode=$3
        set -- -Y off -T 8 -S -O /tmp/http-body
        if [ "$mode" != anonymous ]; then set -- "$@" --header="X-WorkDone-Owner-Token: $WORKDONE_OWNER_TOKEN"; fi
        if [ "$mode" = preview ]; then set -- "$@" --post-data="{}"; fi
        rc=0
        response=$(wget "$@" "$url" 2>&1) || rc=$?
        if [ "$expected" = 200 ]; then
            test "$rc" = 0 && test -s /tmp/http-body || exit 1
            case "$url" in
                */notifications) grep -Fq "\"dispatcherEnabled\":false" /tmp/http-body ;;
                */preview[?]*) grep -Fq "\"semanticAvailable\":false" /tmp/http-body ;;
            esac
        else
            test "$rc" != 0
        fi
        : > /tmp/http-body
        test "$(printf "%s\n" "$response" | awk '\''$1 ~ /^HTTP\// {print $2}'\'')" = "$expected"
    ' sh "$1" "$2" "${3:-owner}" || fail "HTTP $phase"
}
smoke() {
    phase=authorization
    http 401 /api/admin/config/active anonymous
    http 401 /api/admin/notifications anonymous
    http 401 /api/profile/status anonymous
    pass "$phase"
    for path in admin/config/active admin/config/revisions profile/status admin/ai/status admin/ai/cache admin/notifications; do
        phase=$path
        http 200 "/api/$path"
        pass "$phase"
    done
    phase=stored-scoring
    if [ "$(sql_copy -c "SELECT EXISTS(SELECT FROM offer_assessment WHERE match_score IS NOT NULL OR priority_score IS NOT NULL)
        OR EXISTS(SELECT FROM offer_assessment_batch)
        OR EXISTS(SELECT FROM job_offers WHERE matching_score IS NOT NULL OR priority_score IS NOT NULL)")" = t ]; then
        pass "$phase"
    else
        echo 'INCONCLUSIVE stored-scoring' >> "$trial/results"
    fi
    phase=offer-revision
    keys=$(sql_copy -c 'SELECT l.offer_id,l.current_revision_id,c.revision,coalesce(p.version,0)
        FROM offer_lifecycle l JOIN job_offers j ON j.id=l.offer_id CROSS JOIN active_configuration c
        LEFT JOIN active_candidate_profile p ON p.singleton WHERE l.current_revision_id IS NOT NULL
        ORDER BY l.current_revision_id LIMIT 1')
    IFS="$tab" read -r offer rev config candidate <<EOF_KEYS
$keys
EOF_KEYS
    printf '%s\n' "$keys" | grep -Eq '^[0-9a-f-]{36}[[:space:]][0-9]+[[:space:]][0-9]+[[:space:]][0-9]+$' || fail 'No usable offer'
    base=/api/admin/assessments/$offer
    http 200 "$base"
    http 200 "$base/revisions/$rev"
    http 200 "$base/legacy"
    pass "$phase"
    phase=scoring-preview
    if [ "$candidate" -gt 0 ]; then
        http 200 "$base/revisions/$rev/preview?configurationRevision=$config&candidateVersion=$candidate&semantic=false" preview
        pass "$phase"
    else
        echo 'INCONCLUSIVE scoring-preview' >> "$trial/results"
    fi
}
verify_logs() {
    # SQL stays on the copy's tmpfs. Scan after shutdown of the client.
    d exec "$pg" awk '
        {line=tolower($0)}
        /<[-+#=~%]>/ || line ~ /(cosine_distance|inner_product|l2_distance|l1_distance)[(]/ {vector=1}
        line ~ /delete from offer_ai_cache/ {cache=1}
        line ~ /insert into notification_outbox/ {outbox=1}
        line ~ /reindex / {reindex=1}
        line ~ /drop (table|index) / {drop_object=1}
        /ERROR:|PANIC:|FATAL:/ {errors=1}
        line ~ /create index if not exists.*spring_ai_vector_index/ {ddl=1}
        END {
            forbidden=(vector || cache || outbox || reindex || drop_object)
            if (errors || forbidden || !ddl) {
                print "spring_ai_ddl_found=" ddl+0
                print "sql_errors_found=" errors+0
                print "forbidden_activity_found=" forbidden+0
                if (vector) print "forbidden_activity=vector_distance"
                if (cache) print "forbidden_activity=cache_delete"
                if (outbox) print "forbidden_activity=outbox_insert"
                if (reindex) print "forbidden_activity=reindex"
                if (drop_object) print "forbidden_activity=drop_table_or_index"
                exit 1
            }
        }
    ' /dev/shm/accept.log >&2 || fail 'SQL errors, unexpected activity or missing Spring AI DDL'
    d logs "$app" 2>&1 | awk -v version="$flyway_version" '
        index($0, "Successfully validated " version " migrations") {flyway=1}
        /Initializing PGVectorStore schema for table: vector_store/ {ai=1}
        /Loaded 1 bean definitions from .*offline.xml/ {xml=1}
        / ERROR |Exception|OutOfMemoryError|Discord digest for profile/ {bad=1}
        END {print "flyway=" flyway+0, "ai=" ai+0, "xml=" xml+0, "errors=" bad+0}
    ' > "$trial/startup"
    grep -Fxq 'flyway=1 ai=1 xml=1 errors=0' "$trial/startup" || fail 'Incomplete startup evidence or application error'
    pass initialization-and-sql
}
acceptance() {
    preflight_accept
    echo 'PASS preflight'
    [ "$command" = accept-run ] || return 0
    trial=$(mktemp -d "$(dirname "$run")/workdone-accept-XXXXXXXX")
    tag=$(basename "$trial")
    echo "$trial"
    printf '%s\n' "$revision" "$app_image" "$app_id" "$image" > "$trial/images"
    phase=copy
    trap end_accept EXIT
    safe_path "$trial"
    # No inherited client proxy settings or registry login. Images must be local.
    mkdir "$trial/client"
    export DOCKER_CONFIG="$trial/client"
    (cd "$here" && sha256sum accept.sh rehearse.sh accept.sql no-scheduling.xml extensions.sql snapshot.sql) > "$trial/tools.sha256"
    write_resource_sample > "$trial/host" || {
        printf 'FAIL invalid-resource-sample\n' >> "$trial/results"
        exit 1
    }
    monitor &
    watcher=$!
    copy_cluster
    phase=pg
    start_pg
    database_checks before
    phase=backend
    start_app
    [ "$(sql_copy -c "SELECT count(*)>0 FROM pg_stat_activity WHERE usename=current_user
        AND datname=current_database() AND client_addr='127.0.0.1' AND application_name LIKE '%JDBC%'")" = t ] ||
        fail 'No local application session with expected role'
    pass app-role
    smoke
    phase=stability
    until_time=$(($(date +%s)+75))
    while [ "$(date +%s)" -lt "$until_time" ]; do
        stats
        health
        sleep 5
    done
    stop_own "$app"
    phase=postflight
    verify_logs
    database_checks after
    cmp -s "$trial/before.checks" "$trial/after.checks" || fail 'Catalog changed'
    stop_own "$pg"
    for id in "$app" "$pg"; do
        state=$(inspect "$id" '{{.State.ExitCode}}/{{.State.OOMKilled}}/{{.RestartCount}}')
        echo "$id $state" >> "$trial/states"
        case "$state" in 0/false/0) ;; 143/false/0) [ "$id" = "$app" ] || fail 'PG shutdown failed' ;; *) fail 'Abnormal shutdown' ;; esac
    done
    # Keep the watcher's counter history through the final sample.
    touch "$trial/monitor.done"
    wait "$watcher" || {
        printf 'FAIL invalid-resource-sample\n' >> "$trial/results"
        exit 1
    }
    unset watcher
    check_checksum
    pass catalog-and-shutdown
    printf '%s\n' 'INCONCLUSIVE external-clients' 'INCONCLUSIVE source-acl' 'INCONCLUSIVE host-impact' \
        'NOT TESTED legacy-inference' >> "$trial/results"
    cat "$trial/results"
}
