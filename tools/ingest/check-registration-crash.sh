#!/usr/bin/env bash
# Read-only checkpoints around LiveHeartbeatTest on a disposable loopback stack.
set -euo pipefail
[[ ${PGHOST:-} == 127.0.0.1 && -n ${PGDATABASE:-} ]]
[[ $# == 3 && $2 =~ ^[0-9]{4,5}$ && $3 =~ ^(0|[1-9][0-9]{0,8})$ ]] || exit 2
(( 10#$2 >= 1024 && 10#$2 <= 65535 ))
case "$1" in
    rollback) expected="$3|0|" ;;
    unpublished) expected="$(( $3 + 1 ))|1|open" ;;
    recovered) expected="$(( $3 + 3 ))|0|socket_closed,replaced_by_reconnect,replaced_by_reconnect" ;;
    *) exit 2 ;;
esac
actual=$(PGOPTIONS='-c statement_timeout=5000' psql -XAtq -v ON_ERROR_STOP=1 -v baseline="$3" <<'SQL'
WITH history AS (
  SELECT disconnected_at, disconnect_reason, row_number() OVER (ORDER BY connected_at) AS n
  FROM pulse_client_connections
  WHERE project_id='pulse_ab25_1' AND device_id='heartbeat-test'
)
SELECT count(*), count(*) FILTER (WHERE disconnected_at IS NULL),
       string_agg(CASE WHEN disconnected_at IS NULL THEN 'open' ELSE coalesce(disconnect_reason,'?') END,
                  ',' ORDER BY n DESC) FILTER (WHERE n > :baseline)
FROM history;
SQL
)
[[ "$actual" == "$expected" ]] || { echo "expected $expected, got $actual" >&2; exit 1; }
keys=$(redis-cli -e -h 127.0.0.1 -p "$2" --scan --pattern 'neton:pulse:online:*')
[[ -z "$keys" ]] || { echo "Unexpected online presence" >&2; exit 1; }
echo "Verified $1"
