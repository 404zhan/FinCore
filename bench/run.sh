#!/usr/bin/env bash
# Point both psql and the server at the same fresh database.
set -euo pipefail
: "${PGDATABASE:?Set PGDATABASE to an empty benchmark database}"
[[ "$(psql -XqAt -v ON_ERROR_STOP=1 -c 'select count(*) from customers')" == 0 ]] || {
  echo 'Use an empty, migrated benchmark database.' >&2
  exit 1
}
python3 bench/load.py
psql -XqAt -v ON_ERROR_STOP=1 -f bench/check.sql | tee bench/immediate.json
for i in {1..120}; do
  [[ "$(psql -XqAtc 'select count(*) from outbox where sent is null')" == 0 ]] && break
  sleep 1
done
psql -XqAt -v ON_ERROR_STOP=1 -f bench/check.sql | tee bench/integrity.json
psql -Xq --csv -v ON_ERROR_STOP=1 -f bench/history.sql | tee bench/history.csv
python3 - <<'PY'
import json
with open('bench/integrity.json') as f:
    result=json.load(f)
for field in ['duplicate_keys','pending_events','net_paise','balance_mismatches','unbalanced']:
    assert result[field]==0, result
assert result['payments']==103224 and result['entries']==206448 and result['notices']==206424, result
PY
