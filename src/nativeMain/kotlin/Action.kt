@file:OptIn(ExperimentalForeignApi::class)

import interop.*
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.fclose
import platform.posix.fgets
import platform.posix.fopen
import platform.posix.system
import ui.SelectorUi


sealed class Action {
    abstract fun execute(paths: ProjectPaths): Int

    protected fun stopDaemonIfRunning(socketPath: String): Boolean {
        if (isDaemonRunning(socketPath)) {
            println("Stopping daemon...")
            sendDaemonCommand(socketPath, "stop")
            SystemUtils.sleep(1)
            return true
        }
        return false
    }

    data object Start : Action() {
        override fun execute(paths: ProjectPaths): Int {
            if (isDaemonRunning(paths.socketPath)) {
                println("Watcher is already running.")
            } else {
                Watcher(paths.watchDir).start()
            }
            return 0
        }
    }

    data object InternalDaemon : Action() {
        override fun execute(paths: ProjectPaths): Int {
            Watcher(paths.watchDir).runForeground()
            return 0
        }
    }

    data object Stop : Action() {
        override fun execute(paths: ProjectPaths): Int {
            if (!isDaemonRunning(paths.socketPath)) {
                println("Watcher is not running.")
                return 1
            } else {
                val res = sendDaemonCommand(paths.socketPath, "stop")
                println(res ?: "Watcher stop command sent.")
                return 0
            }
        }
    }

    data object Restart : Action() {
        override fun execute(paths: ProjectPaths): Int {
            stopDaemonIfRunning(paths.socketPath)
            println("Restarting watcher watching: ${paths.watchDir}")
            Watcher(paths.watchDir).start()
            return 0
        }
    }

    data object Status : Action() {
        override fun execute(paths: ProjectPaths): Int {
            SystemUtils.printDaemonStatus(
                paths.pidFile,
                "${paths.daemonDir}/daemon.log",
                isDaemonRunning(paths.socketPath)
            )
            return 0
        }
    }

    data object Log : Action() {
        override fun execute(paths: ProjectPaths): Int {
            val logFilePath = "${paths.daemonDir}/daemon.log"
            val logFile = fopen(logFilePath, "r")
            if (logFile != null) {
                try {
                    val lineBuffer = ByteArray(1024)
                    lineBuffer.usePinned { pinned ->
                        while (true) {
                            val line = fgets(pinned.addressOf(0), 1024, logFile) ?: break
                            print(line.toKString())
                        }
                    }
                } finally {
                    fclose(logFile)
                }
                return 0
            } else {
                println("Log file missing.")
                return 1
            }
        }
    }

    data class Delete(val force: Boolean = false) : Action() {
        override fun execute(paths: ProjectPaths): Int {
            val proceed = if (force) {
                true
            } else {
                print("Are you sure you want to delete all history and daemon data at ${paths.repoPath}? [y/N]: ")
                val input = readlnOrNull()?.trim()?.lowercase()
                input == "y" || input == "yes"
            }

            if (proceed) {
                stopDaemonIfRunning(paths.socketPath)
                println("Deleting history and data at ${paths.repoPath}...")
                system("rm -rf \"${paths.repoPath}\"")
                println("Successfully deleted all history and data.")
                return 0
            } else {
                println("Deletion cancelled.")
                return 1
            }
        }
    }

    data class Commit(val message: String? = null) : Action() {
        override fun execute(paths: ProjectPaths): Int {
            if (!isDaemonRunning(paths.socketPath)) {
                println("Watcher not running. Starting in background...")
                Watcher(paths.watchDir).start()
                SystemUtils.sleep(1)
            }
            Repository(paths.repoPath).use { repo ->
                repo.init()
                repo.add("history.txt")
                val commitMsg = message ?: "Imported custom history snapshot"
                val commitHash = repo.commit(
                    commitMsg,
                    Commiter("History Migrator", "migrator@example.com")
                )
                println("Successfully committed: $commitHash")
            }
            return 0
        }
    }

    data object Select : Action() {
        override fun execute(paths: ProjectPaths): Int {
            if (!isDaemonRunning(paths.socketPath)) {
                println("Watcher not running. Starting in background...")
                Watcher(paths.watchDir).start()
                SystemUtils.sleep(1)
            }

            val dbCommits = try {
                Repository(paths.repoPath).use { repo ->
                    repo.init()
                    repo.getCommits()
                }
            } catch (e: Exception) {
                println("Error reading commits: ${e.message}")
                return 1
            }

            if (dbCommits.isEmpty()) {
                println("No commits found in history repository.")
                return 0
            }

            val commits = listOf(
                CommitInfo("latest", "Latest changes", "Working Tree", "")
            ) + dbCommits

            val selector = SelectorUi(commits, paths)
            val selectedCommit = selector.show()

            if (selectedCommit != null) {
                if (selectedCommit.hash != "latest") {
                    system("git -C \"${paths.repoPath}\" diff ${selectedCommit.hash} HEAD")
                } else {
                    println("Selected latest commit. No diff with HEAD needed.")
                }
            }

            return 0
        }
    }


    data class Unknown(val command: String) : Action() {
        override fun execute(paths: ProjectPaths): Int {
            println("Error: Unrecognized command '$command'")
            println("Usage: lifeline [start|stop|restart|status|log|delete|commit|select] [options]")
            println("Options:")
            println("  delete -f, --force      Force deletion without confirmation")
            println("  commit -m, --message    Provide a custom commit message")
            return 1
        }
    }

    companion object {
        fun fromArgs(args: Array<String>): Action {
            if (args.isEmpty()) return Select
            val command = args[0].lowercase()
            val remainingArgs = args.drop(1)
            
            return when (command) {
                "start" -> Start
                "stop" -> Stop
                "restart" -> Restart
                "log" -> Log
                "status" -> Status
                "internal-daemon" -> InternalDaemon
                "select" -> Select
                "delete" -> {
                    val force = remainingArgs.contains("-f") || remainingArgs.contains("--force")
                    Delete(force)
                }
                "commit" -> {
                    val msgIndex = remainingArgs.indexOfFirst { it == "-m" || it == "--message" }
                    val message = if (msgIndex != -1 && msgIndex + 1 < remainingArgs.size) {
                        remainingArgs[msgIndex + 1]
                    } else {
                        null
                    }
                    Commit(message)
                }
                else -> Unknown(command)
            }
        }
    }
}
