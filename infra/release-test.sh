#!/bin/sh
set -eu

infra=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
mkdir "$scratch/bin" "$scratch/data" "$scratch/profile"
printf '15\n' > "$scratch/data/PG_VERSION"
touch "$scratch/env"
printf 'synthetic image archive\n' > "$scratch/image.tar.gz"
export PATH="$scratch/bin:$PATH" FIXTURE_DIRECTORY="$scratch"
export WORKDONE_PROJECT_DIR="$infra" WORKDONE_ENV_FILE="$scratch/env" WORKDONE_USE_PROXY=false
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
        case "$*" in
            'config --quiet'|'ps -q postgres-workdone') ;;
            'config --environment')
                cat <<ENV
WORKDONE_POSTGRES_DATA_DIR=$FIXTURE_DIRECTORY/data
WORKDONE_PROFILE_HOST_DIR=$FIXTURE_DIRECTORY/profile
WORKDONE_OWNER_TOKEN=synthetic-owner-for-release-check
WORKDONE_BACKEND_IMAGE=$FIXTURE_BACKEND_IMAGE
WORKDONE_POSTGRES_IMAGE=$FIXTURE_DATABASE_IMAGE
ENV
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
    run) printf 'postgres (PostgreSQL) 15.4\n' ;;
    ps) [ "$2 $3" = '--quiet --filter' ] ;;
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
