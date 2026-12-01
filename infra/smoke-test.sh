#!/bin/sh
set -eu

# Linux/CI fixture. Use the local daemon and keep every service on internal networks.
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
unset DB_NAME DB_USERNAME DB_PASSWORD WORKDONE_OWNER_TOKEN WORKDONE_PROFILE_HOST_DIR \
    WORKDONE_POSTGRES_DATA_DIR WORKDONE_POSTGRES_IMAGE WORKDONE_BACKEND_IMAGE WORKDONE_PROXY_NETWORK \
    WORKDONE_INGESTION_CRON WORKDONE_DIGEST_CRON DISCORD_TOKEN DISCORD_PUBLIC_KEY \
    DISCORD_OWNER_ID DISCORD_GUILD_ID DISCORD_CHANNEL_ID DISCORD_INTERACTION_CHANNEL_ID \
    DISCORD_INSTANT_ENABLED DISCORD_INSTANT_URL DISCORD_DIGEST_ENABLED DISCORD_DIGEST_URL \
    JOOBLE_API_KEY WORKDONE_JOOBLE_ENABLED WORKDONE_RSS_ENABLED WORKDONE_REMOTIVE_ENABLED WORKDONE_JOBICY_ENABLED \
    WORKDONE_RSS_WE_WORK_REMOTELY_ENABLED WORKDONE_RSS_REMOTE_OK_ENABLED WORKDONE_RSS_REQUEST_TIMEOUT \
    WORKDONE_RSS_MAX_RESPONSE_BYTES
export COMPOSE_REMOVE_ORPHANS=false

fail() {
    printf 'WorkDone smoke failed: %s\n' "$1" >&2
    exit 1
}

image=${1:?Usage: smoke-test.sh LOCAL_BACKEND_IMAGE [POSTGRES_FIXTURE_IMAGE [PGVECTOR_VERSION]]}
infra=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
project=workdone-smoke-$$
database_image=${2:-pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966}
vector_version=${3:-0.8.2}
owner_token=synthetic-owner-for-stage-02c-smoke
password=synthetic-db-password-for-02c
profile_text=synthetic-private-profile-02c
mkdir "$scratch/postgres" "$scratch/profile"
chmod 755 "$scratch/profile"
printf '%s\n' "$profile_text" > "$scratch/profile/fixture.txt"
chmod 644 "$scratch/profile/fixture.txt"

local_docker() {
    docker --host=unix:///var/run/docker.sock "$@"
}

base_compose() {
    local_docker compose --project-name "$project" --project-directory "$infra" --env-file "$scratch/env" \
        -f "$infra/docker-compose.yml" "$@"
}

compose() {
    base_compose -f "$scratch/smoke.yml" "$@"
}

cleanup() {
    if ! compose down >/dev/null 2>&1; then
        printf 'Check disposable Compose project %s after the smoke test.\n' "$project" >&2
        return
    fi
    # PGDATA is owned by the database UID in the disposable bind mount.
    local_docker run --pull never --rm --network none --entrypoint sh \
        -v "$scratch:/fixture" "$database_image" -ec 'rm -rf /fixture/postgres' >/dev/null 2>&1 || true
    rm -rf "$scratch"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

umask 077
cat > "$scratch/env" <<ENV
DB_NAME=workdone_clean
DB_USERNAME=fixture
DB_PASSWORD=$password
WORKDONE_OWNER_TOKEN=$owner_token
WORKDONE_BACKEND_IMAGE=$image
WORKDONE_POSTGRES_IMAGE=$database_image
WORKDONE_POSTGRES_DATA_DIR=$scratch/postgres
WORKDONE_PROFILE_HOST_DIR=$scratch/profile
WORKDONE_PROXY_NETWORK=$project-proxy
WORKDONE_INGESTION_CRON=-
WORKDONE_DIGEST_CRON=-
ENV
cat > "$scratch/smoke.yml" <<'YAML'
services:
  postgres-workdone:
    healthcheck:
      interval: 2s
  backend-workdone:
    healthcheck:
      interval: 2s
networks:
  app:
    internal: true
YAML
cat > "$scratch/legacy.yml" <<'YAML'
services:
  backend-workdone:
    environment:
      DB_NAME: workdone_legacy
YAML
cat > "$scratch/v6.yml" <<'YAML'
services:
  backend-workdone:
    environment:
      SPRING_FLYWAY_TARGET: "6"
YAML

for required in DB_NAME DB_USERNAME DB_PASSWORD WORKDONE_OWNER_TOKEN WORKDONE_BACKEND_IMAGE \
    WORKDONE_POSTGRES_IMAGE WORKDONE_POSTGRES_DATA_DIR WORKDONE_PROFILE_HOST_DIR; do
    if env "$required=" docker --host=unix:///var/run/docker.sock compose --project-name "$project" \
        --env-file "$scratch/env" -f "$infra/docker-compose.yml" config --quiet >/dev/null 2>&1; then
        fail "Compose accepted empty $required"
    fi
done

# Deliberately supply irrelevant AI variables. The production environment is allowlisted.
SPRING_PROFILES_ACTIVE=offer-ai-experiment WORKDONE_OFFER_AI_MAX_ATTEMPTS=10 \
    WORKDONE_OFFER_AI_GROQ_ENABLED=true WORKDONE_OFFER_AI_GROQ_API_KEY=synthetic-unused \
    base_compose config --format json > "$scratch/base.json" 2>/dev/null || fail 'cannot render production Compose'
base_compose -f "$infra/docker-compose.proxy.yml" config --format json > "$scratch/proxy.json" 2>/dev/null \
    || fail 'cannot render optional proxy override'
compose config --format json > "$scratch/isolated.json" 2>/dev/null || fail 'cannot render isolated fixture'
python3 - "$scratch" <<'PY'
import json
import sys
from pathlib import Path

fixture = Path(sys.argv[1])
base, proxy, isolated = (json.loads((fixture / (name + ".json")).read_text())
                         for name in ("base", "proxy", "isolated"))
database, backend = "postgres-workdone", "backend-workdone"
assert set(base["services"]) == {database, backend}
for variant in (base, proxy, isolated):
    db, app = (variant["services"][name] for name in (database, backend))
    assert not db.get("ports") and not app.get("ports")
    assert set(db["networks"]) == {"database"} and variant["networks"]["database"]["internal"]
    assert db["volumes"][0]["target"] == "/var/lib/postgresql/data"
    assert not db["volumes"][0].get("bind", {}).get("create_host_path", False)
    assert app["volumes"][0]["read_only"] and not app["volumes"][0].get("bind", {}).get("create_host_path", False)
    assert app["depends_on"][database]["condition"] == "service_healthy"
    env = app["environment"]
    assert env["DB_HOST"] == database and env["DB_PORT"] == "5432"
    assert env["SPRING_PROFILES_ACTIVE"] == "production" and env["WORKDONE_OFFER_AI_MAX_ATTEMPTS"] == "0"
    assert all(env[f"WORKDONE_OFFER_AI_{provider}_ENABLED"] == "false" for provider in ("GROQ", "OPENAI", "GEMINI"))
    assert not any(key.startswith("WORKDONE_OFFER_AI_") and key.endswith("_API_KEY") for key in env)
    assert all(env[name] == "false" for name in (
        "DISCORD_INSTANT_ENABLED", "DISCORD_DIGEST_ENABLED", "WORKDONE_JOOBLE_ENABLED",
        "WORKDONE_RSS_ENABLED", "WORKDONE_REMOTIVE_ENABLED", "WORKDONE_JOBICY_ENABLED"))
    assert env["WORKDONE_RSS_WE_WORK_REMOTELY_ENABLED"] == "true"
    assert env["WORKDONE_RSS_REMOTE_OK_ENABLED"] == "false"
    assert env["WORKDONE_RSS_REQUEST_TIMEOUT"] == "8s" and env["WORKDONE_RSS_MAX_RESPONSE_BYTES"] == "2097152"
    assert all(not env[name] for name in ("DISCORD_TOKEN", "DISCORD_PUBLIC_KEY", "DISCORD_INSTANT_URL",
                                          "DISCORD_DIGEST_URL", "JOOBLE_API_KEY"))
assert "reverse-proxy" not in base["networks"]
assert proxy["networks"]["reverse-proxy"]["external"]
assert proxy["services"][backend]["networks"]["reverse-proxy"]["aliases"] == ["workdone-backend"]
assert all(network.get("internal") for network in isolated["networks"].values())
print("Compose topology, required settings and disabled integrations verified.")
PY

local_docker image inspect "$database_image" >/dev/null 2>&1 ||
    local_docker pull "$database_image" >/dev/null || fail 'pinned pgvector image is unavailable'
compose up -d --wait --wait-timeout 180 --pull never --no-build > "$scratch/up.log" 2>&1 \
    || fail 'clean production stack did not become healthy'

for service in postgres-workdone backend-workdone; do
    container=$(compose ps -q "$service")
    published=$(local_docker inspect --format '{{len .HostConfig.PortBindings}}' "$container")
    [ "$published" = 0 ] || fail 'an isolated container has a published port'
done

sql() {
    database=$1
    shift
    compose exec -T postgres-workdone psql -qAt -v ON_ERROR_STOP=1 -U fixture -d "$database" "$@"
}

expect_sql() {
    expected=$1
    shift
    actual=$(sql "$@" 2>"$scratch/sql.err") || fail 'database assertion query failed'
    [ "$actual" = "$expected" ] || fail 'database value did not match the fixture'
}

request() {
    expected=$1
    shift
    compose exec -T backend-workdone wget -q -Y off -S -O - "$@" > "$scratch/response" 2> "$scratch/headers" || true
    grep -Eq "HTTP/[0-9.]+ $expected([[:space:]]|$)" "$scratch/headers" || fail "expected HTTP $expected"
}

health=http://127.0.0.1:8080
owner="X-WorkDone-Owner-Token: $owner_token"
request 200 "$health/actuator/health"
grep -Fxq '{"status":"UP"}' "$scratch/response" || fail 'health exposes unexpected information'
request 401 "$health/api/admin/config/status"
request 401 --header='X-WorkDone-Owner-Token: invalid' "$health/api/admin/config/status"
request 200 --header="$owner" "$health/api/admin/config/status"
request 403 --header="$owner" "$health/unknown-route"
request 401 "$health/api/admin/test/ingestion-metrics"
request 204 --header="$owner" "$health/api/admin/test/ingestion-metrics"
request 200 --header="$owner" --post-data='' "$health/api/admin/test/run-ingestion"
for count in 1 2 3 4 5; do
    compose exec -T backend-workdone wget -q -Y off -O - --header="$owner" "$health/api/admin/test/ingestion-metrics" \
        > "$scratch/ingestion.json" 2>/dev/null || true
    if [ -s "$scratch/ingestion.json" ]; then break; fi
    sleep 1
done
python3 - "$scratch/ingestion.json" <<'PYTEST'
import json
import sys
from pathlib import Path

report = json.loads(Path(sys.argv[1]).read_text())
assert report["completed"] and report["returnedOffers"] == 0 and report["aiAttempts"] == 0
assert report["providers"] == {}
PYTEST
request 401 "$health/actuator/env"
request 401 --post-data='{"type":1}' "$health/api/discord/interactions"
request 200 --header="$owner" --post-data='' "$health/api/profile/rebuild"
grep -Fxq '{"refreshed":true}' "$scratch/response" || fail 'non-root profile rebuild failed or disclosed output'
compose exec -T backend-workdone sh -ec 'test "$(id -u)" = 10001 && test ! -w /data/workdone/profile-input' \
    || fail 'backend UID or read-only profile mount is incorrect'
expect_sql 7 workdone_clean -c 'SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL'
expect_sql "$vector_version" workdone_clean -c "SELECT extversion FROM pg_extension WHERE extname='vector'"
expect_sql 0 workdone_clean -c "SELECT '[1,2]'::vector <-> '[1,2]'::vector"
compose logs --no-color > "$scratch/app.log" 2>&1 || fail 'cannot inspect clean startup logging'
if compose run --rm --no-deps -T -e WORKDONE_OWNER_TOKEN=invalid backend-workdone \
    > "$scratch/invalid-owner.log" 2>&1; then
    fail 'backend accepted an invalid production owner token'
fi
grep -Fq 'Production requires a valid WORKDONE_OWNER_TOKEN' "$scratch/invalid-owner.log" \
    || fail 'invalid owner token did not trigger the startup guard'
printf 'Clean initialization, migrations, production health, authentication and profile permissions verified.\n'

sql workdone_clean -c 'CREATE DATABASE workdone_legacy' >/dev/null || fail 'cannot create migration fixture'
compose -f "$scratch/legacy.yml" -f "$scratch/v6.yml" up -d --wait --wait-timeout 180 --pull never \
    --no-deps backend-workdone > "$scratch/up.log" 2>&1 || fail 'V6 fixture did not become healthy'
expect_sql 6 workdone_legacy -c 'SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL'
sql workdone_legacy >/dev/null <<'SQL'
INSERT INTO job_offers (fingerprint, source_url, content, status, matching_score, priority_score) VALUES
  ('fixture-applied', 'https://fixture.invalid/applied', 'legacy text', 'APPLIED', 75.5, 86.5),
  ('fixture-rejected', 'https://fixture.invalid/rejected', 'legacy text', 'REJECTED', 49, 50),
  ('fixture-new', 'https://fixture.invalid/new', 'legacy text', 'NEW', 53, NULL);
INSERT INTO ai_analysis_cache (fingerprint, ai_score, reasoning, model_name)
  VALUES ('fixture-applied', 81, 'historical fixture', 'fixture-model');
INSERT INTO embedding_cache (text_hash, vector) VALUES ('fixture-embedding', array_fill(1::real, ARRAY[1024])::vector);
SQL

compose -f "$scratch/legacy.yml" up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'existing database migration did not become healthy'
expect_sql 7 workdone_legacy -c 'SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL'

# Recreate both containers with the same bind mounts. Data must survive a new database container.
compose -f "$scratch/legacy.yml" up -d --wait --wait-timeout 180 --pull never --force-recreate \
    > "$scratch/up.log" 2>&1 || fail 'stack did not become healthy after restart'
request 200 "$health/actuator/health"
expect_sql t workdone_legacy -c "SELECT count(*) = 3 AND
  bool_and(raw_description = 'legacy text') AND
  count(*) FILTER (WHERE status='APPLIED' AND matching_score=75.5 AND priority_score=86.5) = 1 AND
  count(*) FILTER (WHERE status='REJECTED' AND matching_score=49 AND priority_score=50) = 1 AND
  count(*) FILTER (WHERE status='NEW' AND matching_score=53 AND priority_score IS NULL) = 1 FROM job_offers"
expect_sql t workdone_legacy -c "SELECT count(*) = 1 FROM ai_analysis_cache WHERE fingerprint='fixture-applied' AND ai_score=81"
expect_sql t workdone_legacy -c "SELECT count(*) = 1 FROM embedding_cache WHERE text_hash='fixture-embedding' AND vector_dims(vector)=1024"

compose logs --no-color >> "$scratch/app.log" 2>&1 || fail 'cannot inspect fixture logging'
for sensitive in "$owner_token" "$password" "$profile_text"; do
    if grep -Fq "$sensitive" "$scratch/app.log"; then fail 'synthetic secret or profile content appeared in logs'; fi
done
printf 'V6 to V7 migration and container recreation preserved offer decisions, NULL priority and historical caches.\n'
