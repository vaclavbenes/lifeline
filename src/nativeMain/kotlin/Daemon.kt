@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import platform.posix.*
import kotlin.time.Duration.Companion.milliseconds

typealias sockaddr_un = libgit2.my_sockaddr_un

const val FALLBACK_NAME = "lifeline"

class Daemon(private val watchDir: String, private val isTest: Boolean = false) {

    private val paths = ProjectPaths(watchDir)
    private var serverFd: Int = -1
    private var isRunning = true

    fun start() {
        if (isTest) {
            println("Starting daemon process (test mode)...")
            if (!doubleFork(shouldExitParent = false)) return
            runForeground()
        } else {
            println("Starting daemon process (version ${BuildInfo.VERSION})...")
            doubleFork(shouldExitParent = true)
            execSelfAsDaemon()
        }
    }

    private fun doubleFork(shouldExitParent: Boolean): Boolean {
        val pid = fork()
        if (pid < 0) {
            println("Fork failed.")
            exit(1)
        }
        if (pid > 0) {
            if (shouldExitParent) {
                exit(0)
            }
            return false // First parent continues (in test mode)
        }

        // Child process becomes session leader
        if (setsid() < 0) {
            exit(1)
        }

        val pid2 = fork()
        if (pid2 < 0) {
            println("Second fork failed.")
            exit(1)
        }
        if (pid2 > 0) {
            // Second parent exits
            exit(0)
        }
        return true // Grandchild continues execution
    }

    fun runForeground() {
        // Daemon environment setup
        umask(0u)
        chdir(watchDir)

        // Close standard file descriptors and redirect to logs/null
        close(0)
        close(1)
        close(2)
        open("/dev/null", O_RDONLY)
        createDirectories(paths.daemonDir)

        // Write .gitignore if it doesn't exist to ignore build, metadata, and daemon folders in the history repo
        val gitignorePath = "${paths.repoPath}/.gitignore"
        val gitignoreExists = access(gitignorePath, F_OK) == 0
        if (!gitignoreExists) {
            val fGitignore = fopen(gitignorePath, "w")
            if (fGitignore != null) {
                fprintf(fGitignore, "daemon/\n.gradle/\n.idea/\n.kotlin/\nbuild/\n")
                fclose(fGitignore)
            }
        }

        // Perform initial import if the history repository contains only config/metadata files
        if (isRepoEmpty(paths.repoPath)) {
            try {
                Repository(paths.repoPath).use { repo ->
                    repo.init()
                    
                    // Add .gitignore to the index and copy/add other files
                    repo.add(".gitignore")
                    
                    val excludeDirs = Config.getExcludeDirs(paths.repoPath)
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
                        Commiter("Lifeline Daemon", "daemon@lifeline.me")
                    )
                    log("INFO", "Initial import completed.")
                }
            } catch (e: Exception) {
                // Ignore git setup errors during initial bootstrap
            }
        }

        open("${paths.daemonDir}/daemon.log", O_WRONLY or O_CREAT or O_APPEND, 420)
        open("${paths.daemonDir}/daemon.err", O_WRONLY or O_CREAT or O_APPEND, 420)

        // Set process/thread name in macOS
        pthread_setname_np("${paths.projectName}-daemon")

        // Write PID file
        val daemonPid = getpid()
        val fPid = fopen(paths.pidFile, "w")
        if (fPid != null) {
            fprintf(fPid, "%d", daemonPid)
            fclose(fPid)
        }

        log("INFO", "Daemon process started (version ${BuildInfo.VERSION}) with PID $daemonPid")

        // Start daemon execution loop with exception tracing
        runBlocking {
            try {
                runDaemonLoop()
            } catch (t: Throwable) {
                log("ERROR", "Daemon loop crashed with exception: ${t.message}")
                val errFile = fopen("${paths.repoPath}/daemon.err", "a")
                if (errFile != null) {
                    fprintf(errFile, "[%s] Daemon crashed: %s\n", getCurrentTimestamp().cstr, t.message?.cstr)
                    fclose(errFile)
                }
                fflush(stderr)
            }
        }
    }

    private fun execSelfAsDaemon() {
        val resolvePath = getCurrentExecutablePath()
        memScoped {
            val args = allocArray<CPointerVar<ByteVar>>(3)
            args[0] = resolvePath.cstr.getPointer(this)
            args[1] = "internal-daemon".cstr.getPointer(this)
            args[2] = null

            execvp(resolvePath, args)
            // If execvp returns, it failed
            val err = errno
            val errorMsg = strerror(err)?.toKString()
            val errFile = fopen("${paths.repoPath}/daemon.err", "a")
            if (errFile != null) {
                fprintf(errFile, "Failed to exec daemon process: %s (errno: %d)\n", errorMsg?.cstr, err)
                fclose(errFile)
            }
            exit(1)
        }
    }

    private fun getCurrentExecutablePath(): String {
        return memScoped {
            val sizeVar = alloc<uint32_tVar>()
            sizeVar.value = 1024u
            var buf = allocArray<ByteVar>(sizeVar.value.toInt())

            if (libgit2._NSGetExecutablePath(buf, sizeVar.ptr) != 0) {
                // Buffer was too small. sizeVar.value has been updated with the required size.
                val requiredSize = sizeVar.value.toInt()
                buf = allocArray<ByteVar>(requiredSize)
                if (libgit2._NSGetExecutablePath(buf, sizeVar.ptr) != 0) {
                    // Fallback path if resolution fails completely
                    return FALLBACK_NAME
                }
            }
            buf.toKString()
        }
    }

    private suspend fun runDaemonLoop() {
        log("INFO", "Initializing daemon network interface...")
        setupServerSocket()

        log("INFO", "Performing initial directory scan...")
        val excludeDirs = Config.getExcludeDirs(paths.repoPath)
        log("DEBUG", "Excluding paths matching: ${excludeDirs.joinToString(", ")}")
        var fileStates = scanDirectory(watchDir, excludeDirs)
        log("INFO", "Initial scan completed. Monitored files count: ${fileStates.size}")
        for (file in fileStates.keys) {
            val relativePath = file.removePrefix(watchDir).trimStart('/')
            log("DEBUG", "Monitored file: $relativePath")
        }
        log("INFO", "Daemon fully active. Watching directory: $watchDir")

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

    private fun setupServerSocket() {
        unlink(paths.socketPath)
        serverFd = socket(AF_UNIX, SOCK_STREAM, 0)
        if (serverFd < 0) {
            log("ERROR", "Failed to create socket.")
            return
        }

        memScoped {
            val addr = alloc<sockaddr_un>()
            addr.sun_len = sizeOf<sockaddr_un>().toUByte()
            addr.sun_family = AF_UNIX.toUByte()

            val pathStr = paths.socketPath.cstr
            memcpy(addr.sun_path, pathStr, pathStr.size.toULong())

            if (bind(serverFd, addr.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) < 0) {
                log("ERROR", "Socket bind failed for UNIX path: ${paths.socketPath}")
                close(serverFd)
                serverFd = -1
                return
            }

            if (listen(serverFd, 5) < 0) {
                log("ERROR", "Socket listen failed.")
                close(serverFd)
                serverFd = -1
                return
            }

            // Set socket to non-blocking mode
            fcntl(serverFd, F_SETFL, O_NONBLOCK)
            log("INFO", "UNIX socket listening on: ${paths.socketPath}")
        }
    }

    private fun handleNetworkCommands() {
        if (serverFd < 0) return

        val clientFd = accept(serverFd, null, null)
        if (clientFd >= 0) {
            memScoped {
                // Set a timeout to prevent the daemon from hanging on slow/broken connections
                val timeout = alloc<timeval>()
                timeout.tv_sec = Config.DAEMON_TIMEOUT_SEC.toLong()
                timeout.tv_usec = 0
                setsockopt(clientFd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert())

                // Prevent SIGPIPE on macOS if the client disconnects before we write the response
                val noSigPipe = alloc<IntVar>()
                noSigPipe.value = 1
                setsockopt(clientFd, SOL_SOCKET, SO_NOSIGPIPE, noSigPipe.ptr, sizeOf<IntVar>().convert())

                val buffer = ByteArray(257) // 1 extra byte for null terminator
                buffer.usePinned { pinned ->
                    val bytesRead = recv(clientFd, pinned.addressOf(0), 256uL, 0)
                    if (bytesRead > 0) {
                        buffer[bytesRead.toInt()] = 0 // Secure null termination
                        val command = buffer.toKString().trim()
                        log("DEBUG", "Received socket command: '$command'")
                        if (command == "stop") {
                            isRunning = false
                            val response = "Daemon stopping...\n"
                            send(clientFd, response.cstr, response.length.toULong(), 0)
                        } else if (command == "status") {
                            val response = "Daemon running\n"
                            send(clientFd, response.cstr, response.length.toULong(), 0)
                        }
                    }
                }
            }
            close(clientFd)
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
                        unlink(destPath)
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
                    repo.commit(msgBuilder.toString().trim(), Commiter("Lifeline Daemon", "daemon@lifeline.me"))
                log("INFO", "Successfully committed: $commitHash")
            }
        } catch (e: Exception) {
            log("ERROR", "Error updating history repository: ${e.message}")
        }
    }

    private fun cleanup() {
        log("INFO", "Cleaning up daemon interfaces...")
        if (serverFd >= 0) {
            close(serverFd)
        }
        unlink(paths.socketPath)
        unlink(paths.pidFile)
        log("INFO", "Daemon stopped successfully.")
    }

    private fun log(level: String, message: String) {
        println("[${getCurrentTimestamp()}] [$level] $message")
        fflush(stdout)
    }
}

enum class ChangeType { ADDED, MODIFIED, DELETED }
data class FileChange(val filePath: String, val type: ChangeType)

private fun scanDirectory(dirPath: String, excludeDirs: Set<String>): Map<String, Long> {
    val result = mutableMapOf<String, Long>()
    val dir = opendir(dirPath) ?: return result
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue

            val fullPath = if (dirPath.endsWith("/")) "$dirPath$name" else "$dirPath/$name"
            if (excludeDirs.any { fullPath.contains(it) }) continue

            val type = entry.pointed.d_type.toInt()
            if (type == DT_DIR) {
                result.putAll(scanDirectory(fullPath, excludeDirs))
            } else if (type == DT_REG) {
                memScoped {
                    val statBuf = alloc<stat>()
                    if (stat(fullPath, statBuf.ptr) == 0) {
                        result[fullPath] = statBuf.st_mtimespec.tv_sec
                    }
                }
            }
        }
    } finally {
        closedir(dir)
    }
    return result
}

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

private fun isRepoEmpty(repoPath: String): Boolean {
    val dir = opendir(repoPath) ?: return true
    var isEmpty = true
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == ".." || name == ".git" || name == ".gitignore" || name == "daemon") continue
            isEmpty = false
            break
        }
    } finally {
        closedir(dir)
    }
    return isEmpty
}

private fun createDirectories(path: String) {
    val parts = path.split("/")
    var current = ""
    for (part in parts) {
        if (part.isEmpty() && current.isEmpty()) {
            current = "/"
            continue
        }
        current = if (current == "/") "/$part" else "$current/$part"
        mkdir(current, 493.toUShort())
    }
}

private fun copyFile(sourcePath: String, destPath: String) {
    val src = fopen(sourcePath, "rb") ?: return
    val parentDir = destPath.substringBeforeLast("/")
    createDirectories(parentDir)
    val dest = fopen(destPath, "wb")
    if (dest == null) {
        fclose(src)
        return
    }

    val buffer = ByteArray(4096)
    buffer.usePinned { pinned ->
        while (true) {
            val bytesRead = fread(pinned.addressOf(0), 1u, 4096u, src)
            if (bytesRead == 0uL) break
            fwrite(pinned.addressOf(0), 1u, bytesRead, dest)
        }
    }
    fclose(src)
    fclose(dest)
}

private fun getCurrentTimestamp(): String {
    return memScoped {
        val t = alloc<time_tVar>()
        time(t.ptr)
        val timeInfo = localtime(t.ptr) ?: return "unknown"
        val buffer = allocArray<ByteVar>(64)
        strftime(buffer, 64u, "%Y-%m-%d %H:%M:%S", timeInfo)
        buffer.toKString()
    }
}

// Daemon control functions for CLI client
fun sendDaemonCommand(socketPath: String, command: String): String? {
    val clientFd = socket(AF_UNIX, SOCK_STREAM, 0)
    if (clientFd < 0) return null

    var response: String? = null
    memScoped {
        // Set a timeout to prevent client calls from hanging indefinitely
        val timeout = alloc<timeval>()
        timeout.tv_sec = Config.CLIENT_TIMEOUT_SEC.toLong()
        timeout.tv_usec = 0
        setsockopt(clientFd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert())
        setsockopt(clientFd, SOL_SOCKET, SO_SNDTIMEO, timeout.ptr, sizeOf<timeval>().convert())

        // Prevent SIGPIPE on macOS if the server disconnects unexpectedly
        val noSigPipe = alloc<IntVar>()
        noSigPipe.value = 1
        setsockopt(clientFd, SOL_SOCKET, SO_NOSIGPIPE, noSigPipe.ptr, sizeOf<IntVar>().convert())

        val addr = alloc<sockaddr_un>()
        addr.sun_len = sizeOf<sockaddr_un>().toUByte()
        addr.sun_family = AF_UNIX.toUByte()

        val pathStr = socketPath.cstr
        memcpy(addr.sun_path, pathStr, pathStr.size.toULong())

        if (connect(clientFd, addr.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) == 0) {
            send(clientFd, command.cstr, command.length.toULong(), 0)

            val buffer = ByteArray(257) // 1 extra byte for null terminator
            val bytesRead = recv(clientFd, buffer.refTo(0), 256uL, 0)
            if (bytesRead > 0) {
                buffer[bytesRead.toInt()] = 0 // Secure null termination
                response = buffer.toKString().trim()
            }
        }
    }
    close(clientFd)
    return response
}

fun isDaemonRunning(socketPath: String): Boolean {
    return sendDaemonCommand(socketPath, "status") == "Daemon running"
}
