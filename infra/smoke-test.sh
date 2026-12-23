#!/bin/sh
set -eu

# Linux/CI fixture. Use the local daemon and keep every service on internal networks.
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
unset DB_NAME DB_USERNAME DB_PASSWORD WORKDONE_OWNER_TOKEN WORKDONE_PROFILE_HOST_DIR WORKDONE_PROFILE_PDF_TIMEOUT_SECONDS \
    WORKDONE_POSTGRES_DATA_DIR WORKDONE_POSTGRES_IMAGE WORKDONE_BACKEND_IMAGE WORKDONE_PROXY_NETWORK \
    WORKDONE_INGESTION_CRON WORKDONE_DIGEST_CRON WORKDONE_DISCORD_DISPATCHER_ENABLED DISCORD_TOKEN DISCORD_PUBLIC_KEY \
    DISCORD_OWNER_ID DISCORD_GUILD_ID DISCORD_CHANNEL_ID DISCORD_INTERACTION_CHANNEL_ID \
    DISCORD_INSTANT_ENABLED DISCORD_INSTANT_URL DISCORD_DIGEST_ENABLED DISCORD_DIGEST_URL \
    JOOBLE_API_KEY WORKDONE_JOOBLE_ENABLED WORKDONE_RSS_ENABLED WORKDONE_REMOTIVE_ENABLED WORKDONE_JOBICY_ENABLED \
    WORKDONE_RSS_WE_WORK_REMOTELY_ENABLED WORKDONE_RSS_REMOTE_OK_ENABLED WORKDONE_RSS_REQUEST_TIMEOUT \
    WORKDONE_RSS_MAX_RESPONSE_BYTES WORKDONE_SOLID_JOBS_ENABLED WORKDONE_SOLID_JOBS_CAMPAIGN \
    WORKDONE_SOLID_JOBS_DIVISIONS WORKDONE_SOLID_JOBS_SEARCH_TERMS WORKDONE_SOLID_JOBS_EXPERIENCES \
    WORKDONE_FREELANCEHUNT_ENABLED WORKDONE_FREELANCEHUNT_ACCESS_CONFIRMED FREELANCEHUNT_API_TOKEN \
    WORKDONE_FREELANCEHUNT_SKILL_IDS WORKDONE_FREELANCEHUNT_MAX_PAGES WORKDONE_FREELANCEHUNT_MAX_RESULTS \
    WORKDONE_FREELANCEHUNT_POLL_INTERVAL_MINUTES WORKDONE_EMPLOYER_CAREERS_ENABLED WORKDONE_EMPLOYER_CAREERS_BOARDS
export COMPOSE_REMOVE_ORPHANS=false

fail() {
    printf 'WorkDone smoke failed: %s\n' "$1" >&2
    exit 1
}

mode=full
if [ "${1:-}" = --mode ]; then
    mode=${2:-}
    case "$mode" in standard|full|legacy-cache) ;; *) fail 'unknown regression mode' ;; esac
    shift 2
fi
[ "$#" -le 3 ] || fail 'too many arguments'
case "${1:-}" in --*) fail 'unknown option' ;; esac
image=${1:?Usage: smoke-test.sh [--mode standard|full|legacy-cache] LOCAL_BACKEND_IMAGE [POSTGRES_FIXTURE_IMAGE [PGVECTOR_VERSION]]}
infra=$(CDPATH= cd -P "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
project=workdone-smoke-$$
database_image=${2:-pgvector/pgvector@sha256:feb68f4f15446397d8cac7f4fe48fe4586de83160d1fc48b46283312d1a33966}
case "$database_image" in
    ankane/pgvector@sha256:d3a9d8ac27bb7e05e333ef25b634d2625adaa85336ab729954b9e94859bf6fa7) vector_version=${3:-0.5.1} ;;
    *) vector_version=${3:-0.8.2} ;;
esac
[ "$mode" != legacy-cache ] || [ "$vector_version" = 0.8.2 ] || fail 'LEGACY cache requires the PostgreSQL 17 fixture'
owner_token=synthetic-owner-for-stage-02c-smoke
password=synthetic-db-password-for-02c
profile_text=synthetic-private-profile-02c
mkdir "$scratch/postgres" "$scratch/profile"
chmod 755 "$scratch/profile"
printf 'Skills\nJava, PostgreSQL\n%s\n' "$profile_text" > "$scratch/profile/fixture.txt"
touch -t 202001010000 "$scratch/profile/fixture.txt"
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

signed_compose() {
    compose -f "$scratch/discord.yml" "$@"
}

regression_compose() {
    if [ "$mode" = full ]; then
        legacy_compose "$@"
    else
        signed_compose "$@"
    fi
}

cleanup() {
    if ! compose down >/dev/null 2>&1; then
        printf 'Check disposable Compose project %s after the smoke test.\n' "$project" >&2
        return
    fi
    # PGDATA is owned by the database UID in the disposable bind mount.
    local_docker run --pull never --rm --network none --entrypoint sh \
        -v "$scratch:/fixture" "$database_image" -ec 'rm -rf /fixture/postgres /fixture/restored /fixture/restored-v9 /fixture/restored-v10 /fixture/restored-v11 /fixture/restored-v12' >/dev/null 2>&1 || true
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
cat > "$scratch/discord.yml" <<YAML
services:
  backend-workdone:
    environment:
      DISCORD_PUBLIC_KEY: "$public_key"
      DISCORD_OWNER_ID: "101"
      DISCORD_GUILD_ID: "102"
      DISCORD_INTERACTION_CHANNEL_ID: "103"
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
WORKDONE_GMAIL_HOST_TOKEN_FILE="$scratch/credentials.json" WORKDONE_GMAIL_HOST_CURSOR_DIR="$scratch/cursors" \
    WORKDONE_GMAIL_MAILBOX_KEY=fixture WORKDONE_GMAIL_SOURCES=linkedin,indeed \
    base_compose -f "$infra/docker-compose.gmail.yml" config --format json > "$scratch/gmail.json" 2>/dev/null \
    || fail 'cannot render optional Gmail override'
compose config --format json > "$scratch/isolated.json" 2>/dev/null || fail 'cannot render isolated fixture'
python3 - "$scratch" <<'PY'
import json
import sys
from pathlib import Path, PurePosixPath

fixture = Path(sys.argv[1])
base, proxy, isolated = (json.loads((fixture / (name + ".json")).read_text())
                         for name in ("base", "proxy", "isolated"))
database, backend = "postgres-workdone", "backend-workdone"
assert set(base["services"]) == {database, backend}
gmail = json.loads((fixture / "gmail.json").read_text())
assert set(gmail["services"]) == set(base["services"])
app = gmail["services"][backend]
assert app["read_only"]
assert not any("GMAIL" in key for key in base["services"][backend]["environment"])
assert app["environment"]["WORKDONE_GMAIL_ENABLED"] == "true"
assert app["environment"]["WORKDONE_GMAIL_SOURCES"] == "linkedin,indeed"
mounts = {v["target"]: v for v in app["volumes"]}
assert len(mounts) == len(base["services"][backend]["volumes"]) + 2
token = mounts[app["environment"]["WORKDONE_GMAIL_TOKEN_FILE"]]
cursor = mounts[str(PurePosixPath(app["environment"]["WORKDONE_GMAIL_IMPORT_CURSOR_FILE"]).parent)]
assert token["read_only"] and not cursor.get("read_only", False)
assert token["source"] == str(fixture / "credentials.json") and cursor["source"] == str(fixture / "cursors")
assert all(v["type"] == "bind" and not v.get("bind", {}).get("create_host_path", False) for v in (token, cursor))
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
    assert all(env[f"WORKDONE_OFFER_AI_{provider}_ENABLED"] == "false" for provider in ("GROQ", "OPENAI", "GEMINI", "OPENROUTER"))
    assert not any(key.startswith("WORKDONE_OFFER_AI_") and key.endswith("_API_KEY") for key in env)
    assert all(env[name] == "false" for name in (
        "WORKDONE_DISCORD_DISPATCHER_ENABLED", "DISCORD_INSTANT_ENABLED", "DISCORD_DIGEST_ENABLED", "WORKDONE_JOOBLE_ENABLED",
        "WORKDONE_RSS_ENABLED", "WORKDONE_REMOTIVE_ENABLED", "WORKDONE_JOBICY_ENABLED", "WORKDONE_SOLID_JOBS_ENABLED", "WORKDONE_FREELANCEHUNT_ENABLED", "WORKDONE_FREELANCEHUNT_ACCESS_CONFIRMED", "WORKDONE_EMPLOYER_CAREERS_ENABLED"))
    assert env["WORKDONE_EMPLOYER_CAREERS_BOARDS"] == "[]"
    assert env["WORKDONE_RSS_WE_WORK_REMOTELY_ENABLED"] == "true"
    assert env["WORKDONE_RSS_REMOTE_OK_ENABLED"] == "false"
    assert env["WORKDONE_RSS_REQUEST_TIMEOUT"] == "8s" and env["WORKDONE_RSS_MAX_RESPONSE_BYTES"] == "2097152"
    assert all(not env[name] for name in ("DISCORD_TOKEN", "DISCORD_PUBLIC_KEY", "DISCORD_INSTANT_URL",
                                          "DISCORD_DIGEST_URL", "JOOBLE_API_KEY", "FREELANCEHUNT_API_TOKEN"))
assert "reverse-proxy" not in base["networks"]
assert proxy["networks"]["reverse-proxy"]["external"]
assert proxy["services"][backend]["networks"]["reverse-proxy"]["aliases"] == ["workdone-backend"]
assert all(network.get("internal") for network in isolated["networks"].values())
print("Compose topology, required settings and disabled integrations verified.")
PY

local_docker image inspect "$database_image" >/dev/null 2>&1 ||
    local_docker pull "$database_image" >/dev/null || fail 'pinned pgvector image is unavailable'
clean_stack=signed_compose
if [ "$mode" != standard ]; then clean_stack=compose; fi
"$clean_stack" up -d --wait --wait-timeout 180 --pull never --no-build > "$scratch/up.log" 2>&1 \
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
    if ! grep -Eq "HTTP/[0-9.]+ $expected([[:space:]]|$)" "$scratch/headers"; then
        actual=$(sed -n 's/^ *HTTP\/[0-9.]* \([0-9][0-9][0-9]\).*/\1/p' "$scratch/headers" | tail -1)
        fail "expected HTTP $expected, received ${actual:-no HTTP response}"
    fi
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

run_java_probe_on() (
    stack=$1
    probe_class=$2
    shift 2
    fixture_jar=${WORKDONE_POSTGRES_FIXTURES_JAR:-$infra/../backend/build/libs/workdone-postgres-fixtures.jar}
    [ -r "$fixture_jar" ] || fail 'build postgresFixtures with Gradle before running smoke tests'
    if [ ! -f "$scratch/fixture.jar" ]; then
        cp "$fixture_jar" "$scratch/fixture.jar"
        chmod 644 "$scratch/fixture.jar"
    fi
    "$stack" run --rm --no-deps -T --entrypoint java -v "$scratch/fixture.jar:/fixture.jar:ro" backend-workdone \
        -XX:ActiveProcessorCount=1 -Xmx192m -Dloader.path=/fixture.jar \
        -Dloader.main="$probe_class" \
        -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher "$@"
)

if [ "$mode" = legacy-cache ]; then
    expect_migrations 33 workdone_clean
    expect_sql "$vector_version" workdone_clean -c "SELECT extversion FROM pg_extension WHERE extname='vector'"
    run_java_probe_on compose com.workdone.backend.joboffer.orchestration.PostgresMatchingProbe legacy-inference
    exit 0
fi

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

snapshot_regression() {
    sql "$regression_database" -f - < "$infra/test/v7-snapshot.sql"
    sql "$regression_database" -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='8'"
    sql "$regression_database" -f - < "$infra/test/v9-configuration-snapshot.sql"
}

health=http://127.0.0.1:8080
owner="X-WorkDone-Owner-Token: $owner_token"
request 200 "$health/actuator/health"
grep -Fxq '{"status":"UP"}' "$scratch/response" || fail 'health exposes unexpected information'
request 401 "$health/api/admin/config/status"
request 401 --header='X-WorkDone-Owner-Token: invalid' "$health/api/admin/config/status"
request 200 --header="$owner" "$health/api/admin/config/status"
request 401 "$health/api/admin/ai/status"
for view in status budgets cache attempts unresolved; do
    request 200 --header="$owner" "$health/api/admin/ai/$view"
    grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail "AI $view can be cached"
done
expect_sql 0 workdone_clean -c 'SELECT count(*) FROM offer_ai_account'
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
assert report["scanType"] == "MANUAL" and report["aiCached"] == 0
assert report["providers"] == {} and report["waitingForCandidateApproval"]
PYTEST
request 401 "$health/actuator/env"
request 401 --post-data='{"type":1}' "$health/api/discord/interactions"
request 401 --post-data='' "$health/api/profile/rebuild"
request 404 --header="$owner" "$health/api/profile/active"
request 200 --header="$owner" "$health/api/profile/status"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'profile status can be cached'
compose exec -T backend-workdone sh -ec 'test "$(id -u)" = 10001 && test ! -w /data/workdone/profile-input' \
    || fail 'backend UID or read-only profile mount is incorrect'
verify_flyway 33
expect_migrations 33 workdone_clean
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

if [ "$mode" = full ]; then
    regression_database=workdone_legacy
    . "$infra/test/historical-smoke.sh"
    prepare_historical_fixture
else
    regression_database=workdone_clean
    sql "$regression_database" -f - < "$infra/test/current-offer-fixture.sql" >/dev/null
fi
snapshot_regression > "$scratch/before-config.json"

config_url=$health/api/admin/config
request 401 "$config_url/active"
request 401 --header='Content-Type: application/json' --post-data='{}' "$config_url/revisions"
request 200 --header="$owner" "$config_url/active"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'active configuration can be cached'
request 200 --header="$owner" --post-data='param=semantic&value=73' "$config_url/update"
request 400 --header="$owner" --post-data='param=remote&value=unknown' "$config_url/update"
request 400 --header="$owner" --header='Content-Type: application/json' --post-data='{"ownerToken":"synthetic-excluded"}' "$config_url/revisions"
expect_sql 2 "$regression_database" -c 'SELECT count(*) FROM configuration_revision'
send_interaction 1020 'config|semantic|76'
send_interaction 1020 'config|semantic|78'
send_interaction 1021 'config|semantic|79' 999 403
expect_sql 3 "$regression_database" -c 'SELECT count(*) FROM configuration_revision'
expect_sql t "$regression_database" -c "SELECT (c.settings #>> '{legacy,thresholds,semantic}')::numeric=76
  FROM configuration_revision c JOIN active_configuration a USING(revision)"
expect_sql t "$regression_database" -c "SELECT bool_and(settings::text NOT LIKE '%synthetic-excluded%') FROM configuration_revision"
snapshot_regression > "$scratch/after-config.json"
cmp -s "$scratch/before-config.json" "$scratch/after-config.json" || fail 'Configuration writes changed offers, queue or historical data'

offers_url=$health/api/admin/offers
manual_json='Content-Type: application/json'
manual_post() {
    request "$1" --header="$owner" --header="$manual_json" --post-data="$2" "$offers_url/$3"
}
read_json_field() {
    python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$scratch/response" "$1"
}

request 401 --header="$manual_json" --post-data='{}' "$offers_url/import"
request 401 --header='X-WorkDone-Owner-Token: invalid' "$offers_url/imports"
manual_post 400 '{}' import
manual_post 400 '{"sourceUrl":"https://synthetic-user:synthetic-password@example.test/"}' import
manual_post 400 '{"sourceUrl":"https://jobs.test/manual","notificationState":"SENT"}' import
manual_post 413 "$(python3 -c 'print(" " * 65537, end="")')" import
manual_post 202 '{"sourceUrl":"https://jobs.test/manual-durable?job=5#details"}' import
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'manual draft creation can be cached'
manual_draft=$(read_json_field importId)
cp "$scratch/response" "$scratch/manual-draft.json"
manual_post 202 '{"sourceUrl":"HTTPS://JOBS.TEST/manual-durable?job=5#details"}' import
[ "$(read_json_field importId)" = "$manual_draft" ] || fail 'URL-only draft was duplicated'
expect_sql 0 "$regression_database" -c "SELECT count(*) FROM offer_content_revision WHERE provenance='MANUAL'"
expect_sql 0 "$regression_database" -c "SELECT count(*) FROM offer_url_alias WHERE source_url LIKE '%manual-durable%'"

sql "$regression_database" -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='33'" > "$scratch/v33-history.json"
regression_compose up -d --wait --wait-timeout 180 --pull never --force-recreate \
    > "$scratch/up.log" 2>&1 || fail 'V33 stack did not become healthy after restart'
request 200 "$health/actuator/health"
verify_flyway 33
expect_migrations 33 "$regression_database"
sql "$regression_database" -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='33'" > "$scratch/v33-restart.json"
cmp -s "$scratch/v33-history.json" "$scratch/v33-restart.json" || fail 'V33 was reapplied on restart'
request 200 --header="$owner" "$config_url/status"
grep -Eq '"semanticThreshold":76(\.0)?[,}]' "$scratch/response" || fail 'runtime settings were lost after restart'
expect_sql 3 "$regression_database" -c 'SELECT count(*) FROM configuration_revision'
expect_sql 9 "$regression_database" -c 'SELECT count(*) FROM search_profile_revision'
snapshot_regression > "$scratch/after-restart.json"
cmp -s "$scratch/before-config.json" "$scratch/after-restart.json" || fail 'fixture data did not survive the V33 restart'
printf 'REST and signed Discord writes survived restart without changing offer data, leases or history.\n'

request 200 --header="$owner" "$offers_url/imports/$manual_draft"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'manual draft read can be cached'
python3 - "$scratch/manual-draft.json" "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

before, after = (json.loads(Path(path).read_text()) for path in sys.argv[1:])
assert before == after["result"] and before["state"] == "DRAFT" and before["draftVersion"] == 1
assert before["missing"] == ["DESCRIPTION_OR_STRUCTURED_DETAILS"]
assert after["draft"]["sourceUrl"] == before["sourceUrl"]
PYTEST

manual_body='{"sourcePlatform":"Synthetic board","title":"Synthetic tooling project","company":"Studio Demo","description":"Zadania: rozwój narzędzia Java, testy i dokumentacja. Kontakt syntetyczny manual-contact@example.test.","employerLocation":"Prague","candidateLocation":"Worldwide","workMode":"REMOTE","employmentTypes":["FREELANCE"],"opportunityType":"FREELANCE_PROJECT","project":{"scope":"Testy integracyjne i dokumentacja","estimatedHours":24,"estimatedDurationDays":7,"applicationDeadline":"2035-01-01","deliveryDeadline":"2035-01-10"},"seniority":"MID","salary":{"minimum":1500,"maximum":2000,"currency":"PLN","period":"FIXED_PROJECT","basis":"INVOICE","vat":"EXCLUDED"},"publishedDate":"2024-02-29","technologies":["Java","PostgreSQL"]}'
manual_post 201 "$manual_body" "imports/$manual_draft/complete?expectedDraftVersion=1"
manual_offer=$(read_json_field offerId)
manual_revision=$(read_json_field offerRevision)
[ "$(read_json_field state)" = COMPLETED ] || fail 'manual draft did not complete'
manual_post 200 "$manual_body" "imports/$manual_draft/complete?expectedDraftVersion=1"
[ "$(read_json_field offerId)" = "$manual_offer" ] && [ "$(read_json_field offerRevision)" = "$manual_revision" ] \
    || fail 'draft retry did not reuse the completed observation'
manual_post 409 '{}' "imports/$manual_draft/complete?expectedDraftVersion=1"
request 200 --header="$owner" "$offers_url/imports?limit=1"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'manual import list can be cached'
request 400 --header="$owner" "$offers_url/imports?limit=51"
request 404 --header="$owner" "$offers_url/imports/12345678-4321-4321-4321-123456789012"
request 200 "$health/actuator/health"
grep -Fxq '{"status":"UP"}' "$scratch/response" || fail 'health exposes manual import data'
expect_sql t "$regression_database" -c "SELECT r.provenance='MANUAL' AND r.published_at IS NULL
  AND r.source_date='2024-02-29' AND r.ingestion_provider IS NULL AND l.processing_state='PENDING'
  AND l.attempts=0 AND NOT l.notifications_allowed AND l.notification_state='NOT_SENT'
  FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id WHERE l.offer_id='$manual_offer'"
expect_sql 0 "$regression_database" -c "SELECT count(*) FROM offer_provider_identity WHERE offer_id='$manual_offer'"

run_java_probe() {
    run_java_probe_on regression_compose "$@"
}
run_java_probe com.workdone.backend.configuration.PostgresConfigurationProbe
run_java_probe com.workdone.backend.joboffer.ingestion.employer.PostgresEmployerProbe
run_java_probe com.workdone.backend.joboffer.storage.PostgresOfferProbe wait-for-profile

preview_ref=$(sql "$regression_database" -c "
    SELECT l.offer_id || '/revisions/' || l.current_revision_id
    FROM offer_lifecycle l WHERE actionable_url='https://jobs.test/waiting-for-approval'")
eligibility_url=$health/api/admin/eligibility/$preview_ref
config_revision=$(sql "$regression_database" -c "
    SELECT max(ref.configuration_revision) FROM configuration_search_profile ref
    JOIN search_profile_revision r ON r.search_profile_id=ref.search_profile_id
        AND r.revision=ref.search_profile_revision
    WHERE (r.settings->>'enabled')::boolean")
preview_snapshot() {
    sql "$regression_database" -c "
        SELECT jsonb_build_array(
            (SELECT to_jsonb(l) FROM offer_lifecycle l WHERE actionable_url='https://jobs.test/waiting-for-approval'),
            (SELECT count(*) FROM offer_assessment),
            (SELECT to_jsonb(a) FROM active_configuration a),
            (SELECT to_jsonb(p) FROM active_candidate_profile p))"
}
preview_snapshot > "$scratch/eligibility-before.json"
request 401 "$eligibility_url"
request 200 --header="$owner" "$eligibility_url"
grep -Eq '"profiles":\[\]' "$scratch/response" || fail 'Disabled profiles were evaluated'
request 200 --header="$owner" "$eligibility_url?configurationRevision=$config_revision"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'eligibility preview can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

preview = json.loads(Path(sys.argv[1]).read_text())
assert len(preview["profiles"]) == 2, preview
assert all(p["eligibility"]["outcome"] == "REVIEW_REQUIRED" and not p["eligibility"]["instantAllowed"]
           for p in preview["profiles"]), preview
PYTEST
preview_snapshot > "$scratch/eligibility-after.json"
cmp -s "$scratch/eligibility-before.json" "$scratch/eligibility-after.json" || fail 'Eligibility preview mutated stored state'
printf 'Owner-only eligibility preview evaluated explicit profile revisions without writes.\n'

manual_preview=$health/api/admin/eligibility/$manual_offer/revisions/$manual_revision
manual_snapshot() {
    preview_snapshot
    sql "$regression_database" -c "
        SELECT jsonb_build_array(to_jsonb(l), to_jsonb(r), to_jsonb(i)) FROM offer_lifecycle l
        JOIN offer_content_revision r ON r.id=l.current_revision_id JOIN manual_offer_import i ON i.offer_id=l.offer_id
        WHERE l.offer_id='$manual_offer'"
}
manual_snapshot > "$scratch/manual-before-preview.json"
request 200 --header="$owner" "$manual_preview?configurationRevision=$config_revision"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'manual eligibility can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

profiles = json.loads(Path(sys.argv[1]).read_text())["profiles"]
assert profiles
for profile in profiles:
    evidence = profile["eligibility"]
    assert evidence["work"]["modes"] == ["REMOTE"] and evidence["work"]["employerLocation"] == "Prague"
    assert evidence["work"]["candidateLocation"] == "Worldwide"
    assert evidence["requirements"]["seniority"] == "MID"
    assert evidence["opportunityType"] == "FREELANCE_PROJECT"
    project = evidence["opportunity"]["project"]
    assert project["estimatedHours"] == 24 and project["estimatedDurationDays"] == 7
    assert project["applicationDeadline"] == "2035-01-01" and project["deliveryDeadline"] == "2035-01-10"
    assert evidence["salary"]["alternatives"][0]["source"] == "MANUAL_FIELDS"
    assert evidence["salary"]["alternatives"][0]["contract"] == "FREELANCE"
    assert evidence["salary"]["alternatives"][0]["minimum"] == 1500
PYTEST
manual_snapshot > "$scratch/manual-after-preview.json"
cmp -s "$scratch/manual-before-preview.json" "$scratch/manual-after-preview.json" || fail 'Manual preview mutated persisted state'
printf 'Authenticated manual offers, draft restart and completion, limits and read-only eligibility verified.\n'

solid_ref=$(sql "$regression_database" -c "
    SELECT offer_id || '/revisions/' || current_revision_id FROM offer_lifecycle
    WHERE offer_id IN (SELECT offer_id FROM offer_provider_identity WHERE provider_namespace='solid_jobs'
      AND external_id='synthetic-stage-04d')")
solid_id=${solid_ref%%/*}
[ -n "$solid_id" ] || fail 'SOLID.Jobs fixture has no stored revision'
solid_snapshot() {
    sql "$regression_database" -c "
        SELECT jsonb_build_array(to_jsonb(l), to_jsonb(r), (SELECT to_jsonb(a) FROM active_configuration a),
            (SELECT to_jsonb(p) FROM active_candidate_profile p), (SELECT count(*) FROM offer_assessment))
        FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id WHERE l.offer_id='$solid_id'"
}
solid_snapshot > "$scratch/solid-before-preview.json"
request 200 --header="$owner" "$health/api/admin/eligibility/$solid_ref?configurationRevision=$config_revision"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'SOLID.Jobs eligibility preview can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

profiles = json.loads(Path(sys.argv[1]).read_text())["profiles"]
assert profiles
for profile in profiles:
    evidence = profile["eligibility"]
    assert evidence["work"]["modes"] == ["REMOTE"] and evidence["requirements"]["seniority"] == "MID"
    alternatives = evidence["salary"]["alternatives"]
    assert [(a["contract"], a["period"]) for a in alternatives] == [
        ("EMPLOYMENT", "MONTHLY"), ("BUSINESS_TO_BUSINESS", "HOURLY")]
    assert all(a.get("basis") is None and a.get("vat") is None for a in alternatives)
PYTEST
solid_snapshot > "$scratch/solid-after-preview.json"
cmp -s "$scratch/solid-before-preview.json" "$scratch/solid-after-preview.json" || fail 'SOLID.Jobs preview mutated stored state'
printf 'SOLID.Jobs PostgreSQL and read-only eligibility verified.\n'

freelance_ref=$(sql "$regression_database" -c "
    SELECT offer_id || '/revisions/' || current_revision_id FROM offer_lifecycle
    WHERE actionable_url='https://freelancehunt.com/project/integration/41004.html'")
freelance_id=${freelance_ref%%/*}
[ -n "$freelance_id" ] || fail 'Freelancehunt fixture has no stored revision'
freelance_snapshot() {
    preview_snapshot
    sql "$regression_database" -c "
        SELECT jsonb_build_array(to_jsonb(l), to_jsonb(r))
        FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id WHERE l.offer_id='$freelance_id'"
}
freelance_snapshot > "$scratch/freelance-before-preview.json"
request 200 --header="$owner" "$health/api/admin/eligibility/$freelance_ref?configurationRevision=$config_revision"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'Freelancehunt eligibility preview can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

profiles = json.loads(Path(sys.argv[1]).read_text())["profiles"]
assert profiles
for profile in profiles:
    evidence = profile["eligibility"]
    assert evidence["opportunityType"] == "FREELANCE_PROJECT"
    assert evidence["opportunity"]["project"]["applicationDeadline"] == "2035-01-01T10:00:00Z"
    assert evidence["work"].get("candidateLocation") is None
    budget, = evidence["salary"]["alternatives"]
    assert budget["source"] == "ADVERTISED_PROJECT_BUDGET"
    assert budget["minimum"] == 500 and budget["currency"] == "EUR"
    assert all(budget.get(field) is None for field in ("basis", "period", "vat"))
PYTEST
freelance_snapshot > "$scratch/freelance-after-preview.json"
cmp -s "$scratch/freelance-before-preview.json" "$scratch/freelance-after-preview.json" || fail 'Freelancehunt preview mutated stored state'
printf 'Freelancehunt PostgreSQL and read-only advertised budget verified.\n'

employer_ref=$(sql "$regression_database" -c "
    SELECT offer_id || '/revisions/' || current_revision_id FROM offer_lifecycle
    WHERE actionable_url='https://jobs.ashbyhq.com/synthetic-ats/backend'")
employer_id=${employer_ref%%/*}
[ -n "$employer_id" ] || fail 'Employer fixture has no stored revision'
employer_snapshot() {
    preview_snapshot
    sql "$regression_database" -c "
        SELECT jsonb_build_array(to_jsonb(l), to_jsonb(r))
        FROM offer_lifecycle l JOIN offer_content_revision r ON r.id=l.current_revision_id WHERE l.offer_id='$employer_id'"
}
employer_snapshot > "$scratch/employer-before-preview.json"
request 401 "$health/api/admin/eligibility/$employer_ref"
request 200 --header="$owner" "$health/api/admin/eligibility/$employer_ref?configurationRevision=$config_revision"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'Employer eligibility preview can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

profiles = json.loads(Path(sys.argv[1]).read_text())["profiles"]
assert profiles
for profile in profiles:
    evidence = profile["eligibility"]
    assert evidence["opportunityType"] == "EMPLOYMENT"
    assert evidence["work"]["modes"] == ["REMOTE"] and evidence["work"].get("candidateLocation") is None
    posting = evidence["employerPosting"]
    assert posting["commitment"] == "FullTime" and posting["publiclyListed"] is True
    assert [component["kind"] for component in posting["compensation"]] == ["SALARY", "BONUS"]
    base, = evidence["salary"]["alternatives"]
    assert base["minimum"] == 50000 and base["currency"] == "EUR" and base["period"] == "ANNUAL"
    assert base.get("contract") is None and base.get("basis") is None
PYTEST
employer_snapshot > "$scratch/employer-after-preview.json"
cmp -s "$scratch/employer-before-preview.json" "$scratch/employer-after-preview.json" || fail 'Employer preview mutated stored state'
printf 'Employer PostgreSQL and read-only compensation preview verified.\n'

profile_url=$health/api/profile
request 401 "$profile_url/documents"
request 401 "$profile_url/scan"
request 401 --post-data='{}' "$profile_url/draft/approve"
scan_profile() {
    request 202 --header="$owner" --post-data='' "$profile_url/rebuild"
    grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'scan response can be cached'
    for attempt in $(seq 1 75); do
        request 200 --header="$owner" "$profile_url/scan"
        if grep -Fq '"state":"COMPLETE"' "$scratch/response"; then break; fi
        if grep -Eq '"state":"(FAILED|CONFLICT)"' "$scratch/response"; then fail 'candidate scan did not complete'; fi
        sleep 1
    done
    grep -Fq '"state":"COMPLETE"' "$scratch/response" || fail 'candidate scan did not finish in time'
}

fixture_hash=$(sha256sum "$scratch/profile/fixture.txt" | cut -d' ' -f1)
fixture_size=$(wc -c < "$scratch/profile/fixture.txt")
sql "$regression_database" -f - >/dev/null <<SQL
WITH doc AS (INSERT INTO candidate_document DEFAULT VALUES RETURNING id),
     revision AS (
         INSERT INTO candidate_document_revision (document_id, content_sha256, byte_count, first_relative_ref,
             format, document_type, extraction_state, parser_version, proposals)
         SELECT id, '$fixture_hash', $fixture_size, 'old-fixture.txt', 'TXT', 'UNKNOWN', 'REVIEW_REQUIRED', 1, '[]' FROM doc
         RETURNING id
     )
INSERT INTO candidate_document_source (relative_ref, revision_id, state)
SELECT 'old-fixture.txt', id, 'AVAILABLE' FROM revision;
SQL
scan_profile
expect_sql 2 "$regression_database" -c 'SELECT count(*) FROM candidate_document_revision'
expect_sql 1 "$regression_database" -c 'SELECT count(DISTINCT document_id) FROM candidate_document_revision'
expect_sql t "$regression_database" -c "SELECT proposals='[]' AND first_relative_ref='old-fixture.txt'
    FROM candidate_document_revision WHERE parser_version=1"
expect_sql t "$regression_database" -c "SELECT r.parser_version=3 FROM candidate_document_revision r
    JOIN candidate_document_source s ON r.id=s.revision_id WHERE s.relative_ref='fixture.txt'"
expect_sql 0 "$regression_database" -c 'SELECT count(*) FROM candidate_approved'
request 404 --header="$owner" "$profile_url/active"
send_interaction 1100 'config|profile_status'
grep -Fq 'brak zatwierdzonej wersji' "$scratch/response" || fail 'Discord did not report approval status'
if grep -Fq "$profile_text" "$scratch/response"; then fail 'Discord disclosed source content'; fi
request 200 --header="$owner" "$profile_url/draft"
python3 - "$scratch/response" "$scratch/review.json" <<'PYTEST'
import json
import sys
from pathlib import Path

draft = json.loads(Path(sys.argv[1]).read_text())
assert len(draft["entries"]) == 2 and not draft["conflicts"]
assert all(entry["decision"] == "PROPOSED" and entry["fact"]["type"] == "SKILL" for entry in draft["entries"])
assert len({entry["evidence"][0]["documentRevision"] for entry in draft["entries"]}) == 1
review = {"expectedRevision": draft["revision"], "entries": [dict(entry, decision="ACCEPTED") for entry in draft["entries"]]}
Path(sys.argv[2]).write_text(json.dumps(review))
PYTEST
request 400 --header="$owner" --header='Content-Type: application/json' --post-data='{"expectedRevision":1,"expectedActivationVersion":0}' "$profile_url/draft/approve"
request 200 --header="$owner" --header='Content-Type: application/json' --post-data="$(cat "$scratch/review.json")" "$profile_url/draft"
request 409 --header="$owner" --header='Content-Type: application/json' --post-data='{"expectedRevision":1,"expectedActivationVersion":0}' "$profile_url/draft/approve"
request 200 --header="$owner" --header='Content-Type: application/json' --post-data='{"expectedRevision":2,"expectedActivationVersion":0}' "$profile_url/draft/approve"
request 200 --header="$owner" "$profile_url/active"
if grep -Fq "$profile_text" "$scratch/response"; then fail 'active profile returned raw document text'; fi
run_java_probe com.workdone.backend.profile.storage.PostgresCandidateProbe
request 200 --header="$owner" "$profile_url/active"
cp "$scratch/response" "$scratch/candidate-active.json"

python3 "$infra/test/cv-smoke-fixtures.py" "$scratch/profile"
scan_profile
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

scan = json.loads(Path(sys.argv[1]).read_text())
result = scan["result"]
documents = {item["relativeRef"]: item for item in result["documents"]}
assert result["discovered"] == 5 and not result["omittedDraftEntries"] and not result["omittedEvidence"]
assert "MALFORMED_DOCUMENT" in documents["malformed.pdf"]["diagnostics"]
for name in ("polish-two-columns.docx", "english-technical.docx", "technical-skills.pdf"):
    item = documents[name]
    assert item["revisionId"] and "FACTS_RECOGNIZED" in item["diagnostics"]
    assert item["proposedFacts"] >= 2
print("Synthetic CV scan finished in", scan["startedAt"], "to", scan["finishedAt"])
PYTEST
cp "$scratch/response" "$scratch/document-summaries.json"
request 200 --header="$owner" "$profile_url/draft"
python3 - "$scratch/document-summaries.json" "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

scan, draft = (json.loads(Path(path).read_text()) for path in sys.argv[1:])
docs = {doc["relativeRef"]: doc["revisionId"] for doc in scan["result"]["documents"]}
for doc, field, value in (
    ("polish-two-columns.docx", "organization", "Studio Koral sp. z o.o."),
    ("english-technical.docx", "organization", "Synthetic Dune Ltd"),
    ("technical-skills.pdf", "name", "rabbitmq"),
):
    matches = [entry for entry in draft["entries"] if entry["fact"].get(field) == value]
    assert len(matches) == 1 and matches[0]["decision"] == "PROPOSED"
    assert docs[doc] in {item["documentRevision"] for item in matches[0]["evidence"]}
assert "example.test" not in json.dumps(draft)
PYTEST
cp "$scratch/response" "$scratch/realistic-draft.json"
scan_profile
request 200 --header="$owner" "$profile_url/draft"
cmp -s "$scratch/realistic-draft.json" "$scratch/response" || fail 'Successful rescan changed the draft'
request 200 --header="$owner" "$profile_url/active"
cmp -s "$scratch/candidate-active.json" "$scratch/response" || fail 'Scan changed the active profile'
backend_container=$(regression_compose ps -q backend-workdone)
[ "$(local_docker inspect -f '{{.HostConfig.Memory}} {{.State.OOMKilled}}' "$backend_container")" = '671088640 false' ] \
    || fail 'Backend did not stay within its production memory configuration'
regression_compose exec -T backend-workdone sh -c '
    if test -r /sys/fs/cgroup/memory.peak &&
        test "$(cat /sys/fs/cgroup/memory.max)" = 671088640; then
        printf "Backend container memory peak (bytes): "
        cat /sys/fs/cgroup/memory.peak
    elif test -r /sys/fs/cgroup/memory.limit_in_bytes &&
        test "$(cat /sys/fs/cgroup/memory.limit_in_bytes)" = 671088640; then
        printf "Backend container memory peak (bytes): "
        cat /sys/fs/cgroup/memory.max_usage_in_bytes
    else
        printf "No container-specific memory peak available for the configured backend limit.\n"
    fi'
printf 'Parser v2 reprocessing, realistic PDF/DOCX extraction, evidence and idempotence verified.\n'

run_java_probe com.workdone.backend.joboffer.storage.PostgresOfferProbe

backend_before_restart=$(regression_compose ps -q backend-workdone)
regression_compose up -d --wait --wait-timeout 180 --pull never --force-recreate --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'backend did not restart with the deferred notification batch'
backend_after_restart=$(regression_compose ps -q backend-workdone)
[ -n "$backend_before_restart" ] && [ -n "$backend_after_restart" ] \
    && [ "$backend_before_restart" != "$backend_after_restart" ] || fail 'backend was not recreated between batch runs'
request 200 "$health/actuator/health"
request 200 --header="$owner" "$profile_url/active"
python3 - "$scratch/candidate-active.json" "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

before, after = (json.loads(Path(path).read_text()) for path in sys.argv[1:])
assert before == after, "Approved candidate profile changed after restart"
PYTEST
expect_sql t "$regression_database" -c "SELECT next_at > statement_timestamp() FROM provider_poll_window WHERE provider='JOBICY'"
expect_sql t "$regression_database" -c "SELECT next_at > statement_timestamp() FROM provider_poll_window WHERE provider='FREELANCEHUNT'"
run_java_probe com.workdone.backend.joboffer.ingestion.employer.PostgresEmployerProbe restart
run_java_probe com.workdone.backend.joboffer.storage.PostgresOfferProbe resume-notification-batch

if [ "$mode" = full ]; then
    legacy_cfg=$(sql "$regression_database" -c "
        SELECT c.revision FROM active_configuration a JOIN configuration_revision c USING (revision)
        WHERE NOT jsonb_exists(c.settings, 'matchingMode')")
    [ -n "$legacy_cfg" ] || fail 'missing legacy configuration for historical images'
fi
run_java_probe com.workdone.backend.joboffer.orchestration.PostgresMatchingProbe
assessment_ref=$(sql "$regression_database" -c "
    SELECT offer_id || '/revisions/' || current_revision_id FROM offer_lifecycle
    WHERE actionable_url='https://jobs.test/stage-05a/current'")
assessment_offer=${assessment_ref%%/*}
[ -n "$assessment_offer" ] || fail 'Structured fixture has no exact revision'
assessments=$health/api/admin/assessments
active_cfg=$(sql "$regression_database" -c 'SELECT revision FROM active_configuration')
active_candidate=$(sql "$regression_database" -c 'SELECT version FROM active_candidate_profile')
assessment_select="configurationRevision=$active_cfg&candidateVersion=$active_candidate"
assessment_snapshot() {
    sql "$regression_database" -c "
        SELECT jsonb_build_array(to_jsonb(l), (SELECT count(*) FROM offer_assessment_batch),
             (SELECT count(*) FROM offer_assessment), (SELECT to_jsonb(p) FROM active_candidate_profile p),
             (SELECT to_jsonb(c) FROM active_configuration c),
             (SELECT count(*) FROM semantic_embedding_cache))
        FROM offer_lifecycle l WHERE offer_id='$assessment_offer'"
}
request 401 "$assessments/semantic"
request 200 --header="$owner" "$assessments/semantic"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'Semantic readiness can be cached'
grep -Eq '"state"[[:space:]]*:[[:space:]]*"DISABLED"' "$scratch/response" || fail 'Semantic worker is enabled by default'
request 401 "$assessments/$assessment_offer"
request 401 --post-data='{}' "$assessments/$assessment_ref/preview?$assessment_select"
assessment_snapshot > "$scratch/assessment-before.json"
request 200 --header="$owner" --post-data='{}' "$assessments/$assessment_ref/preview?$assessment_select"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'Assessment preview can be cached'
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

preview = json.loads(Path(sys.argv[1]).read_text())
assert preview.get("savedId") is None
assessment = preview["assessment"]
assert assessment["primaryProfile"] == "JAVA_BACKEND" and assessment["status"] == "RECOMMENDATION"
expected_versions = {"algorithm": "structured-v12", "vocabulary": "pl-en-v8"}
actual_versions = {key: assessment.get(key) for key in expected_versions}
assert actual_versions == expected_versions, f"Assessment preview versions: expected {expected_versions}, got {actual_versions}"
assert len(assessment["assessments"]) == 2 and not assessment["semanticAvailable"]
assert "Synthetic Engineering" not in json.dumps(preview)
PYTEST
request 200 --header="$owner" --post-data='{}' "$assessments/$assessment_ref/preview?$assessment_select&semantic=true"
grep -Eiq '^ *Cache-Control: no-store' "$scratch/headers" || fail 'Semantic preview can be cached'
grep -Eq '"status"[[:space:]]*:[[:space:]]*"DISABLED"' "$scratch/response" || fail 'Semantic preview bypassed the default'
assessment_snapshot > "$scratch/assessment-after.json"
cmp -s "$scratch/assessment-before.json" "$scratch/assessment-after.json" || fail 'Assessment preview changed persistence'
request 400 --header="$owner" "$assessments/$assessment_ref?limit=21"
request 201 --header="$owner" --post-data='{}' "$assessments/$assessment_ref/evaluate?$assessment_select"
request 200 --header="$owner" "$assessments/$assessment_ref?limit=1"
manual_assessment_id=$(python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

assessment, = json.loads(Path(sys.argv[1]).read_text())
assert assessment["source"] == "MANUAL" and len(assessment["profiles"]) == 2
print(assessment["id"])
PYTEST
)
cv_url="$assessments/$assessment_ref/cv-recommendation?assessmentId=$manual_assessment_id"
assessment_snapshot > "$scratch/assessment-before-cv.json"
request 200 --header="$owner" "$cv_url"
cp "$scratch/response" "$scratch/cv-recommendation.json"
request 200 --header="$owner" "$cv_url"
cmp -s "$scratch/cv-recommendation.json" "$scratch/response" || fail 'CV recommendation changed for the same assessment'
assessment_snapshot > "$scratch/assessment-after-cv.json"
cmp -s "$scratch/assessment-before-cv.json" "$scratch/assessment-after-cv.json" || fail 'CV recommendation changed persistence'
run_java_probe com.workdone.backend.joboffer.storage.PostgresEmailAlertProbe
regression_compose up -d --wait --wait-timeout 180 --pull never --force-recreate --no-deps backend-workdone \
    > "$scratch/up.log" 2>&1 || fail 'backend did not restart with structured assessments'
run_java_probe com.workdone.backend.joboffer.storage.PostgresEmailAlertProbe restart
run_java_probe com.workdone.backend.joboffer.orchestration.PostgresMatchingProbe restart
request 200 --header="$owner" "$assessments/$assessment_offer"
python3 - "$scratch/response" <<'PYTEST'
import json
import sys
from pathlib import Path

current = json.loads(Path(sys.argv[1]).read_text())
assert current["state"] == "CURRENT" and current["assessment"]["source"] == "AUTOMATED"
PYTEST
printf 'Owner-only assessment preview, manual history and current state after restart verified.\n'

verify_fixture_logging() {
    compose logs --no-color >> "$scratch/app.log" 2>&1 || fail 'cannot inspect fixture logging'
    for sensitive in "$owner_token" "$password" "$profile_text" 'fixture.java@example.test' 'malformed.pdf' 'manual-contact@example.test' 'synthetic-password@example.test'; do
        if grep -Fq "$sensitive" "$scratch/app.log"; then fail 'synthetic secret or private data appeared in logs'; fi
    done
}

verify_fixture_logging
if [ "$mode" = full ]; then
    if [ "$vector_version" = 0.8.2 ]; then
        run_java_probe_on compose com.workdone.backend.joboffer.orchestration.PostgresMatchingProbe legacy-cache
    fi
    # Starsze obrazy wymagają aktywnej rewizji zapisanej przed dodaniem pola matchingMode.
    activation_version=$(sql "$regression_database" -c 'SELECT activation_version FROM active_configuration')
    request 200 --header="$owner" --header='Content-Type: application/json' \
        --post-data="{\"expectedActivationVersion\":$activation_version}" "$config_url/revisions/$legacy_cfg/activate"
    expect_sql "$legacy_cfg" "$regression_database" -c 'SELECT revision FROM active_configuration'
    printf 'Pre-05A configuration reactivated through the owner API for historical image checks.\n'
    verify_previous_images
    verify_fixture_logging
    verify_backup_restoration
fi
printf 'WorkDone %s PostgreSQL regression passed.\n' "$mode"
