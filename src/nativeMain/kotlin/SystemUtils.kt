@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import platform.posix.getcwd
import platform.posix.PATH_MAX

object SystemUtils {
    fun getCurrentWorkingDirectory(): String {
        return memScoped {
            val buf = allocArray<ByteVar>(PATH_MAX)
            getcwd(buf, PATH_MAX.toULong())?.toKString() ?: "."
        }
    }

    fun sleep(seconds: Int) {
        platform.posix.sleep(seconds.toUInt())
    }

    fun printDaemonStatus(pidFilePath: String, logFilePath: String, isRunning: Boolean) {
        if (!isRunning) {
            println("Daemon status: NOT RUNNING")
            return
        }

        println("Daemon status: RUNNING")

        // Read PID
        val pidFile = platform.posix.fopen(pidFilePath, "r")
        if (pidFile != null) {
            val buffer = ByteArray(64)
            buffer.usePinned { pinned ->
                val bytesRead = platform.posix.fread(pinned.addressOf(0), 1u, 64u, pidFile)
                if (bytesRead > 0uL) {
                    val pidStr = buffer.toKString().trim()
                    println("PID: $pidStr")
                }
            }
            platform.posix.fclose(pidFile)
        } else {
            println("PID: Unknown (PID file missing)")
        }
    }
}
