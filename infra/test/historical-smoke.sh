# Historical stages used by the full regression in infra/smoke-test.sh.

previous_image=ghcr.io/widlakolak/workdone/backend@sha256:0fe8bca682a9e2282794b11484b0a2812355095c6928695a454997964d44c464
v9_image=ghcr.io/widlakolak/workdone/backend@sha256:c7eb3e111ec66f37e37b6c45d04f3b7b388e1eb3f24c496df98cf4653668c392

v10_image=ghcr.io/widlakolak/workdone/backend@sha256:0f8e2b6c0398ad2b801616bb67d7ebee0c4276068c09b0021fa36b42485c864b

v11_image=ghcr.io/widlakolak/workdone/backend@sha256:6ad95a640688016e9176918fece6069976d6b61496be398659c66cf6e23bfc5d
v12_image=ghcr.io/widlakolak/workdone/backend@sha256:4f2f7fad45859f59c4854b16d1e5387a3fd5dcc60ca8c31767b7425857016ea6

send_decision() {
    send_interaction "$1" "$3|https://fixture.invalid/$2"
}

update_legacy_status() {
    send_decision "$1" "$2" "$3"
    expect_sql "$4" workdone_legacy -c "SELECT status FROM job_offers WHERE fingerprint='fixture-$2'"
}

legacy_compose() {
    signed_compose -f "$scratch/legacy.yml" "$@"
}

snapshot_legacy() {
    sql workdone_legacy -f - < "$infra/test/v7-snapshot.sql"
}

snapshot_cutover() {
    snapshot_legacy
    sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='8'"
}

snapshot_v10() {
    snapshot_regression
    sql workdone_legacy -f - < "$infra/test/v10-candidate-snapshot.sql"
}

prepare_historical_fixture() {
    cat > "$scratch/legacy.yml" <<'YAML'
services:
  backend-workdone:
    environment:
      DB_NAME: workdone_legacy
YAML
    for version in 6 7 8; do
        cat > "$scratch/v$version.yml" <<YAML
services:
  backend-workdone:
    environment:
      SPRING_FLYWAY_TARGET: "$version"
YAML
    done

    local_docker image inspect "$previous_image" >/dev/null 2>&1 || local_docker pull "$previous_image" >/dev/null \
        || fail 'pinned PR #5 backend image is unavailable'
    local_docker image inspect "$v9_image" >/dev/null 2>&1 || local_docker pull "$v9_image" >/dev/null \
        || fail 'pinned PR #7 backend image is unavailable'
    local_docker image inspect "$v10_image" >/dev/null 2>&1 || local_docker pull "$v10_image" >/dev/null \
        || fail 'pinned PR #8 backend image is unavailable'
    local_docker image inspect "$v11_image" >/dev/null 2>&1 || local_docker pull "$v11_image" >/dev/null \
        || fail 'pinned PR #10 backend image is unavailable'
    local_docker image inspect "$v12_image" >/dev/null 2>&1 || local_docker pull "$v12_image" >/dev/null \
        || fail 'pinned V12 backend image is unavailable'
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

    legacy_compose stop backend-workdone > "$scratch/stop.log" 2>&1 || fail 'cannot stop PR #7 before the V10 cutover'
    snapshot_regression > "$scratch/before-v10.json"
    compose exec -T postgres-workdone pg_dump --format=custom -U fixture -d workdone_legacy > "$scratch/v9.dump"
    compose exec -T postgres-workdone pg_restore --list < "$scratch/v9.dump" >/dev/null
    WORKDONE_BACKEND_IMAGE=$v10_image legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
        > "$scratch/up.log" 2>&1 || fail 'V10 fixture did not become healthy'
    verify_flyway 10
    expect_migrations 10 workdone_legacy
    snapshot_regression > "$scratch/after-v10.json"
    cmp -s "$scratch/before-v10.json" "$scratch/after-v10.json" || fail 'V10 changed V9 data or history'

    printf 'V10 upgrade preserved V9 data, leases and history.\n'

    legacy_compose stop backend-workdone > "$scratch/stop.log" 2>&1 || fail 'cannot stop PR #8 before candidate migration'
    snapshot_v10 > "$scratch/before-v11.json"
    compose exec -T postgres-workdone pg_dump --format=custom -U fixture -d workdone_legacy > "$scratch/v10.dump"
    compose exec -T postgres-workdone pg_restore --list < "$scratch/v10.dump" >/dev/null
    WORKDONE_BACKEND_IMAGE=$v11_image legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
        > "$scratch/up.log" 2>&1 || fail 'PR #10 fixture did not become healthy'
    verify_flyway 11
    expect_migrations 11 workdone_legacy
    snapshot_v10 > "$scratch/after-v11.json"
    cmp -s "$scratch/before-v11.json" "$scratch/after-v11.json" || fail 'V11 changed V10 data or history'
    expect_sql 0 workdone_legacy -c 'SELECT count(*) FROM active_candidate_profile'
    expect_sql 0 workdone_legacy -c 'SELECT count(*) FROM candidate_approved'
    printf 'PR #10 preserved V10 data on its V11 baseline.\n'
    sql workdone_legacy >/dev/null <<'SQL'
INSERT INTO offer_assessment (offer_id, search_profile_id, search_profile_revision, configuration_revision,
    algorithm_version, evaluation_source, match_score, priority_score, band, evidence)
SELECT o.id, p.id, 1, a.revision, 'synthetic-v11-assessment', 'MANUAL', 51, 62, 'TRACKING', '{"fixture": "v11"}'
FROM job_offers o CROSS JOIN search_profile p CROSS JOIN active_configuration a
WHERE o.fingerprint='fixture-writer-pr4' AND p.profile_key='JAVA_BACKEND';
SQL
    expect_sql 1 workdone_legacy -c "SELECT count(*) FROM offer_assessment WHERE algorithm_version='synthetic-v11-assessment'"
    snapshot_manual_baseline 11 > "$scratch/baseline-v11.json"
    backup_manual_baseline 11

    WORKDONE_BACKEND_IMAGE=$v12_image legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
        > "$scratch/up.log" 2>&1 || fail 'V12 fixture did not become healthy'
    verify_flyway 12
    expect_migrations 12 workdone_legacy
    snapshot_manual_baseline 11 > "$scratch/after-v12.json"
    cmp -s "$scratch/baseline-v11.json" "$scratch/after-v12.json" || fail 'V12 changed V11 data or history'
    expect_sql 0 workdone_legacy -c 'SELECT count(*) FROM offer_content_revision WHERE source_metadata IS NOT NULL'
    expect_sql 0 workdone_legacy -c 'SELECT count(*) FROM provider_poll_window'
    sql workdone_legacy -c "INSERT INTO provider_poll_window VALUES ('REMOTIVE', '2035-01-01T00:00:00Z')" >/dev/null
    snapshot_manual_baseline 12 > "$scratch/baseline-v12.json"
    backup_manual_baseline 12

    legacy_compose up -d --wait --wait-timeout 180 --pull never --no-deps backend-workdone \
        > "$scratch/up.log" 2>&1 || fail 'V26 fixture did not become healthy'
    verify_flyway 26
    expect_migrations 26 workdone_legacy
    snapshot_manual_baseline 12 > "$scratch/after-v26.json"
    cmp -s "$scratch/baseline-v12.json" "$scratch/after-v26.json" || fail 'V26 changed V12 data or history'
    verify_unassessed_legacy
    expect_sql 0 workdone_legacy -c 'SELECT count(*) FROM manual_offer_import'
    printf 'V12 to V26 preserved offers, candidate and configuration state, cooldowns and Flyway history.\n'

}

verify_unassessed_legacy() {
    expect_sql t workdone_legacy -c "
        SELECT NOT EXISTS (SELECT 1 FROM offer_assessment_batch)
            AND NOT EXISTS (SELECT 1 FROM offer_lifecycle WHERE current_assessment_batch_id IS NOT NULL)
            AND NOT EXISTS (SELECT 1 FROM offer_assessment
                WHERE offer_revision_id IS NOT NULL OR batch_id IS NOT NULL OR vocabulary_version IS NOT NULL)
            AND EXISTS (SELECT 1 FROM offer_assessment WHERE algorithm_version='synthetic-v11-assessment')"
}

snapshot_manual_baseline() {
    snapshot_v10
    sql workdone_legacy -f - < "$infra/test/v11-evidence-snapshot.sql"
    sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='11'"
    if [ "$1" = 12 ]; then
        sql workdone_legacy -c "SELECT to_jsonb(r) FROM (SELECT provider, next_at FROM provider_poll_window) r ORDER BY provider"
        sql workdone_legacy -c "SELECT to_jsonb(history) FROM flyway_schema_history history WHERE version='12'"
        sql workdone_legacy -c "SELECT id, source_metadata FROM offer_content_revision ORDER BY id"
    fi
}

backup_manual_baseline() {
    compose exec -T postgres-workdone pg_dump --format=custom -U fixture -d workdone_legacy > "$scratch/v$1.dump"
    compose exec -T postgres-workdone pg_restore --list < "$scratch/v$1.dump" >/dev/null
}

verify_previous_images() {
    if WORKDONE_BACKEND_IMAGE=$v10_image legacy_compose up -d --wait --wait-timeout 180 --pull never \
        --no-deps backend-workdone > "$scratch/up.log" 2>&1; then
        request 200 "$health/actuator/health"
        before_candidate=$(sql workdone_legacy -c 'SELECT to_jsonb(p) FROM active_candidate_profile p')
        request 200 --header="$owner" --post-data='' "$health/api/profile/rebuild"
        grep -Fxq '{"refreshed":true}' "$scratch/response" || fail 'previous profile rebuild behavior was not observed'
        expect_sql "$before_candidate" workdone_legacy -c 'SELECT to_jsonb(p) FROM active_candidate_profile p'
        printf 'PR #8 rebuilt its in-memory profile on V11 without using approved versions.\n'
    else
        compose logs --no-color backend-workdone | grep -Eq 'Detected applied migration not resolved locally: 11([.]|$)' \
            || fail 'PR #8 backend failed on V11 for an unexpected reason'
        printf 'PR #8 rejected V11 during Flyway validation.\n'
    fi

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
}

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

verify_backup_restoration() {
    # Restore into fresh clusters and keep the original migrated PGDATA untouched.
    for baseline in 11 12; do
        restore_fixture "$scratch/restored-v$baseline" "$scratch/v$baseline.dump" "$image"
        expect_migrations "$baseline" workdone_legacy
        snapshot_manual_baseline "$baseline" > "$scratch/restored-v$baseline.json"
        cmp -s "$scratch/baseline-v$baseline.json" "$scratch/restored-v$baseline.json" \
            || fail "V$baseline logical restore did not match the pre-V26 snapshot"
        start_restored_backend
        verify_flyway 26
        expect_migrations 26 workdone_legacy
        snapshot_manual_baseline "$baseline" > "$scratch/restored-upgraded-v$baseline.json"
        cmp -s "$scratch/baseline-v$baseline.json" "$scratch/restored-upgraded-v$baseline.json" \
            || fail "V$baseline restored data changed at V26"
        verify_unassessed_legacy
        printf 'V%s logical backup restored to a fresh cluster and migrated to V26.\n' "$baseline"
    done

    restore_fixture "$scratch/restored-v10" "$scratch/v10.dump" "$v10_image"
    snapshot_v10 > "$scratch/restored-v10.json"
    cmp -s "$scratch/before-v11.json" "$scratch/restored-v10.json" || fail 'V10 restore did not match the pre-V11 snapshot'
    start_restored_backend
    verify_flyway 10
    expect_migrations 10 workdone_legacy
    send_decision 1031 writer-pr4 applied
    expect_sql APPLIED workdone_legacy -c "SELECT l.user_decision FROM offer_lifecycle l JOIN job_offers o ON o.id=l.offer_id WHERE o.fingerprint='fixture-writer-pr4'"
    printf 'Pre-cutover V10 backup restored to a fresh cluster. PR #8 validated V10 and accepted an authorized write.\n'

    restore_fixture "$scratch/restored-v9" "$scratch/v9.dump" "$v9_image"
    snapshot_regression > "$scratch/restored-v9.json"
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
}
