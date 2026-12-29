#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${PULSE_TEST_PORT:?Set the local ingest TCP port}"
: "${PGDATABASE:?Select the isolated migrated database}"
export PULSE_TEST_RUN="$(openssl rand -hex 8)"
./gradlew -PliveIngest=true :pulsekit:jvmTest --tests pulse.LiveIngestTest
for attempt in {1..20}; do
    counts=$(psql -XAtq -v ON_ERROR_STOP=1 -v run="$PULSE_TEST_RUN" <<'SQL'
SELECT string_agg(n::text, ',' ORDER BY i)
FROM (
    SELECT i, count(event_id) n
    FROM generate_series(1, 3) i
    LEFT JOIN pulse_events ON name = 'probe_' || :'run' || '_' || i
        AND project_id = 'pulse_ab25_' || i AND build_number = i
        AND platform = 'android' AND package_name = 'com.example.ab' || i
    GROUP BY i
) matched;
SQL
)
    if [[ $counts == 1,1,1 ]]; then
        echo "Verified all three policies and stored probes for $PULSE_TEST_RUN"
        exit 0
    fi
    sleep 1
done
echo "Unexpected probe counts for $PULSE_TEST_RUN ($counts)" >&2
exit 1
