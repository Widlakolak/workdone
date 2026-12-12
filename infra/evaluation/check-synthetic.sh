#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../.."
reports=backend/build/reports
snapshot=infra/benchmarks/05d4e-routing-v1.json
quality="$reports/matching-quality-v1.json"
coverage="$reports/opportunity-coverage-v1.json"

# Compare the readable calibration metrics first. The digests also cover every
# omitted dimension, diagnostic trace, legacy result and category comparison.
jq -sS '.[0] as $q | .[1].diagnostics as $d | {
  context: $q.context, evaluatedAt: $q.evaluatedAt, local: $q.local.status,
  overall: $q.synthetic.structured.overall, stages: $d.stages,
  global: $q.synthetic.structured.topK, categories: $d.categoryComparison.categoryAware.presentation.ids,
  scores: [$d.traces[] | . as $row | .applicableProfiles[]
    | select(.profile == $row.primaryProfile and .qualification != null)
    | {id: $row.id, eligibility, matchingScore, priorityScore, band,
       coverage: .qualification.evidenceCoverage, mandatoryUncertainty: .qualification.mandatoryUncertainty,
       reviewReasons: $row.reviewReasons}]
}' "$quality" "$coverage" | diff -u <(jq -S .report infra/benchmarks/05d4d-qualification-v1.json) -

jq -S '.diagnostics.presentation | {visibleBeforeLimit, routingOmissions,
  budgets: [.budgets[] | {k, routedBeyondLimit, sections: [.sections[].id]}]}' "$coverage" |
  diff -u <(jq -S .presentation "$snapshot") -

jq -r '.sha256 | to_entries[] | "\(.value)  \(.key)"' "$snapshot" | (cd "$reports" && sha256sum --check)
