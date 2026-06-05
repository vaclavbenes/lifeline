@file:OptIn(ExperimentalForeignApi::class)

import kotlinx.cinterop.*
import platform.posix.exit
import interop.*

fun main(args: Array<String>) {
    val currentDir = SystemUtils.getCurrentWorkingDirectory()
    val paths = ProjectPaths(currentDir)
    
    val action = Action.fromArgs(args)

    try {
        val exitCode = action.execute(paths)
        if (exitCode != 0) {
            exit(exitCode)
        }
    } catch (e: Exception) {
        println("Error: ${e.message ?: "An unexpected error occurred"}")
        exit(1)
    }
}
