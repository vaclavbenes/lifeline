package interop

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

class ProjectPaths(val watchDir: String) {
    companion object {
        const val HISTORY_DIR_NAME = ".history"
        const val DAEMON_DIR_NAME = "daemon"
        const val PID_FILE_NAME = "daemon.pid"
        const val SOCKET_FILE_NAME = "daemon.sock"
    }

    internal val projectName: String = watchDir
        .trimEnd('/')
        .substringAfterLast('/')
    @OptIn(ExperimentalForeignApi::class)
    internal val homeDir: String = getenv("HOME")?.toKString() ?: ""
    internal val repoPath: String = "$homeDir/$HISTORY_DIR_NAME/$projectName"
    internal val daemonDir: String = "$repoPath/$DAEMON_DIR_NAME"
    internal val pidFile: String = "$daemonDir/$PID_FILE_NAME"
    internal val socketPath: String = "$daemonDir/$SOCKET_FILE_NAME"
}