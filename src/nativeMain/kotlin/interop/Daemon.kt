@file:OptIn(ExperimentalForeignApi::class)

package interop

import kotlinx.cinterop.*
import platform.posix.*

typealias sockaddr_un = libgit2.my_sockaddr_un

const val FALLBACK_NAME = "lifeline"

fun doubleFork(shouldExitParent: Boolean): Boolean {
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

fun execSelfAsDaemon(projectName: String, repoPath: String) {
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
        val errFile = fopen("$repoPath/daemon.err", "a")
        if (errFile != null) {
            fprintf(errFile, "Failed to exec daemon process: %s (errno: %d)\n", errorMsg?.cstr, err)
            fclose(errFile)
        }
        exit(1)
    }
}

fun getCurrentExecutablePath(): String {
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

fun setupServerSocket(socketPath: String): Int {
    unlink(socketPath)
    val serverFd = socket(AF_UNIX, SOCK_STREAM, 0)
    if (serverFd < 0) {
        return -1
    }

    memScoped {
        val addr = alloc<sockaddr_un>()
        addr.sun_len = sizeOf<sockaddr_un>().toUByte()
        addr.sun_family = AF_UNIX.toUByte()

        val pathStr = socketPath.cstr
        memcpy(addr.sun_path, pathStr, pathStr.size.toULong())

        if (bind(serverFd, addr.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) < 0) {
            close(serverFd)
            return -1
        }

        if (listen(serverFd, 5) < 0) {
            close(serverFd)
            return -1
        }

        // Set socket to non-blocking mode
        fcntl(serverFd, F_SETFL, O_NONBLOCK)
        return serverFd
    }
}

fun acceptClient(serverFd: Int, timeoutSec: Int): Int {
    val clientFd = accept(serverFd, null, null)
    if (clientFd < 0) return -1

    memScoped {
        // Set a timeout to prevent the daemon from hanging on slow/broken connections
        val timeout = alloc<timeval>()
        timeout.tv_sec = timeoutSec.toLong()
        timeout.tv_usec = 0
        setsockopt(clientFd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert())

        // Prevent SIGPIPE on macOS if the client disconnects before we write the response
        val noSigPipe = alloc<IntVar>()
        noSigPipe.value = 1
        setsockopt(clientFd, SOL_SOCKET, SO_NOSIGPIPE, noSigPipe.ptr, sizeOf<IntVar>().convert())
    }
    return clientFd
}

fun readClientCommand(clientFd: Int): String? {
    val buffer = ByteArray(257) // 1 extra byte for null terminator
    return buffer.usePinned { pinned ->
        val bytesRead = recv(clientFd, pinned.addressOf(0), 256uL, 0)
        if (bytesRead > 0) {
            buffer[bytesRead.toInt()] = 0 // Secure null termination
            buffer.toKString().trim()
        } else {
            null
        }
    }
}

fun writeClientResponse(clientFd: Int, response: String) {
    send(clientFd, response.cstr, response.length.toULong(), 0)
}

fun closeSocket(fd: Int) {
    close(fd)
}

fun setupDaemonEnvironment(watchDir: String, daemonDir: String, repoPath: String) {
    umask(0u)
    chdir(watchDir)
    close(0)
    close(1)
    close(2)
    open("/dev/null", O_RDONLY)
    createDirectories(daemonDir)

    // Write .gitignore if it doesn't exist
    val gitignorePath = "$repoPath/.gitignore"
    val gitignoreExists = access(gitignorePath, F_OK) == 0
    if (!gitignoreExists) {
        val fGitignore = fopen(gitignorePath, "w")
        if (fGitignore != null) {
            fprintf(fGitignore, "daemon/\n.gradle/\n.idea/\n.kotlin/\nbuild/\n")
            fclose(fGitignore)
        }
    }
}

fun redirectLogsAndWritePid(daemonDir: String, projectName: String, pidFile: String): Int {
    open("$daemonDir/daemon.log", O_WRONLY or O_CREAT or O_APPEND, 420)
    open("$daemonDir/daemon.err", O_WRONLY or O_CREAT or O_APPEND, 420)

    // Set process/thread name in macOS
    pthread_setname_np("$projectName-daemon")

    // Write PID file
    val daemonPid = getpid()
    val fPid = fopen(pidFile, "w")
    if (fPid != null) {
        fprintf(fPid, "%d", daemonPid)
        fclose(fPid)
    }
    return daemonPid
}

fun writeCrashLog(repoPath: String, message: String?) {
    val errFile = fopen("$repoPath/daemon.err", "a")
    if (errFile != null) {
        fprintf(errFile, "[%s] Daemon crashed: %s\n", getCurrentTimestamp().cstr, message?.cstr)
        fclose(errFile)
    }
    fflush(stderr)
}

fun unlinkSocketAndPid(socketPath: String, pidFile: String) {
    unlink(socketPath)
    unlink(pidFile)
}

fun copyFile(sourcePath: String, destPath: String) {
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

fun createDirectories(path: String) {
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

fun getCurrentTimestamp(): String {
    return memScoped {
        val t = alloc<time_tVar>()
        time(t.ptr)
        val timeInfo = localtime(t.ptr) ?: return "unknown"
        val buffer = allocArray<ByteVar>(64)
        strftime(buffer, 64u, "%Y-%m-%d %H:%M:%S", timeInfo)
        buffer.toKString()
    }
}

fun scanDirectory(dirPath: String, excludeDirs: Set<String>): Map<String, Long> {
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

fun isRepoEmpty(repoPath: String): Boolean {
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

fun sendDaemonCommand(socketPath: String, command: String): String? {
    val clientFd = socket(AF_UNIX, SOCK_STREAM, 0)
    if (clientFd < 0) return null

    var response: String? = null
    memScoped {
        // Set a timeout to prevent client calls from hanging indefinitely
        val timeout = alloc<timeval>()
        timeout.tv_sec = config.clientTimeoutSec.toLong()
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
