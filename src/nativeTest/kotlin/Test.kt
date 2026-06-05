import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import platform.posix.getenv
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.unlink
import interop.*

class DaemonLifecycleTest {

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun testDaemonStartAndStop() {
        val home = getenv("HOME")?.toKString() ?: "/Users/vaclav.benes"
        val testDir = "$home/lifeline-test-dir"
        
        val paths = ProjectPaths(testDir)
        // Clean any leftover artifacts
        unlink(paths.socketPath)
        unlink(paths.pidFile)

        assertFalse(isDaemonRunning(paths.socketPath), "Watcher should not be running before start")

        println("Spawning test watcher...")
        Watcher(testDir, isTest = true).start()

        // Wait up to 3 seconds for the watcher to start and establish the UNIX socket
        var running = false
        for (i in 1..3) {
            SystemUtils.sleep(1)
            if (isDaemonRunning(paths.socketPath)) {
                running = true
                break
            }
        }
        assertTrue(running, "Watcher should be running after start is triggered")

        println("Stopping test watcher...")
        val stopResponse = sendDaemonCommand(paths.socketPath, "stop")
        assertTrue(stopResponse != null && stopResponse.contains("stopping"), "Stop command should be acknowledged")

        // Wait up to 3 seconds for watcher process to exit and clean files
        var stopped = false
        for (i in 1..3) {
            SystemUtils.sleep(1)
            if (!isDaemonRunning(paths.socketPath)) {
                stopped = true
                break
            }
        }
        assertTrue(stopped, "Watcher should have stopped and closed socket connection")
    }
}

