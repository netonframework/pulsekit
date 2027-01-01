# PulseKit reporting power comparison

## Decision to test

Keep the current TLS transport for the release. Test whether a separate connection is worth keeping for applications that need only analytics, diagnostics and a launch-time update check. Treat a live-presence requirement as a separate service level. A batch endpoint alone cannot supply equivalent online presence.

## Current work while the SDK is active

- PulseClient checks its queue after five seconds or a 64-event signal. The byte budget is 64 KiB per batch. An empty check does not send a packet.
- Pulse maintains the registered connection with a server-directed heartbeat, normally every 60 seconds. Heartbeat responses also refresh collection policy.
- AutoInstrumentation checks the main queue about every two seconds and samples memory every minute. On backgrounding it samples memory and requests a flush. These intervals describe runnable code, not measured device wakeups.

## Test design

Use one build with a local switch on a dedicated test device. A uses the current msgtrans connection over TLS. B uses batched HTTPS with a reusable client and HTTP/2 where negotiated. Use the same device, payloads, compression, durable outbox, retry jitter, server, durable acknowledgement and update check. Keep the initial flush policy equal. Then measure the contribution of longer batch windows and lifecycle scheduling separately for each transport. Do not count an HTTP success as a durable acknowledgement unless the event IDs are committed.

Run matched ABBA blocks on Wi-Fi and cellular separately. Keep brightness, refresh rate, starting battery level, signal and temperature similar. Disconnect USB power. Record an idle baseline without reporting. Use at least five blocks per scenario, excluding warmup.

| Scenario | Workload | Verify |
| --- | --- | --- |
| Foreground idle | 30 min, automatic instrumentation only | Heartbeat, sampling and actual upload counts |
| Background idle | 60 min screen off | CPU wakeups, radio active time and reconnects |
| Sparse | One event every 120 s for 30 min | Time to durable receipt and energy per hour |
| Busy | 20 events/s for 15 min | Energy per 1,000 committed IDs and backlog |
| Network change | Offline 5 min, then cellular to Wi-Fi | Retry count, duplicate IDs, backlog drain |
| Launch | Cold and warm starts | Forced update gating and first interaction latency |

Report paired median and tail latency, bytes, connection counts, CPU time, radio active time and energy measured by an external meter or supported power rails. Separate simulated estimates from device measurements. Preserve end-to-end delivery, update gating and opted-out collection policies. Avoid a transport change if measured differences fall inside run-to-run variation.

Android reference [Optimize network access](https://developer.android.com/develop/connectivity/network-ops/network-access-optimization).
