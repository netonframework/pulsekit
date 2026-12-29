package pulse

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.delay
import neton.io.net.runReactor
import pulse.core.PulseConfig
import pulse.core.UpdateAction

/** Run only against the isolated local fixtures described in tools/ingest/README.md. */
class LiveIngestTest {
    @Test
    fun publishedBuildAndTelemetry() {
        val port = requireNotNull(System.getenv("PULSE_TEST_PORT")).toInt()
        require(port in 1024..65535)
        val run = requireNotNull(System.getenv("PULSE_TEST_RUN"))
        require(run.matches(Regex("[a-z0-9]{4,24}")))
        val directory = Files.createTempDirectory("pulse-ingest").toFile()
        try {
            runReactor {
                val policies = listOf(UpdateAction.Forced, UpdateAction.Optional, UpdateAction.None)
                for ((index, expected) in policies.withIndex()) {
                    val build = index + 1L
                    val config = PulseConfig(
                        projectId = "pulse_ab25_$build",
                        endpoint = "tcp://127.0.0.1:$port",
                        platform = "android",
                        packageName = "com.example.ab$build",
                        buildNumber = build,
                        appVersion = "1.$build",
                        storageDir = directory.resolve(build.toString()).absolutePath,
                    )
                    val pulse = Pulse.start(this, config)
                    try {
                        val update = pulse.awaitUpdate(10_000)
                        assertEquals(expected, update.action)
                        assertEquals(expected == UpdateAction.Forced, update.isBlocking)
                        if (expected != UpdateAction.None) {
                            assertEquals(3L, update.latestBuildNumber)
                            assertEquals("1.3", update.latestVersionName)
                            assertEquals("https://example.invalid/test", update.downloadUrl)
                        }
                        pulse.track("probe_${run}_$build", mapOf("source" to "jvm"))
                        pulse.client.flushOnce()
                        delay(800)
                    } finally {
                        pulse.stop()
                    }
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
