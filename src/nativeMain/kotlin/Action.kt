@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import platform.posix.*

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
                println("Daemon is already running.")
            } else {
                Daemon(paths.watchDir).start()
            }
            return 0
        }
    }

    data object InternalDaemon : Action() {
        override fun execute(paths: ProjectPaths): Int {
            Daemon(paths.watchDir).runForeground()
            return 0
        }
    }

    data object Stop : Action() {
        override fun execute(paths: ProjectPaths): Int {
            if (!isDaemonRunning(paths.socketPath)) {
                println("Daemon is not running.")
                return 1
            } else {
                val res = sendDaemonCommand(paths.socketPath, "stop")
                println(res ?: "Daemon stop command sent.")
                return 0
            }
        }
    }

    data object Restart : Action() {
        override fun execute(paths: ProjectPaths): Int {
            stopDaemonIfRunning(paths.socketPath)
            println("Restarting daemon watching: ${paths.watchDir}")
            Daemon(paths.watchDir).start()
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
                println("Daemon not running. Starting in background...")
                Daemon(paths.watchDir).start()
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

    data class Unknown(val command: String) : Action() {
        override fun execute(paths: ProjectPaths): Int {
            println("Error: Unrecognized command '$command'")
            println("Usage: lifeline [start|stop|restart|status|log|delete|commit] [options]")
            println("Options:")
            println("  delete -f, --force      Force deletion without confirmation")
            println("  commit -m, --message    Provide a custom commit message")
            return 1
        }
    }

    companion object {
        fun fromArgs(args: Array<String>): Action {
            if (args.isEmpty()) return Commit(null)
            val command = args[0].lowercase()
            val remainingArgs = args.drop(1)
            
            return when (command) {
                "start" -> Start
                "stop" -> Stop
                "restart" -> Restart
                "log" -> Log
                "status" -> Status
                "internal-daemon" -> InternalDaemon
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
