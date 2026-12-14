#!/bin/sh
set -eu
unset DOCKER_HOST DOCKER_CONTEXT DOCKER_TLS DOCKER_TLS_VERIFY DOCKER_CERT_PATH
infra=$(CDPATH= cd -P "$(dirname "$0")/.." && pwd)
report=$(mktemp)
trap 'rm -f "$report"' EXIT

# W sesji testowej skan referencyjny widzi dodatkowe wiersze z tym samym offerId.
# SQL szukający w public.vector_store widzi tylko dwóch remisujących kandydatów.
# Pozwala to odtworzyć braki wśród kandydatów niezależnie od losowania poziomów HNSW.
{
    cat <<'SQL'
CREATE TEMP TABLE exact_corpus (LIKE public.vector_store);
INSERT INTO pg_temp.exact_corpus SELECT * FROM public.vector_store;
INSERT INTO pg_temp.exact_corpus (id, metadata, embedding)
SELECT md5(s.id::text || v.x::text || v.y::text)::uuid, s.metadata,
       (ARRAY[v.x, v.y] || array_fill(0::real, ARRAY[1022]))::vector
FROM public.vector_store s CROSS JOIN (VALUES
    (0::real, -1::real), (1, -0.1), (1.00034273, -0.00001), (1.00034213, -0.00001)
) AS v(x, y);
SQL
    sed -e 's/FROM vector_store ORDER BY fingerprint, id/FROM pg_temp.exact_corpus ORDER BY fingerprint, id/' \
        -e 's/AS distance FROM vector_store$/AS distance FROM pg_temp.exact_corpus/' \
        "$infra/pg17/vector-acceptance.sql"
} | docker --host=unix:///var/run/docker.sock exec -i "${1:?PG17 fixture container}" \
    psql -X -v ON_ERROR_STOP=1 -Atq -U fixture -d workdone_rehearsal \
    -v budget=30s -v stage=probe -v expected_pg=170010 -v ef_search=200 -v iteration=off \
    -v scan_limit=20000 -v memory_multiplier=1 -v start_at=0 -v sample= -f - > "$report" 2>&1

python3 - "$report" <<'PY'
import json
import sys
from collections import Counter
from pathlib import Path

log = Path(sys.argv[1]).read_text()
assert not any(value in log for value in ("tie-a", "tie-b", "00000000-0000-", "[1,0,0", "::vector", "Order By"))

def rows(tag, cohort):
    results = [json.loads(line.split(tag, 1)[1]) for line in log.splitlines() if tag in line]
    return [r for r in results if r["cohort"] == cohort and r["variant"] == "filtered" and r["mode"] == "hnsw"]

stored = rows("NOTICE:  result ", "stored")
assert Counter(r["outcome"] for r in stored) == {"nearest": 1, "within_tolerance": 1, "wrong_neighbor": 2, "missing": 1}
assert any(0 < r["delta"] <= 1e-9 for r in stored if r["outcome"] == "within_tolerance")
assert any(1e-9 < r["delta"] < 2e-9 for r in stored if r["outcome"] == "wrong_neighbor")
assert any(r["distance"] > 0.001 for r in stored if r["outcome"] == "wrong_neighbor")
summary, = rows("NOTICE:  summary ", "stored")
assert summary["recall_at_1"] == 2 / 5 and summary["incomplete"] == summary["missing"] == 1
assert summary["wrong_neighbor"] == 2 and summary["within_tolerance"] == 1
assert sum(r["outcome"] == "empty" for r in rows("NOTICE:  result ", "cache")) == 2
PY
