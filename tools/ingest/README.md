# Local ingest acceptance

Use a disposable PostgreSQL database migrated by the application with the Pulse module enabled.
Point its ingest listener at loopback and use a private Redis instance. The test sends real
events, so never seed a shared database. Run from the PulseKit repository root.

```bash
export PGDATABASE=your_isolated_database PULSE_TEST_PORT=36746
psql -X -v ON_ERROR_STOP=1 -f tools/ingest/seed.sql
bash tools/ingest/verify.sh
```

Seed once per database. The three registered Android packages exercise a mandatory update,
an optional update and a current build via the JVM client. Each run uses fresh storage and
unique event names. A successful run checks the SDK decisions and queries PostgreSQL for
one custom event per package. The SDK maps an unavailable update check to None, so also
verify the two positive responses and event counts. This test does not exercise platform UI.
Stop the isolated services and discard the test database after use.

## Connection recovery

Use the same isolated fixtures. Run this in Bash with PGDATABASE and PULSE_TEST_PORT
set as above. A different local shell can drain the test application while traffic is
active. Keep PostgreSQL and Redis running and restart the application on the same port.
Record old connection IDs and check their disconnect reasons before clients reconnect.
Without an observed server restart this is only a continuous delivery check.

```bash
export PULSE_TEST_RUN="$(openssl rand -hex 8)" PULSE_TEST_SECONDS=600
./gradlew -PliveIngest=true :pulsekit:jvmTest --tests pulse.LiveRecoveryTest &&
    bash tools/ingest/check-recovery.sh
```

The three independent clients use separate storage, one event per second and
a 500 ms flush interval. Leave time for replay before the last update query.
The database check compares the full sequence for each project and package,
including unexpected rows, repeated names and repeated IDs. It proves persistence
at the time of verification, not exactly-once network delivery.
