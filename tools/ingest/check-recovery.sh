#!/usr/bin/env bash
# Run after LiveRecoveryTest finishes against a disposable database.
set -euo pipefail
: "${PGDATABASE:?Select the isolated migrated database}"
: "${PULSE_TEST_RUN:?Use the same unique run as LiveRecoveryTest}"
: "${PULSE_TEST_SECONDS:?Set the same duration as LiveRecoveryTest}"
[[ $PULSE_TEST_RUN =~ ^[a-z0-9]{4,24}$ && $PULSE_TEST_SECONDS =~ ^[1-9][0-9]{1,4}$ ]]
(( PULSE_TEST_SECONDS >= 30 && PULSE_TEST_SECONDS <= 14400 ))
for attempt in {1..30}; do
    counts=$(psql -XAtq --dbname="$PGDATABASE" -v ON_ERROR_STOP=1 -v run="$PULSE_TEST_RUN" -v seconds="$PULSE_TEST_SECONDS" <<'SQL'
WITH expected AS (
  SELECT 'soak_' || :'run' || '_' || i || '_' || seq AS name,
         'pulse_ab25_' || i AS project_id, 'com.example.ab' || i AS package_name
  FROM generate_series(1,3) i CROSS JOIN generate_series(0,:seconds-1) seq
), received AS (
  SELECT name, project_id, package_name, event_id
  FROM pulse_events WHERE starts_with(name,'soak_' || :'run' || '_')
)
SELECT count(*) FILTER (WHERE r.event_id IS NULL),
       count(*) FILTER (WHERE e.name IS NULL),
       count(r.event_id) - count(DISTINCT r.name),
       count(r.event_id) - count(DISTINCT r.event_id)
FROM expected e FULL JOIN received r USING (name, project_id, package_name);
SQL
)
    if [[ $counts == '0|0|0|0' ]]; then
        echo "Verified $((PULSE_TEST_SECONDS * 3)) distinct events for $PULSE_TEST_RUN"
        exit 0
    fi
    sleep 1
done
echo "Missing, unexpected, duplicate names, duplicate IDs = $counts" >&2
exit 1
