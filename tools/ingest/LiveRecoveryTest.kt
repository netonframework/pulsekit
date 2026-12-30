package pulse

import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import neton.io.net.runReactor
import pulse.core.PulseConfig
import pulse.core.UpdateAction

/** Keep independent clients alive while the local Neton service drains and restarts. */
class LiveRecoveryTest {
    @Test
    fun replayAcrossRestarts() {
        val port = requireNotNull(System.getenv("PULSE_TEST_PORT")).toInt()
        val run = requireNotNull(System.getenv("PULSE_TEST_RUN"))
        val seconds = requireNotNull(System.getenv("PULSE_TEST_SECONDS")).toInt()
        require(port in 1024..65535 && seconds in 30..14400)
        require(run.matches(Regex("[a-z0-9]{4,24}")))
        val directory = Files.createTempDirectory("pulse-recovery").toFile()
        // On plain JVM the identity store is independent of config.storageDir.
        // Each live test worker represents one installation across three projects.
        val originalHome = System.getProperty("user.home")
        val originalDriver = pulse.core.testSqliteDriver
        try {
            System.setProperty("user.home", directory.absolutePath)
            installTestSqlite()
            runReactor {
                withTimeout((seconds + 120) * 1000L) {
                    coroutineScope {
                        for (id in 1..3) launch {
                            val config = PulseConfig(
                                projectId = "pulse_ab25_$id",
                                endpoint = "tcp://127.0.0.1:$port",
                                platform = "android",
                                packageName = "com.example.ab$id",
                                buildNumber = 1,
                                appVersion = "1.0",
                                storageDir = directory.resolve(id.toString()).apply { mkdirs() }.absolutePath,
                                flushIntervalMs = 500,
                            )
                            val client = Pulse.start(this, config)
                            try {
                                val expected = if (id == 1) UpdateAction.Forced else UpdateAction.Optional
                                assertEquals(expected, client.awaitUpdate(10_000).action)
                                repeat(seconds) { index ->
                                    client.track("soak_${run}_${id}_$index", mapOf("client" to "$id"))
                                    delay(1000)
                                }
                                repeat(30) {
                                    client.client.flushOnce()
                                    delay(200)
                                }
                                assertEquals(expected, client.client.checkForUpdate().action)
                            } finally {
                                client.stop()
                            }
                            val db = directory.resolve("$id/${pulse.core.OUTBOX_DATABASE_NAME}")
                            check(db.isFile) { "SQLite outbox missing for client $id" }
                            DriverManager.getConnection("jdbc:sqlite:$db").use { connection ->
                                connection.createStatement().use { statement ->
                                    statement.executeQuery("SELECT COUNT(*) FROM pulse_outbox").use { rows ->
                                        check(rows.next())
                                        assertEquals(0, rows.getInt(1), "Pending outbox for client $id")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            pulse.core.testSqliteDriver = originalDriver
            if (originalHome == null) System.clearProperty("user.home") else System.setProperty("user.home", originalHome)
            directory.deleteRecursively()
        }
    }
}
