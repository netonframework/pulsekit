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

## Disconnect burst and dependency faults

Use a disposable loopback application, never a shared Redis server. LiveDisconnectTest
opens 1,280 registered TCP connections using the Pulse msgtrans sink, checks the
first and last heartbeat, and closes them together. Launch the application with
`NETON_IO_RESERVE_SELECT_FDS=1` on macOS when the kqueue listener coexists with
a select-based client. Both processes need room for the sockets and the server
must be able to allocate descriptors above 1,023.

Run the complete gate from privchat-application after building the server binaries.
It provisions its own fixtures, checks socket closure in PostgreSQL and Redis,
temporarily denies LMOVE and LREM in the child Redis, injects PostgreSQL insert
errors, then validates the complete event set and all four queue depths.

```bash
PULSE_TEST_SECONDS=7200 bash scripts/pulse-pressure-smoke.sh
```

The pressure gate accepts 90–14,400 one-second iterations per client. The direct
LiveRecoveryTest minimum is 30. Use a new run ID for every invocation. Allow
additional time for compilation, connection setup, replay and shutdown.

LiveRecoveryTest uses an isolated temporary JVM home for its device and installation IDs and the test JDBC SQLite driver for each project's outbox. Run one test per worker JVM. Two replicas should use separate worker JVMs, distinct run IDs and distinct ingest ports. Each worker represents one installation across the three projects. After shutdown the test requires each SQLite outbox to exist and contain zero pending batches. Keep the PostgreSQL check separate. An empty outbox only proves that the server accepted the batches. If the 30-second check fails, record the first result before rechecking after the shared queue drains.

### Registration isolation

Use two disposable instances sharing the same application database and Redis, with separate PULSE_CONSUMER_ID values. Run LiveHeartbeatTest with PULSE_TEST_PORT and PULSE_SECOND_PORT set to their loopback ingest ports. The second connection replaces the first, three old heartbeats must receive 403 and the new connection must still respond.

LiveRegistrationPressureTest requires an otherwise idle, isolated instance and a blocked registration table. Hold an ACCESS EXCLUSIVE lock on pulse_client_connections in a dedicated test transaction until the worker finishes. Set PULSE_BLOCKED_CONNECTS=384 and PULSE_TEST_PORT. Run only this test with the same Gradle flags as LiveRecoveryTest. The connection handler processes one request and buffers 256. For a burst within one second expect 127 overload replies and 257 service-unavailable replies. Slower arrivals can reuse released slots. No request should reach the 15 second SDK timeout. Release the lock and check for open registration rows after callbacks drain. This tests the application registration channel, not TCP capacity.

For a sustained pressure run set PULSE_BLOCKED_ROUNDS=8 and keep registration blocked through all waves. Each wave must release its slots with 503 and reject excess requests with 429. Allow at least 100 seconds for eight waves. Once the lock is released, run LiveRegistrationWavesTest with both replica ports to open, heartbeat and close 20 waves of 32 sockets. Verify that the corresponding PostgreSQL rows are closed and the Redis online namespace is empty.

For registration and heartbeat races use the same two ports and an otherwise empty, disposable loopback stack with the default Redis prefix. From the PulseKit repository, set PGHOST=127.0.0.1, PGPORT, PGUSER and PGDATABASE to the test instance, and export PULSE_TEST_PORT and PULSE_SECOND_PORT. Run `python3 tools/ingest/check-replica-race.py --redis-port PORT`. The observer invokes LiveReplicaRaceTest, checks for multiple open rows, compares the Redis key set between matching PostgreSQL snapshots, and checks cleanup. Redis SCAN and database reads do not form one atomic snapshot. A mismatch requires investigation, and an all-clear is limited to sampled times.

For a process crash exercise use an isolated loopback database and an empty default Redis online namespace. Record the initial PostgreSQL row count N for project pulse_ab25_1 and device heartbeat-test with all previous rows closed. Run `bash check-registration-crash.sh PHASE REDIS_PORT N` with PGHOST=127.0.0.1 and PGDATABASE set. The checker only reads state. Use rollback after interrupting the first registration inside the transaction. In a separate run, stop the registering instance after commit but before forwarding the Redis publication, then use unpublished both before and after restarting it. Once both TCP listeners are ready, run LiveHeartbeatTest once and check recovered with the same N. Keep other clients disconnected throughout. An unpublished row is evidence of an interrupted registration, not proof of automatic cleanup.
