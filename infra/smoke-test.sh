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
previous_image=ghcr.io/widlakolak/workdone/backend@sha256:0fe8bca682a9e2282794b11484b0a2812355095c6928695a454997964d44c464
v9_image=ghcr.io/widlakolak/workdone/backend@sha256:c7eb3e111ec66f37e37b6c45d04f3b7b388e1eb3f24c496df98cf4653668c392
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
        -v "$scratch:/fixture" "$database_image" -ec 'rm -rf /fixture/postgres /fixture/restored /fixture/restored-v9' >/dev/null 2>&1 || true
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
    environment:
      LOGGING_LEVEL_ORG_FLYWAYDB: INFO
    healthcheck:
      interval: 2s
networks:
  app:
    internal: true
YAML
openssl genpkey -algorithm ED25519 -out "$scratch/discord-key.pem"
openssl pkey -in "$scratch/discord-key.pem" -pubout -outform DER -out "$scratch/discord-public.der"
public_key=$(tail -c 32 "$scratch/discord-public.der" | od -An -v -tx1 | tr -d ' \n')
cat > "$scratch/legacy.yml" <<YAML
services:
  backend-workdone:
    environment:
      DB_NAME: workdone_legacy
      DISCORD_PUBLIC_KEY: "$public_key"
      DISCORD_OWNER_ID: "101"
      DISCORD_GUILD_ID: "102"
      DISCORD_INTERACTION_CHANNEL_ID: "103"
YAML
for version in 6 7 8; do
    cat > "$scratch/v$version.yml" <<YAML
services:
  backend-workdone:
    environment:
      SPRING_FLYWAY_TARGET: "$version"
YAML
done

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
    [ "$actual" = "$expected" ] || fail "database assertion failed ($1 ${2:-})"
}

request() {
    expected=$1
    shift
    compose exec -T backend-workdone wget -q -Y off -S -O - "$@" > "$scratch/response" 2> "$scratch/headers" || true
    grep -Eq "HTTP/[0-9.]+ $expected([[:space:]]|$)" "$scratch/headers" || fail "expected HTTP $expected"
}

verify_flyway() {
    compose logs --no-color backend-workdone | grep -Eq "Successfully validated $1 migration(s)?[[:space:]]" \
        || fail "Flyway validation of $1 migrations was not observed"
}

expect_migrations() {
    expected=$1
    database=$2
    expect_sql "$expected" "$database" -c \
        "SELECT count(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL"
    expect_sql 0 "$database" -c 'SELECT count(*) FROM flyway_schema_history WHERE NOT success'
}

send_interaction() {
    interaction_id=$1
    custom_id=$2
    body=$(printf '{"id":"%s","type":3,"guild_id":"102","channel_id":"103","member":{"user":{"id":"%s"}},"data":{"custom_id":"%s"}}' \
        "$interaction_id" "${3:-101}" "$custom_id")
    timestamp=$(date +%s)
    printf '%s%s' "$timestamp" "$body" > "$scratch/discord-input"
    openssl pkeyutl -sign -rawin -inkey "$scratch/discord-key.pem" -in "$scratch/discord-input" -out "$scratch/discord-signature"
    signature=$(od -An -v -tx1 "$scratch/discord-signature" | tr -d ' \n')
    request "${4:-200}" --header="X-Signature-Ed25519: $signature" --header="X-Signature-Timestamp: $timestamp" \
        --header='Content-Type: application/json' --post-data="$body" "$health/api/discord/interactions"

}

send_decision() {
    send_interaction "$1" "$3|https://fixture.invalid/$2"
}

update_legacy_status() {
    send_decision "$1" "$2" "$3"
    expect_sql "$4" workdone_legacy -c "SELECT status FROM job_offers WHERE fingerprint='fixture-$2'"
}

legacy_compose() {
    compose -f "$scratch/legacy.yml" "$@"
}

snapshot_legacy() {
    sql workdone_legacy -f - < "$infra/test/v7-snapshot.sql"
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
verify_flyway 10
expect_migrations 10 workdone_clean
expect_sql 9 workdone_clean -c 'SELECT count(*) FROM search_profile'
expect_sql 9 workdone_clean -c 'SELECT count(*) FROM search_profile_revision'
expect_sql 1 workdone_clean -c 'SELECT count(*) FROM configuration_revision'
expect_sql 9 workdone_clean -c 'SELECT count(*) FROM configuration_search_profile'
expect_sql 0 workdone_clean -c 'SELECT count(*) FROM candidate_profile_version'
expect_sql "$vector_version" workdone_clean -c "SELECT extversion FROM pg_extension WHERE extname='vector'"
expect_sql 0 workdone_clean -c "SELECT '[1,2]'::vector <-> '[1,2]'::vector"
printf 'PostgreSQL %s with pgvector %s.\n' "$(sql workdone_clean -c 'SHOW server_version')" "$vector_version"
compose logs --no-color > "$scratch/app.log" 2>&1 || fail 'cannot inspect clean startup logging'
if compose run --rm --no-deps -T -e WORKDONE_OWNER_TOKEN=invalid backend-workdone \
    > "$scratch/invalid-owner.log" 2>&1; then
    fail 'backend accepted an invalid production owner token'
fi
grep -Fq 'Production requires a valid WORKDONE_OWNER_TOKEN' "$scratch/invalid-owner.log" \
    || fail 'invalid owner token did not trigger the startup guard'
sql workdone_clean -c 'CREATE DATABASE workdone_unmanaged' >/dev/null
sql workdone_unmanaged -c 'CREATE TABLE unmanaged_fixture (id integer)' >/dev/null
if compose run --rm --no-deps -T -e DB_NAME=workdone_unmanaged backend-workdone \
    > "$scratch/unmanaged.log" 2>&1; then
    fail 'backend accepted a non-empty schema without history'
fi
grep -Fq 'no schema history table' "$scratch/unmanaged.log" || fail 'non-empty schema was not refused by Flyway'
expect_sql t workdone_unmanaged -c "SELECT to_regclass('flyway_schema_history') IS NULL"
printf 'Clean initialization, migrations, production health, authentication and profile permissions verified.\n'

local_docker image inspect "$previous_image" >/dev/null 2>&1 || local_docker pull "$previous_image" >/dev/null \
    || fail 'pinned PR #5 backend image is unavailable'
local_docker image inspect "$v9_image" >/dev/null 2>&1 || local_docker pull "$v9_image" >/dev/null \
    || fail 'pinned PR #7 backend image is unavailable'
sql workdone_clean -c 'CREATE DATABASE workdone_legacy' >/dev/null || fail 'cannot create migration fixture'
WORKDONE_BACKEND_IMAGE=$previous_image legacy_compose -f "$scratch/v6.yml" up -d --wait --wait-timeout 180 --pull never \
    --no-deps backend-workdone > "$scratch/up.log" 2>&1 || fail 'V6 fixture did not become healthy'
expect_migrations 6 workdone_legacy
sql workdone_legacy >/dev/null <<'SQL'
INSERT INTO job_offers (fingerprint, source_url, content, status, matching_score, priority_score) VALUES
  ('fixture-applied', 'https://fixture.invalid/applied', 'legacy text', 'APPLIED', 75.5, 86.5),
  ('fixture-rejected', 'https://fixture.invalid/rejected', 'legacy text', 'REJECTED', 49, 50),
  ('fixture-new', 'https://fixture.invalid/new', 'legacy text', 'NEW', 53, NULL);
INSERT INTO ai_analysis_cache (fingerprint, ai_score, reasoning, model_name)
  VALUES ('fixture-applied', 81, 'historical fixture', 'fixture-model');
INSERT INTO embedding_cache (text_hash, vector) VALUES ('fixture-embedding', array_fill(1::real, ARRAY[1024])::vector);
SQL

WORKDONE_BACKEND_IMAGE=$previous_image legacy_compose -f "$scratch/v7.yml" up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'V7 fixture did not become healthy'
expect_migrations 7 workdone_legacy
expect_sql t workdone_legacy -c "SELECT count(*) = 3 AND
  bool_and(raw_description = 'legacy text') AND
  count(*) FILTER (WHERE status='APPLIED' AND matching_score=75.5 AND priority_score=86.5) = 1 AND
  count(*) FILTER (WHERE status='REJECTED' AND matching_score=49 AND priority_score=50) = 1 AND
  count(*) FILTER (WHERE status='NEW' AND matching_score=53 AND priority_score IS NULL) = 1 FROM job_offers"
expect_sql t workdone_legacy -c "SELECT count(*) = 1 FROM ai_analysis_cache WHERE fingerprint='fixture-applied' AND ai_score=81"
expect_sql t workdone_legacy -c "SELECT count(*) = 1 FROM embedding_cache WHERE text_hash='fixture-embedding' AND vector_dims(vector)=1024"
printf 'V6 to V7 preserved offer decisions, NULL priority and historical caches.\n'

sql workdone_legacy -f - < "$infra/test/v7-fixture.sql" >/dev/null
expect_sql 11 workdone_legacy -c 'SELECT count(*) FROM job_offers'
snapshot_legacy > "$scratch/before-v8.json"

WORKDONE_BACKEND_IMAGE=$previous_image legacy_compose -f "$scratch/v8.yml" up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'V8 fixture did not become healthy'
expect_migrations 8 workdone_legacy
snapshot_legacy > "$scratch/after-v8.json"
cmp -s "$scratch/before-v8.json" "$scratch/after-v8.json" || fail 'V8 changed existing rows or migration history'
expect_sql t workdone_legacy -f - < "$infra/test/legacy-mapping.sql"
expect_sql t workdone_legacy -f - < "$infra/test/v8-empty.sql"
sql workdone_legacy -f - < "$infra/test/v8-constraints.sql" >/dev/null
printf 'V7 to V8 preserved all 11 offers and verified the historical fixture and V8 constraints.\n'

WORKDONE_BACKEND_IMAGE=$previous_image legacy_compose up -d --wait --wait-timeout 180 --pull never \
    --no-deps backend-workdone > "$scratch/up.log" 2>&1 || fail 'previous backend did not start on V8'
verify_flyway 8
request 200 --header="$owner" "$health/api/admin/config/status"
update_legacy_status 1001 writer-v8 applied APPLIED
sql workdone_legacy >/dev/null <<'SQL'
INSERT INTO job_offers (fingerprint, source_url, status) VALUES
    ('fixture-ambiguous-1', 'HTTPS://ambiguous.test/job', 'APPLIED'),
    ('fixture-ambiguous-2', 'https://ambiguous.test/job', 'REJECTED');
SQL
expect_sql t workdone_legacy -f - < "$infra/test/v8-empty.sql"
legacy_compose stop backend-workdone > "$scratch/stop.log" 2>&1 || fail 'cannot stop previous writer before cutover'

snapshot_cutover() {
    snapshot_legacy
    sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='8'"
}

snapshot_cutover > "$scratch/before-v9.json"
compose exec -T postgres-workdone pg_dump --format=custom -U fixture -d workdone_legacy > "$scratch/v8.dump"
compose exec -T postgres-workdone pg_restore --list < "$scratch/v8.dump" >/dev/null
WORKDONE_BACKEND_IMAGE=$v9_image legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'V9 fixture did not become healthy'
verify_flyway 9
expect_migrations 9 workdone_legacy
snapshot_cutover > "$scratch/after-v9.json"
cmp -s "$scratch/before-v9.json" "$scratch/after-v9.json" || fail 'V9 changed existing rows or migration history'
expect_sql t workdone_legacy -f - < "$infra/test/v9-backfill.sql"
printf 'V8 to V9 preserved 13 original offers, caches and V1–V8. The cutover captured the final PR #5 decisions.\n'
sql workdone_legacy -c "SELECT 'V9 relation bytes for 13 offers (lifecycle, revision, URL alias): ' ||
  concat_ws(', ', pg_total_relation_size('offer_lifecycle'), pg_total_relation_size('offer_content_revision'),
    pg_total_relation_size('offer_url_alias'))"

send_decision 1002 writer-restart reject
expect_sql REJECTED workdone_legacy -c "SELECT l.user_decision FROM offer_lifecycle l JOIN job_offers o ON o.id=l.offer_id WHERE o.fingerprint='fixture-writer-restart'"
expect_sql NEW workdone_legacy -c "SELECT status FROM job_offers WHERE fingerprint='fixture-writer-restart'"
sql workdone_legacy -f - < "$infra/test/v9-configuration-fixture.sql" >/dev/null

snapshot_v9() {
    snapshot_cutover
    sql workdone_legacy -f - < "$infra/test/v9-configuration-snapshot.sql"
}

legacy_compose stop backend-workdone > "$scratch/stop.log" 2>&1 || fail 'cannot stop PR #7 before the V10 cutover'
snapshot_v9 > "$scratch/before-v10.json"
compose exec -T postgres-workdone pg_dump --format=custom -U fixture -d workdone_legacy > "$scratch/v9.dump"
compose exec -T postgres-workdone pg_restore --list < "$scratch/v9.dump" >/dev/null
legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'V10 fixture did not become healthy'
verify_flyway 10
expect_migrations 10 workdone_legacy
snapshot_v9 > "$scratch/after-v10.json"
cmp -s "$scratch/before-v10.json" "$scratch/after-v10.json" || fail 'V10 changed V9 data or history'

config_url=$health/api/admin/config
request 401 "$config_url/active"
request 401 --header='Content-Type: application/json' --post-data='{}' "$config_url/revisions"
request 200 --header="$owner" "$config_url/active"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'active configuration can be cached'
request 200 --header="$owner" --post-data='param=semantic&value=73' "$config_url/update"
request 400 --header="$owner" --post-data='param=remote&value=unknown' "$config_url/update"
request 400 --header="$owner" --header='Content-Type: application/json' --post-data='{"ownerToken":"synthetic-excluded"}' "$config_url/revisions"
expect_sql 2 workdone_legacy -c 'SELECT count(*) FROM configuration_revision'
send_interaction 1020 'config|semantic|76'
send_interaction 1020 'config|semantic|78'
send_interaction 1021 'config|semantic|79' 999 403
expect_sql 3 workdone_legacy -c 'SELECT count(*) FROM configuration_revision'
expect_sql t workdone_legacy -c "SELECT (c.settings #>> '{legacy,thresholds,semantic}')::numeric=76
  FROM configuration_revision c JOIN active_configuration a USING(revision)"
expect_sql t workdone_legacy -c "SELECT bool_and(settings::text NOT LIKE '%synthetic-excluded%') FROM configuration_revision"
snapshot_v9 > "$scratch/after-config.json"
cmp -s "$scratch/before-v10.json" "$scratch/after-config.json" || fail 'Configuration writes changed offers, queue or historical data'

sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='10'" > "$scratch/v10-history.json"
legacy_compose up -d --wait --wait-timeout 180 --pull never --force-recreate \
    > "$scratch/up.log" 2>&1 || fail 'V10 stack did not become healthy after restart'
request 200 "$health/actuator/health"
verify_flyway 10
expect_migrations 10 workdone_legacy
sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='10'" > "$scratch/v10-restart.json"
cmp -s "$scratch/v10-history.json" "$scratch/v10-restart.json" || fail 'V10 was reapplied on restart'
request 200 --header="$owner" "$config_url/status"
grep -Eq '"semanticThreshold":76(\.0)?[,}]' "$scratch/response" || fail 'runtime settings were lost after restart'
expect_sql 3 workdone_legacy -c 'SELECT count(*) FROM configuration_revision'
expect_sql 9 workdone_legacy -c 'SELECT count(*) FROM search_profile_revision'
snapshot_v9 > "$scratch/after-restart.json"
cmp -s "$scratch/before-v10.json" "$scratch/after-restart.json" || fail 'V9 data did not survive the V10 restart'
printf 'V10 upgrade and restart preserved V9 data, leases and history. REST and signed Discord writes survived restart.\n'

fixture_jar=$(CDPATH= cd -P "$infra/../backend/build/libs" && pwd)/workdone-postgres-fixtures.jar
[ -r "$fixture_jar" ] || fail 'build postgresFixtures with Gradle before running smoke tests'
cp "$fixture_jar" "$scratch/fixture.jar"
chmod 644 "$scratch/fixture.jar"
run_java_probe() {
    probe_class=$1
    shift
    legacy_compose run --rm --no-deps -T --entrypoint java -v "$scratch/fixture.jar:/fixture.jar:ro" backend-workdone \
        -XX:ActiveProcessorCount=1 -Xmx192m -Dloader.path=/fixture.jar \
        -Dloader.main="$probe_class" \
        -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher "$@"
}
run_java_probe com.workdone.backend.configuration.PostgresConfigurationProbe
run_java_probe com.workdone.backend.joboffer.storage.PostgresOfferProbe

backend_before_restart=$(legacy_compose ps -q backend-workdone)
legacy_compose up -d --wait --wait-timeout 180 --pull never --force-recreate --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'backend did not restart with the deferred notification batch'
backend_after_restart=$(legacy_compose ps -q backend-workdone)
[ -n "$backend_before_restart" ] && [ -n "$backend_after_restart" ] \
    && [ "$backend_before_restart" != "$backend_after_restart" ] || fail 'backend was not recreated between batch runs'
request 200 "$health/actuator/health"
run_java_probe com.workdone.backend.joboffer.storage.PostgresOfferProbe resume-notification-batch

# The PR #7 backend can be healthy on V10 while using its own transient settings.
if WORKDONE_BACKEND_IMAGE=$v9_image legacy_compose up -d --wait --wait-timeout 180 --pull never \
    --no-deps backend-workdone > "$scratch/up.log" 2>&1; then
    request 200 "$health/actuator/health"
    before_pointer=$(sql workdone_legacy -c 'SELECT to_jsonb(a) FROM active_configuration a')
    request 200 --header="$owner" --post-data='param=semantic&value=78' "$config_url/update"
    expect_sql "$before_pointer" workdone_legacy -c 'SELECT to_jsonb(a) FROM active_configuration a'
    printf 'PR #7 accepted only a transient configuration update on V10. Image-only rollback is not configuration-compatible.\n'
else
    compose logs --no-color backend-workdone | grep -Eq 'Detected applied migration not resolved locally: 10([.]|$)' \
        || fail 'PR #7 backend failed on V10 for an unexpected reason'
    printf 'PR #7 rejected V10 during Flyway validation.\n'
fi

# A successful old-image start cannot imply write compatibility.
if WORKDONE_BACKEND_IMAGE=$previous_image legacy_compose up -d --wait --wait-timeout 180 --pull never \
    --no-deps backend-workdone > "$scratch/up.log" 2>&1; then
    request 200 "$health/actuator/health"
    send_decision 1003 writer-pr4 applied
    grep -Fq 'Action could not be completed' "$scratch/response" || fail 'previous writer was not refused at V9'
else
    compose logs --no-color backend-workdone | grep -Eq 'Detected applied migration not resolved locally: 9([.]|$)' \
        || fail 'previous backend failed for a reason other than Flyway rejecting V9'
fi
expect_sql NEW workdone_legacy -c "SELECT status FROM job_offers WHERE fingerprint='fixture-writer-pr4'"
if sql workdone_legacy -c "INSERT INTO job_offers (fingerprint, source_url) VALUES ('legacy-insert', 'https://fixture.invalid/legacy-insert')" \
    > "$scratch/legacy-insert.log" 2>&1; then fail 'legacy insert bypassed lifecycle and revision'; fi
grep -Fq 'requires the active lifecycle and URL alias' "$scratch/legacy-insert.log" || fail 'legacy insert failed for another reason'
printf 'V9 rejected legacy writes and restart preserved the backfill.\n'

compose logs --no-color >> "$scratch/app.log" 2>&1 || fail 'cannot inspect fixture logging'
for sensitive in "$owner_token" "$password" "$profile_text"; do
    if grep -Fq "$sensitive" "$scratch/app.log"; then fail 'synthetic secret or profile content appeared in logs'; fi
done

restore_fixture() {
    restore_directory=$1
    restore_archive=$2
    restore_image=$3
    legacy_compose down > "$scratch/down.log" 2>&1 || fail 'cannot stop the migrated fixture'
    mkdir "$restore_directory"
    WORKDONE_POSTGRES_DATA_DIR=$restore_directory DB_NAME=workdone_legacy legacy_compose up -d --wait --wait-timeout 180 \
        --pull never postgres-workdone > "$scratch/up.log" 2>&1 || fail 'restore cluster did not start'
    compose exec -T postgres-workdone pg_restore --exit-on-error --single-transaction --no-owner --no-acl \
        -U fixture -d workdone_legacy < "$restore_archive"
}

start_restored_backend() {
    WORKDONE_POSTGRES_DATA_DIR=$restore_directory DB_NAME=workdone_legacy WORKDONE_BACKEND_IMAGE=$restore_image \
        legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
        > "$scratch/up.log" 2>&1 || fail 'previous backend could not start from the restored cluster'
    request 200 "$health/actuator/health"
    request 200 --header="$owner" "$health/api/admin/config/status"
}

# Restore into fresh clusters and keep the original migrated PGDATA untouched.
restore_fixture "$scratch/restored-v9" "$scratch/v9.dump" "$v9_image"
snapshot_v9 > "$scratch/restored-v9.json"
cmp -s "$scratch/before-v10.json" "$scratch/restored-v9.json" || fail 'V9 restore did not match the pre-V10 snapshot'
start_restored_backend
verify_flyway 9
expect_migrations 9 workdone_legacy
send_decision 1030 writer-pr4 applied
expect_sql APPLIED workdone_legacy -c "SELECT l.user_decision FROM offer_lifecycle l JOIN job_offers o ON o.id=l.offer_id WHERE o.fingerprint='fixture-writer-pr4'"
printf 'Pre-cutover V9 backup restored to a fresh cluster. PR #7 validated V9 and accepted an authorized write.\n'

restore_fixture "$scratch/restored" "$scratch/v8.dump" "$previous_image"
snapshot_cutover > "$scratch/restored-v8.json"
cmp -s "$scratch/before-v9.json" "$scratch/restored-v8.json" || fail 'logical restore did not match the pre-V9 snapshot'
start_restored_backend
verify_flyway 8
expect_migrations 8 workdone_legacy
update_legacy_status 1004 writer-pr4 applied APPLIED
printf 'Pre-cutover V8 backup restored to a fresh cluster. PR #5 validated V8 and accepted an authorized write.\n'
