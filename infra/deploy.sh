#!/bin/sh
set +x
set -eu

fail() {
    printf 'WorkDone: %s\n' "$1" >&2
    exit 1
}

mode=${1:-update}
[ "$#" -le 1 ] || fail 'Usage: deploy.sh [--check | --init-db | --backend-only]'
case "$mode" in
    update|--check|--init-db|--backend-only) ;;
    *) fail 'Usage: deploy.sh [--check | --init-db | --backend-only]' ;;
esac

script_dir=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
project_dir=${WORKDONE_PROJECT_DIR:-$script_dir}
project_dir=$(CDPATH= cd -P "$project_dir" && pwd) || fail 'WorkDone project directory is unavailable'
env_file=${WORKDONE_ENV_FILE:-"$project_dir/.env"}
case "$env_file" in
    /*) ;;
    *) env_file=$project_dir/$env_file ;;
esac
[ -r "$env_file" ] || fail 'WorkDone environment file is unavailable'

set -- --project-name workdone --project-directory "$project_dir" --env-file "$env_file" \
    -f "$project_dir/docker-compose.yml"
case "${WORKDONE_USE_PROXY:-false}" in
    true) set -- "$@" -f "$project_dir/docker-compose.proxy.yml" ;;
    false) ;;
    *) fail 'WORKDONE_USE_PROXY must be true or false' ;;
esac

case "${WORKDONE_USE_GMAIL:-false}" in
    true) set -- "$@" -f "$project_dir/docker-compose.gmail.yml" ;;
    false) ;;
    *) fail 'WORKDONE_USE_GMAIL must be true or false' ;;
esac

compose() {
    COMPOSE_REMOVE_ORPHANS=false docker compose "$@"
}

compose "$@" config --quiet >/dev/null 2>&1 || fail 'Invalid Compose configuration or missing required setting'
config_environment=$(compose "$@" config --environment 2>/dev/null) || fail 'Cannot read Compose settings'
setting() {
    printf '%s\n' "$config_environment" | awk -v key="$1=" '
        index($0, key) == 1 { value=substr($0, length(key)+1); count++ }
        END { if (count > 1) exit 1; print value }
    '
}

data_dir=$(setting WORKDONE_POSTGRES_DATA_DIR) || fail 'Ambiguous PostgreSQL directory'
profile_dir=$(setting WORKDONE_PROFILE_HOST_DIR) || fail 'Ambiguous profile directory'
db_image=$(setting WORKDONE_POSTGRES_IMAGE) || fail 'Ambiguous PostgreSQL image'
backend_image=$(setting WORKDONE_BACKEND_IMAGE) || fail 'Ambiguous backend image'
owner_token=$(setting WORKDONE_OWNER_TOKEN) || fail 'Ambiguous owner token setting'
printf '%s\n' "$owner_token" | grep -Eq '^[A-Za-z0-9_-]{32,128}$' \
    || fail 'WORKDONE_OWNER_TOKEN must contain 32–128 base64url characters'
if [ "$(setting WORKDONE_JOOBLE_ENABLED)" = true ]; then
    [ -n "$(setting JOOBLE_API_KEY)" ] || fail 'JOOBLE_API_KEY is required when Jooble is enabled'
fi
if [ -z "$(setting DISCORD_TOKEN)" ] || [ -z "$(setting DISCORD_CHANNEL_ID)" ]; then
    for channel in INSTANT DIGEST; do
        if [ "$(setting "DISCORD_${channel}_ENABLED")" = true ]; then
            [ -n "$(setting "DISCORD_${channel}_URL")" ] || fail "Discord $channel requires a bot or webhook configuration"
        fi
    done
fi
if [ "${WORKDONE_USE_PROXY:-false}" = true ]; then
    proxy_network=$(setting WORKDONE_PROXY_NETWORK) || fail 'Ambiguous reverse proxy network'
    docker network inspect "$proxy_network" >/dev/null 2>&1 || fail 'The configured reverse proxy network is unavailable'
fi
if [ "${WORKDONE_USE_GMAIL:-false}" = true ]; then
    credentials=$(setting WORKDONE_GMAIL_HOST_TOKEN_FILE) || fail 'Ambiguous Gmail credentials path'
    cursors=$(setting WORKDONE_GMAIL_HOST_CURSOR_DIR) || fail 'Ambiguous Gmail cursor path'
    case "$credentials" in /*) ;; *) fail 'Gmail credentials path must be absolute' ;; esac
    case "$cursors" in /*) ;; *) fail 'Gmail cursor path must be absolute' ;; esac
    [ -f "$credentials" ] && [ -d "$cursors" ] || fail 'Prepare Gmail credentials and cursor directory first'
    printf '%s\n' "$(setting WORKDONE_GMAIL_MAILBOX_KEY)" | grep -Eq '^[A-Za-z0-9_-]{1,64}$' || fail 'Invalid Gmail mailbox key'
    printf '%s\n' "$(setting WORKDONE_GMAIL_SOURCES)" | grep -Eq '^(indeed|linkedin|nofluffjobs|justjoinit|jooble)(,(indeed|linkedin|nofluffjobs|justjoinit|jooble))*$' || fail 'Invalid Gmail sources'
fi
unset owner_token config_environment

case "$data_dir" in /*) ;; *) fail 'PostgreSQL data directory must be absolute' ;; esac
case "$profile_dir" in /*) ;; *) fail 'Profile directory must be absolute' ;; esac
[ -d "$data_dir" ] && [ -d "$profile_dir" ] || fail 'Create or locate both bind directories first'
# A running PostgreSQL cluster may be owned by its container user (0700).
# Resolve an inaccessible final directory only through its accessible parent;
# never guess the target of an inaccessible symlink.
resolve_data_directory() {
    if (CDPATH= cd -P "$1" 2>/dev/null && pwd); then return 0; fi
    path=$1
    while [ "$path" != / ] && [ "${path%/}" != "$path" ]; do path=${path%/}; done
    [ -d "$path" ] && [ ! -L "$path" ] || return 1
    leaf=${path##*/}
    case "$leaf" in ''|.|..) return 1 ;; esac
    parent=$(CDPATH= cd -P "$(dirname "$path")" 2>/dev/null && pwd) || return 1
    printf '%s/%s\n' "${parent%/}" "$leaf"
}

if physical_data_dir=$(CDPATH= cd -P "$data_dir" 2>/dev/null && pwd); then
    host_data_access=true
else
    host_data_access=false
    physical_data_dir=$(resolve_data_directory "$data_dir") || fail 'Cannot resolve PostgreSQL directory'
fi
physical_profile_dir=$(CDPATH= cd -P "$profile_dir" && pwd) || fail 'Cannot access profile directory'
if [ "$physical_data_dir" = / ] || [ "$physical_profile_dir" = / ]; then
    fail 'Bind directories must be dedicated to WorkDone'
fi
case "$physical_profile_dir/" in "$physical_data_dir/"*) fail 'Profile directory overlaps PostgreSQL data' ;; esac
case "$physical_data_dir/" in "$physical_profile_dir/"*) fail 'PostgreSQL data overlaps the profile directory' ;; esac

if [ "${WORKDONE_USE_GMAIL:-false}" = true ]; then
    [ ! -L "$credentials" ] || fail 'Use a regular Gmail credential file'
    secret_dir=$(CDPATH= cd -P "$(dirname "$credentials")" && pwd) || fail 'Cannot resolve Gmail credential directory'
    cursor_dir=$(CDPATH= cd -P "$cursors" && pwd) || fail 'Cannot resolve Gmail cursor directory'
    [ "$cursor_dir" != / ] || fail 'Use a dedicated Gmail cursor directory'
    for existing in "$physical_data_dir" "$physical_profile_dir"; do
        case "$cursor_dir/" in "$existing/"*) fail 'Gmail cursors overlap another bind' ;; esac
        case "$existing/" in "$cursor_dir/"*) fail 'Gmail cursors overlap another bind' ;; esac
        case "$secret_dir/" in "$existing/"*) fail 'Keep Gmail credentials outside other binds' ;; esac
    done
    case "$secret_dir/" in "$cursor_dir/"*) fail 'Keep Gmail credentials outside the writable bind' ;; esac
fi

printf '%s\n' "$backend_image" | grep -Eq \
    '^ghcr\.io/widlakolak/workdone/backend(:latest|:sha-[0-9a-f]{40}|@sha256:[0-9a-f]{64})$' \
    || fail 'Select the WorkDone latest tag, a sha-<commit> tag or an immutable digest'
printf '%s\n' "$db_image" | grep -Eq '^([A-Za-z0-9._:/-]+@)?sha256:[0-9a-f]{64}$' \
    || fail 'Pin PostgreSQL to a repository digest or an existing local image ID'
docker image inspect "$db_image" >/dev/null 2>&1 || fail 'Load the pinned PostgreSQL image locally first'
image_version=$(docker run --rm --pull never --network none --read-only --entrypoint postgres \
    "$db_image" --version 2>/dev/null) || fail 'Cannot read the PostgreSQL image version'
image_major=$(printf '%s\n' "$image_version" | awk '{ split($3, version, "."); print version[1] }')
case "$image_major" in ''|*[!0-9]*) fail 'Cannot identify the PostgreSQL image major version' ;; esac

assert_workdone_database() {
    labels=$(docker inspect --format '{{index .Config.Labels "com.docker.compose.project"}}/{{index .Config.Labels "com.docker.compose.service"}}' \
        "$1" 2>/dev/null) || fail 'Cannot identify the existing data-directory user'
    [ "$labels" = workdone/postgres-workdone ] || fail 'Stop the other database container using the WorkDone directory first'
}

for mount_dir in "$data_dir" "$physical_data_dir"; do
    writers=$(docker ps --quiet --filter "volume=$mount_dir" 2>/dev/null) \
        || fail 'Cannot check for an existing PostgreSQL writer'
    for writer in $writers; do
        assert_workdone_database "$writer"
    done
done
# The legacy container could also belong to a shared Compose project.
legacy=$(docker ps --quiet --filter 'name=^/workdone-postgres$' 2>/dev/null) \
    || fail 'Cannot check the legacy PostgreSQL container'
if [ -n "$legacy" ]; then
    assert_workdone_database "$legacy"
fi

database_id=$(compose "$@" ps -q postgres-workdone 2>/dev/null) || fail 'Cannot identify WorkDone PostgreSQL'
if [ -n "$database_id" ]; then
    running_data_dir=$(docker inspect --format '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{if eq .Type "bind"}}{{.Source}}{{end}}{{end}}{{end}}' \
        "$database_id" 2>/dev/null) || fail 'Cannot inspect WorkDone PostgreSQL mount'
    [ -n "$running_data_dir" ] || fail 'WorkDone PostgreSQL data mount is missing'
    running_data_dir=$(resolve_data_directory "$running_data_dir") || fail 'Cannot resolve the running data directory'
    [ "$physical_data_dir" = "$running_data_dir" ] || fail 'Configured data directory differs from the running WorkDone database'
fi

if [ "$host_data_access" = false ]; then
    [ "$mode" != --init-db ] || fail 'Cannot verify an empty PostgreSQL directory without host access'
    [ -n "$database_id" ] || fail 'Cannot read PG_VERSION without host access or a running WorkDone database'
    assert_workdone_database "$database_id"
    data_major=$(docker exec -u 0 "$database_id" sh -ec '
        path=/var/lib/postgresql/data/PG_VERSION
        [ -f "$path" ] && [ ! -L "$path" ] && cat "$path"
    ' 2>/dev/null) || fail 'Cannot read PG_VERSION from the verified WorkDone database'
    [ "$data_major" = "$image_major" ] || fail 'PostgreSQL image major does not match PG_VERSION'
elif [ -f "$data_dir/PG_VERSION" ] && [ ! -L "$data_dir/PG_VERSION" ]; then
    [ "$mode" != --init-db ] || fail 'The selected directory already contains a PostgreSQL cluster'
    data_major=$(cat "$data_dir/PG_VERSION") || fail 'Cannot read PG_VERSION'
    [ "$data_major" = "$image_major" ] || fail 'PostgreSQL image major does not match PG_VERSION'
else
    [ "$mode" = --init-db ] || fail 'PG_VERSION is missing. For an empty directory, explicitly use --init-db'
    for entry in "$data_dir"/* "$data_dir"/.[!.]* "$data_dir"/..?*; do
        if [ -e "$entry" ] || [ -L "$entry" ]; then
            fail 'Refusing to initialize a nonempty PostgreSQL directory'
        fi
    done
fi

if [ "$mode" = --check ]; then
    printf 'WorkDone configuration valid. PostgreSQL major %s matches the data directory.\n' "$image_major"
    exit 0
fi

if [ "$mode" = --backend-only ]; then
    [ -n "$database_id" ] || fail 'Start the WorkDone database before a backend-only update'
    database_health=$(docker inspect --format '{{.State.Health.Status}}' "$database_id" 2>/dev/null) \
        || fail 'Cannot read WorkDone database health'
    [ "$database_health" = healthy ] || fail 'WorkDone database is unhealthy'
    configured_database_id=$(docker image inspect --format '{{.Id}}' "$db_image" 2>/dev/null) \
        || fail 'Cannot identify the configured PostgreSQL image'
    running_database_id=$(docker inspect --format '{{.Image}}' "$database_id" 2>/dev/null) \
        || fail 'Cannot identify the running PostgreSQL image'
    [ "$configured_database_id" = "$running_database_id" ] || fail 'Running PostgreSQL image differs from the configuration'
    published_ports=$(docker inspect --format '{{len .HostConfig.PortBindings}}' "$database_id" 2>/dev/null) \
        || fail 'Cannot check PostgreSQL port bindings'
    [ "$published_ports" = 0 ] || fail 'Complete the isolated database cutover before a backend-only update'
fi

compose "$@" pull backend-workdone >/dev/null 2>&1 || fail 'Could not pull the selected backend image'
if [ "$mode" = --backend-only ]; then
    compose "$@" up -d --wait --wait-timeout 240 --pull never --no-build --no-deps backend-workdone >/dev/null 2>&1 \
        || fail 'Backend update failed or did not become healthy. Inspect only the WorkDone services'
else
    compose "$@" up -d --wait --wait-timeout 240 --pull never --no-build postgres-workdone backend-workdone >/dev/null 2>&1 \
        || fail 'WorkDone startup failed or did not become healthy. Inspect only the WorkDone services'
fi
compose "$@" ps postgres-workdone backend-workdone || fail 'Cannot read WorkDone container status'
printf 'WorkDone is running and healthy.\n'
