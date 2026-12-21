#!/bin/sh
set -eu

infra=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
trap 'chmod u+rwx "$scratch/data" 2>/dev/null || :; rm -rf "$scratch"' EXIT
mkdir "$scratch/bin" "$scratch/data" "$scratch/profile"
printf '15\n' > "$scratch/data/PG_VERSION"
touch "$scratch/env"
printf 'synthetic image archive\n' > "$scratch/image.tar.gz"
export PATH="$scratch/bin:$PATH" FIXTURE_DIRECTORY="$scratch"
export WORKDONE_PROJECT_DIR="$infra" WORKDONE_ENV_FILE="$scratch/env" WORKDONE_USE_PROXY=false
unset WORKDONE_USE_GMAIL
export COMPOSE_REMOVE_ORPHANS=true
image=ghcr.io/widlakolak/workdone/backend
commit=0123456789abcdef0123456789abcdef01234567
digest=sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef
export FIXTURE_COMMIT=$commit FIXTURE_IMAGE_ID=$digest

cat > "$scratch/bin/docker" <<'STUB'
#!/bin/sh
set -eu
case "$1" in
    load|tag|push)
        printf '%s\n' "$*" >> "$FIXTURE_DIRECTORY/calls"
        if [ "$1" = load ] && [ "${FIXTURE_LOAD_FAIL:-false}" = true ]; then exit 1; fi
        if [ "$1" = push ] && [ "${FIXTURE_PUSH_FAIL:-false}" = true ]; then exit 1; fi
        ;;
    compose)
        [ "$COMPOSE_REMOVE_ORPHANS" = false ]
        [ "$2" = --project-name ] && [ "$3" = workdone ]
        [ "$4" = --project-directory ] && [ "$6" = --env-file ] && [ "$8" = -f ]
        [ "$9" = "$5/docker-compose.yml" ]
        shift 9
        if [ "${WORKDONE_USE_GMAIL:-false}" = true ]; then
            [ "$1" = -f ] && [ "$2" = "$WORKDONE_PROJECT_DIR/docker-compose.gmail.yml" ] || exit 88
            shift 2
        fi
        case "$*" in
            'config --quiet') ;;
            'ps -q postgres-workdone') printf '%s' "${FIXTURE_DATABASE_RUNNING:-}" ;;
            'config --environment')
                cat <<ENV
WORKDONE_POSTGRES_DATA_DIR=$FIXTURE_DIRECTORY/data
WORKDONE_PROFILE_HOST_DIR=$FIXTURE_DIRECTORY/profile
WORKDONE_OWNER_TOKEN=synthetic-owner-for-release-check
WORKDONE_BACKEND_IMAGE=$FIXTURE_BACKEND_IMAGE
WORKDONE_POSTGRES_IMAGE=$FIXTURE_DATABASE_IMAGE
ENV
                if [ "${WORKDONE_USE_GMAIL:-false}" = true ]; then
                    cat <<ENV
WORKDONE_GMAIL_HOST_TOKEN_FILE=$FIXTURE_DIRECTORY/credential.json
WORKDONE_GMAIL_HOST_CURSOR_DIR=${FIXTURE_CURSOR_DIR:-$FIXTURE_DIRECTORY/cursors}
WORKDONE_GMAIL_MAILBOX_KEY=fixture
WORKDONE_GMAIL_SOURCES=${FIXTURE_SOURCES-indeed,linkedin,nofluffjobs,justjoinit,jooble}
ENV
                fi
                ;;
            *) exit 88 ;;
        esac
        ;;
    image)
        [ "$2" = inspect ]
        if [ "$3" = --format ]; then
            [ "$5" = workdone-ci:smoke ]
            printf '%s linux/amd64 %s\n' "${FIXTURE_LOADED_ID:-$FIXTURE_IMAGE_ID}" "$FIXTURE_COMMIT"
        fi
        ;;
    run) printf 'postgres (PostgreSQL) %s.4\n' "${FIXTURE_IMAGE_MAJOR:-15}" ;;
    ps)
        [ "$2 $3" = '--quiet --filter' ]
        case "$4" in volume=*) printf '%s' "${FIXTURE_WRITER:-}" ;; esac
        ;;
    inspect)
        [ "$2" = --format ]
        case "$3" in
            *com.docker.compose.project*)
                if [ "$4" = foreign ]; then printf 'other/postgres'; else printf 'workdone/postgres-workdone'; fi
                ;;
            *Mounts*) printf '%s' "${FIXTURE_MOUNT:-$FIXTURE_DIRECTORY/data}" ;;
            *) exit 88 ;;
        esac
        ;;
    exec)
        [ "$2 $3 $4 $5 $6" = '-u 0 database sh -ec' ]
        printf '%s\n' 'read PG_VERSION' >> "$FIXTURE_DIRECTORY/reads"
        [ "${FIXTURE_READ_FAIL:-false}" = false ] || exit 1
        printf '%s\n' "${FIXTURE_DATA_MAJOR:-17}"
        ;;
    *) exit 89 ;;
esac
STUB
cat > "$scratch/bin/git" <<'STUB'
#!/bin/sh
set -eu
[ "$*" = 'ls-remote --exit-code origin refs/heads/main' ]
[ "${FIXTURE_REF_FAIL:-false}" = false ] || exit 1
printf '%s\trefs/heads/main\n' "${FIXTURE_MAIN:-$FIXTURE_COMMIT}"
STUB
chmod +x "$scratch/bin/docker" "$scratch/bin/git"

for candidate in "$image:latest" "$image:sha-$commit" "$image@$digest"; do
    FIXTURE_BACKEND_IMAGE="$candidate" FIXTURE_DATABASE_IMAGE="pgvector/pgvector@$digest" \
        sh "$infra/deploy.sh" --check >/dev/null
done
(
    export WORKDONE_USE_GMAIL=true FIXTURE_BACKEND_IMAGE="$image:latest" FIXTURE_DATABASE_IMAGE="pgvector/pgvector@$digest"
    if sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Prepare Gmail credentials' "$scratch/failure"
    mkdir "$scratch/cursors"
    touch "$scratch/credential.json"
    sh "$infra/deploy.sh" --check >/dev/null
    FIXTURE_SOURCES=linkedin sh "$infra/deploy.sh" --check >/dev/null
    if FIXTURE_SOURCES=unknown sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Invalid Gmail sources' "$scratch/failure"
    if FIXTURE_CURSOR_DIR="$scratch/profile" sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Gmail cursors overlap' "$scratch/failure"
)
if FIXTURE_BACKEND_IMAGE="$image:unreviewed" FIXTURE_DATABASE_IMAGE="pgvector/pgvector@$digest" \
        sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then
    exit 1
fi
grep -q 'Select the WorkDone' "$scratch/failure"
if FIXTURE_BACKEND_IMAGE="$image:latest" FIXTURE_DATABASE_IMAGE=pgvector/pgvector:latest \
        sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then
    exit 1
fi
grep -q 'Pin PostgreSQL' "$scratch/failure"
printf '17\n' > "$scratch/data/PG_VERSION"
if FIXTURE_BACKEND_IMAGE="$image:latest" FIXTURE_DATABASE_IMAGE="pgvector/pgvector@$digest" \
        sh "$infra/deploy.sh" --check > "$scratch/failure" 2>&1; then
    exit 1
fi
grep -q 'does not match PG_VERSION' "$scratch/failure"

# Exercise the QNAP case without chmod/chown on any real database.
# Root can still enter a 000 directory, so run this test as an ordinary user.
chmod 000 "$scratch/data"
if (cd "$scratch/data") 2>/dev/null; then
    printf 'Protected PGDATA checks skipped (host user can enter mode 000).\n'
else
    protected_check() {
        FIXTURE_BACKEND_IMAGE="$image:latest" FIXTURE_DATABASE_IMAGE="pgvector/pgvector@$digest" \
            FIXTURE_IMAGE_MAJOR=17 sh "$infra/deploy.sh" "${1:---check}"
    }
    FIXTURE_DATABASE_RUNNING=database protected_check >/dev/null
    [ "$(wc -l < "$scratch/reads" | tr -d ' ')" = 1 ]
    if protected_check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'without host access or a running WorkDone database' "$scratch/failure"
    if FIXTURE_DATABASE_RUNNING=database FIXTURE_MOUNT="$scratch/profile" \
            protected_check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'differs from the running WorkDone database' "$scratch/failure"
    if FIXTURE_DATABASE_RUNNING=database FIXTURE_WRITER=foreign \
            protected_check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Stop the other database container' "$scratch/failure"
    if FIXTURE_DATABASE_RUNNING=database protected_check --init-db > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Cannot verify an empty PostgreSQL directory' "$scratch/failure"
    [ "$(wc -l < "$scratch/reads" | tr -d ' ')" = 1 ]
    if FIXTURE_DATABASE_RUNNING=database FIXTURE_DATA_MAJOR=15 \
            protected_check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'does not match PG_VERSION' "$scratch/failure"
    if FIXTURE_DATABASE_RUNNING=database FIXTURE_READ_FAIL=true \
            protected_check > "$scratch/failure" 2>&1; then exit 1; fi
    grep -q 'Cannot read PG_VERSION from the verified WorkDone database' "$scratch/failure"
fi
chmod 700 "$scratch/data"

publish() {
    sh "$infra/publish-image.sh" Widlakolak/workdone "$commit" "${1:-$scratch/image.tar.gz}" "$digest"
}

publish
cat > "$scratch/expected" <<EXPECTED
load --input $scratch/image.tar.gz
tag workdone-ci:smoke $image:sha-$commit
push $image:sha-$commit
tag workdone-ci:smoke $image:latest
push $image:latest
EXPECTED
cmp "$scratch/expected" "$scratch/calls"

: > "$scratch/calls"
FIXTURE_MAIN=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa publish
head -n 3 "$scratch/expected" > "$scratch/immutable-only"
cmp "$scratch/immutable-only" "$scratch/calls"

: > "$scratch/calls"
if FIXTURE_REF_FAIL=true publish; then exit 1; fi
cmp "$scratch/immutable-only" "$scratch/calls"

: > "$scratch/calls"
if FIXTURE_PUSH_FAIL=true publish; then
    exit 1
fi
cmp "$scratch/immutable-only" "$scratch/calls"

: > "$scratch/calls"
if publish "$scratch/missing-image" || FIXTURE_LOAD_FAIL=true publish ||
        FIXTURE_LOADED_ID=sha256:unexpected publish; then
    exit 1
fi
head -n 1 "$scratch/expected" | sed p > "$scratch/load-only"
cmp "$scratch/load-only" "$scratch/calls"
printf 'Deployment image selection, PostgreSQL pinning, tested image identity and publication ordering verified.\n'
