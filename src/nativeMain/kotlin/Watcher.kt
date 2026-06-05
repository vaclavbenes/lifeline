@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

import interop.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.milliseconds

class Watcher(private val watchDir: String, private val isTest: Boolean = false) {

    private val paths = ProjectPaths(watchDir)
    private var serverFd: Int = -1
    private var isRunning = true

    fun start() {
        if (isTest) {
            println("Starting history watcher process (test mode)...")
            if (!doubleFork(shouldExitParent = false)) return
            runForeground()
        } else {
            println("Starting history watcher process (version ${BuildInfo.VERSION})...")
            doubleFork(shouldExitParent = true)
            execSelfAsDaemon(paths.projectName, paths.repoPath)
        }
    }

    fun runForeground() {
        // Watcher environment setup
        setupDaemonEnvironment(watchDir, paths.daemonDir, paths.repoPath)

        // Perform initial import if the history repository contains only config/metadata files
        if (isRepoEmpty(paths.repoPath)) {
            try {
                Repository(paths.repoPath).use { repo ->
                    repo.init()
                    
                    // Add .gitignore to the index and copy/add other files
                    repo.add(".gitignore")
                    
                    val excludeDirs = config.getExcludeDirs(paths.repoPath)
                    val initialFiles = scanDirectory(watchDir, excludeDirs)
                    
                    val msgBuilder = StringBuilder()
                    msgBuilder.append("Auto-update: ${initialFiles.size + 1} added, 0 modified, 0 deleted\n")
                    msgBuilder.append("- ADD: .gitignore\n")
                    
                    if (initialFiles.isNotEmpty()) {
                        log("INFO", "Performing initial import of ${initialFiles.size} existing files...")
                        for ((filePath, _) in initialFiles) {
                            val relativePath = filePath.removePrefix(watchDir).trimStart('/')
                            log("DEBUG", "Importing file: $relativePath")
                            val destPath = "${paths.repoPath}/$relativePath"
                            copyFile(filePath, destPath)
                            repo.add(relativePath)
                        }
                        for ((filePath, _) in initialFiles) {
                            val relativePath = filePath.removePrefix(watchDir).trimStart('/')
                            msgBuilder.append("- ADD: $relativePath\n")
                        }
                    }
                    
                    repo.commit(
                        msgBuilder.toString().trim(),
                        Commiter("Lifeline Watcher", "daemon@lifeline.me")
                    )
                    log("INFO", "Initial import completed.")
                }
            } catch (e: Exception) {
                // Ignore git setup errors during initial bootstrap
            }
        }

        val daemonPid = redirectLogsAndWritePid(paths.daemonDir, paths.projectName, paths.pidFile)

        log("INFO", "History watcher process started (version ${BuildInfo.VERSION}) with PID $daemonPid")

        // Start watcher execution loop with exception tracing
        runBlocking {
            try {
                runDaemonLoop()
            } catch (t: Throwable) {
                log("ERROR", "History watcher loop crashed with exception: ${t.message}")
                writeCrashLog(paths.repoPath, t.message)
            }
        }
    }

    private suspend fun runDaemonLoop() {
        log("INFO", "Initializing history watcher network interface...")
        serverFd = setupServerSocket(paths.socketPath)
        if (serverFd < 0) {
            log("ERROR", "Failed to setup server socket.")
            return
        }

        log("INFO", "Performing initial directory scan...")
        val excludeDirs = config.getExcludeDirs(paths.repoPath)
        log("DEBUG", "Excluding paths matching: ${excludeDirs.joinToString(", ")}")
        var fileStates = scanDirectory(watchDir, excludeDirs)
        log("INFO", "Initial scan completed. Monitored files count: ${fileStates.size}")
        for (file in fileStates.keys) {
            val relativePath = file.removePrefix(watchDir).trimStart('/')
            log("DEBUG", "Monitored file: $relativePath")
        }
        log("INFO", "History watcher fully active. Watching directory: $watchDir")

        while (isRunning) {
            // Check for new clients / command events
            handleNetworkCommands()

            // Scan directory and find changes
            val newState = scanDirectory(watchDir, excludeDirs)
            val changes = detectChanges(fileStates, newState)

            if (changes.isNotEmpty()) {
                log("INFO", "Filesystem changes detected: ${changes.size} operations pending")
                handleChanges(changes)
                fileStates = newState
            }

            delay(1000.milliseconds)
        }

        cleanup()
    }

    private fun handleNetworkCommands() {
        if (serverFd < 0) return

        val clientFd = acceptClient(serverFd, config.daemonTimeoutSec)
        if (clientFd >= 0) {
            val command = readClientCommand(clientFd)
            if (command != null) {
                log("DEBUG", "Received socket command: '$command'")
                if (command == "stop") {
                    isRunning = false
                    writeClientResponse(clientFd, "Watcher stopping...\n")
                } else if (command == "status") {
                    writeClientResponse(clientFd, "Daemon running\n")
                }
            }
            closeSocket(clientFd)
        }
    }

    private fun handleChanges(changes: List<FileChange>) {
        try {
            log("INFO", "Opening history Git repository...")
            Repository(paths.repoPath).use { repo ->
                repo.init()
                for (change in changes) {
                    val relativePath = change.filePath.removePrefix(watchDir).trimStart('/')
                    val destPath = "${paths.repoPath}/$relativePath"

                    log("DEBUG", "File Change - Type: ${change.type}, File: $relativePath")
                    if (change.type != ChangeType.DELETED) {
                        log("DEBUG", "Copying $relativePath to history snapshot folder")
                        copyFile(change.filePath, destPath)
                        log("DEBUG", "Adding $relativePath to Git index")
                        repo.add(relativePath)
                    } else {
                        log("DEBUG", "Deleting history snapshot file: $relativePath")
                        platform.posix.unlink(destPath)
                    }
                }

                val added = changes.filter { it.type == ChangeType.ADDED }
                val modified = changes.filter { it.type == ChangeType.MODIFIED }
                val deleted = changes.filter { it.type == ChangeType.DELETED }

                val msgBuilder = StringBuilder()
                msgBuilder.append("Auto-update: ${added.size} added, ${modified.size} modified, ${deleted.size} deleted\n")

                for (change in added) {
                    val relativePath = change.filePath.removePrefix(watchDir).trimStart('/')
                    msgBuilder.append("- ADD: $relativePath\n")
                }
                for (change in modified) {
                    val relativePath = change.filePath.removePrefix(watchDir).trimStart('/')
                    msgBuilder.append("- MOD: $relativePath\n")
                }
                for (change in deleted) {
                    val relativePath = change.filePath.removePrefix(watchDir).trimStart('/')
                    msgBuilder.append("- DEL: $relativePath\n")
                }

                log("INFO", "Committing changes to Git history...")
                val commitHash =
                    repo.commit(msgBuilder.toString().trim(), Commiter("Lifeline Watcher", "daemon@lifeline.me"))
                log("INFO", "Successfully committed: $commitHash")
            }
        } catch (e: Exception) {
            log("ERROR", "Error updating history repository: ${e.message}")
        }
    }

    private fun cleanup() {
        log("INFO", "Cleaning up watcher interfaces...")
        if (serverFd >= 0) {
            closeSocket(serverFd)
        }
        unlinkSocketAndPid(paths.socketPath, paths.pidFile)
        log("INFO", "History watcher stopped successfully.")
    }

    private fun log(level: String, message: String) {
        println("[${getCurrentTimestamp()}] [$level] $message")
        platform.posix.fflush(platform.posix.stdout)
    }
}

enum class ChangeType { ADDED, MODIFIED, DELETED }
data class FileChange(val filePath: String, val type: ChangeType)

private fun detectChanges(oldState: Map<String, Long>, newState: Map<String, Long>): List<FileChange> {
    val changes = mutableListOf<FileChange>()
    for ((file, mtime) in newState) {
        val oldMtime = oldState[file]
        if (oldMtime == null) {
            changes.add(FileChange(file, ChangeType.ADDED))
        } else if (oldMtime != mtime) {
            changes.add(FileChange(file, ChangeType.MODIFIED))
        }
    }
    for (file in oldState.keys) {
        if (!newState.containsKey(file)) {
            changes.add(FileChange(file, ChangeType.DELETED))
        }
    }
    return changes
}
