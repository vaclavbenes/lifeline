@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*

fun main(args: Array<String>) {
    val argument = args.firstOrNull()

    // Get actual current working directory to watch via high-level business utility
    val currentDir = SystemUtils.getCurrentWorkingDirectory()
    
    // Resolve project-specific path configurations dynamically
    val paths = ProjectPaths(currentDir)
    val repoPath = paths.repoPath
    val socketPath = paths.socketPath
    val action = Action.fromString(argument)

    when (action) {
        is Action.Start -> {
            if (isDaemonRunning(socketPath)) {
                println("Daemon is already running.")
            } else {
                Daemon(currentDir).start()
            }
        }
        is Action.InternalDaemon -> {
            Daemon(currentDir).runForeground()
        }
        is Action.Stop -> {
            if (!isDaemonRunning(socketPath)) {
                println("Daemon is not running.")
            } else {
                val res = sendDaemonCommand(socketPath, "stop")
                println(res ?: "Daemon stop command sent.")
            }
        }
        is Action.Restart -> {
            if (isDaemonRunning(socketPath)) {
                sendDaemonCommand(socketPath, "stop")
                // Wait briefly for daemon to cleanup and shut down
                SystemUtils.sleep(1)
            }
            println("Restarting daemon watching: $currentDir")
            Daemon(currentDir).start()
        }
        is Action.Status -> {
            SystemUtils.printDaemonStatus(paths.pidFile, "${paths.daemonDir}/daemon.log", isDaemonRunning(socketPath))
        }
        is Action.Log -> {
            val logFilePath = "${paths.daemonDir}/daemon.log"
            val logFile = platform.posix.fopen(logFilePath, "r")
            if (logFile != null) {
                val lineBuffer = ByteArray(1024)
                lineBuffer.usePinned { pinned ->
                    while (true) {
                        val line = platform.posix.fgets(pinned.addressOf(0), 1024, logFile) ?: break
                        print(line.toKString())
                    }
                }
                platform.posix.fclose(logFile)
            } else {
                println("Log file missing.")
            }
        }
        is Action.Delete -> {
            print("Are you sure you want to delete all history and daemon data at $repoPath? [y/N]: ")
            val input = readlnOrNull()?.trim()?.lowercase()
            if (input == "y" || input == "yes") {
                if (isDaemonRunning(socketPath)) {
                    println("Stopping daemon...")
                    sendDaemonCommand(socketPath, "stop")
                    SystemUtils.sleep(1)
                }
                println("Deleting history and data at $repoPath...")
                platform.posix.system("rm -rf \"$repoPath\"")
                println("Successfully deleted all history and data.")
            } else {
                println("Deletion cancelled.")
            }
        }
        is Action.Commit -> {
            // Default behavior: start daemon if not exists, and perform repository actions
            if (!isDaemonRunning(socketPath)) {
                println("Daemon not running. Starting in background...")
                Daemon(currentDir).start()
                // Wait briefly for daemon to initialize
                SystemUtils.sleep(1)
            }
            Repository(repoPath).use { repo ->
                repo.init()
                repo.add("history.txt")
                val commitHash = repo.commit("Imported custom history snapshot", Commiter("History Migrator", "migrator@example.com"))
                println("Successfully committed: $commitHash")
            }
        }
        is Action.Unknown -> {
            println("Error: Unrecognized command '${action.command}'")
            println("Usage: lifeline [start|stop|restart|status|log|delete]")
        }
    }
}
