@file:OptIn(ExperimentalForeignApi::class)

package interop

import kotlinx.cinterop.*
import platform.posix.*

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

    fun getTerminalSize(): Pair<Int, Int>? {
        return memScoped {
            val winsize = alloc<winsize>()
            if (ioctl(STDOUT_FILENO, TIOCGWINSZ, winsize.ptr) == 0) {
                Pair(winsize.ws_col.toInt(), winsize.ws_row.toInt())
            } else {
                null
            }
        }
    }

    fun runCommandAndCaptureOutput(command: String): String {
        val fp = popen(command, "r") ?: return "Error: Failed to run command."
        val buffer = ByteArray(4096)
        val output = StringBuilder()
        try {
            buffer.usePinned { pinned ->
                while (true) {
                     val bytesRead = fread(pinned.addressOf(0), 1u, buffer.size.toULong(), fp)
                     if (bytesRead == 0uL) break
                     output.append(buffer.decodeToString(endIndex = bytesRead.toInt()))
                }
            }
        } finally {
            pclose(fp)
        }
        return output.toString()
    }

    fun printDaemonStatus(pidFilePath: String, logFilePath: String, isRunning: Boolean) {
        if (!isRunning) {
            println("Daemon status: NOT RUNNING")
            return
        }

        println("Daemon status: RUNNING")

        // Read PID
        val pidFile = fopen(pidFilePath, "r")
        if (pidFile != null) {
            val buffer = ByteArray(64)
            buffer.usePinned { pinned ->
                val bytesRead = fread(pinned.addressOf(0), 1u, 64u, pidFile)
                if (bytesRead > 0uL) {
                    val pidStr = buffer.toKString().trim()
                    println("PID: $pidStr")
                }
            }
            fclose(pidFile)
        } else {
            println("PID: Unknown (PID file missing)")
        }
    }

    fun getVisibleLength(str: String): Int {
        var length = 0
        var i = 0
        while (i < str.length) {
            if (str[i] == '\u001B') {
                i++
                while (i < str.length) {
                    val c = str[i]
                    i++
                    if (c.isLetter()) break
                }
            } else {
                length++
                i++
            }
        }
        return length
    }

    fun truncateAnsiString(str: String, maxWidth: Int): String {
        val result = StringBuilder()
        var visibleChars = 0
        var i = 0
        val activeAnsiCodes = mutableListOf<String>()

        while (i < str.length) {
            if (str[i] == '\u001B') {
                val escapeSeq = StringBuilder()
                escapeSeq.append(str[i])
                i++
                while (i < str.length) {
                    val c = str[i]
                    escapeSeq.append(c)
                    i++
                    if (c.isLetter()) {
                        break
                    }
                }
                val seqStr = escapeSeq.toString()
                result.append(seqStr)

                if (seqStr.endsWith("m")) {
                    if (seqStr == "\u001B[0m" || seqStr == "\u001B[m") {
                        activeAnsiCodes.clear()
                    } else {
                        activeAnsiCodes.add(seqStr)
                    }
                }
            } else {
                if (visibleChars < maxWidth) {
                    result.append(str[i])
                    visibleChars++
                    i++
                } else {
                    if (activeAnsiCodes.isNotEmpty()) {
                        result.append("\u001B[0m")
                    }
                    break
                }
            }
        }
        return result.toString()
    }

    fun padAnsiString(str: String, width: Int): String {
        val len = getVisibleLength(str)
        return if (len >= width) {
            truncateAnsiString(str, width - 3) + "..."
        } else {
            str + " ".repeat(width - len)
        }
    }
}
