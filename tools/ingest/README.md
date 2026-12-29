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
