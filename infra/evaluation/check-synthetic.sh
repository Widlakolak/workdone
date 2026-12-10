#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
reports=backend/build/reports
jq -S '.synthetic.structured |= del(.byDimension)
  | .synthetic.legacyEmployment |= del(.byDimension, .rows)
  | .local |= {status}' "$reports/matching-quality-v1.json" \
  | diff -u infra/benchmarks/05d1-matching-quality-v1.json -

jq -S '.diagnostics |= (
  .missedRelevant = [.traces[] | select(.labels.eligibility == "ELIGIBLE"
    and .labels.usefulness == "RELEVANT" and .firstOmission != null)
    | {id, planning, fixtureQueryHits, simulatedRetrieved, assessmentPath,
       primaryProfile, recognizedRoles, preTruncationRank, firstOmission}]
  | .reviewRequired = [.traces[] | select(.reviewReasons | length > 0) | {id, reviewReasons}]
  | del(.traces))' "$reports/opportunity-coverage-v1.json" \
  | diff -u <(jq -S .report infra/benchmarks/05d2-opportunity-coverage-v1.json) -
