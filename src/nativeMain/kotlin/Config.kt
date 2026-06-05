@file:OptIn(ExperimentalForeignApi::class)

package interop

import kotlinx.cinterop.*
import platform.posix.getenv

class ProjectPaths(val watchDir: String) {
    val projectName: String = watchDir.trimEnd('/').substringAfterLast('/')
    val homeDir: String = getenv("HOME")?.toKString() ?: "/Users/vaclav.benes"
    val repoPath: String = "$homeDir/.history/$projectName"
    val daemonDir: String = "$repoPath/daemon"
    val pidFile: String = "$daemonDir/daemon.pid"
    val socketPath: String = "$daemonDir/daemon.sock"
}

object Config {
    // Timeouts for socket operations (in seconds)
    const val CLIENT_TIMEOUT_SEC = 2
    const val DAEMON_TIMEOUT_SEC = 1

    // Default directories to exclude from directory scanning
    val EXCLUDE_DIR_NAMES = setOf(".git", ".gradle", ".idea", ".kotlin", "build")

    fun getExcludeDirs(repoPath: String): Set<String> {
        return EXCLUDE_DIR_NAMES + repoPath
    }
}
