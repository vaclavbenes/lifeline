@file:OptIn(ExperimentalForeignApi::class)

package ui

import androidx.compose.runtime.*
import com.github.ajalt.mordant.rendering.TextColors.*
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.jakewharton.mosaic.layout.onKeyEvent
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.runMosaicBlocking
import com.jakewharton.mosaic.ui.Column
import com.jakewharton.mosaic.ui.Text
import interop.CommitInfo
import interop.ProjectPaths
import interop.SystemUtils
import interop.config
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import platform.posix.*

class SelectorUi(
    private val commits: List<CommitInfo>,
    private val paths: ProjectPaths
) {
    fun show(): CommitInfo? {
        var selectedIndex = 0
        var confirmed = false
        var cancelled = false

        val isStdoutPiped = isatty(1) == 0
        var savedStdoutFd = -1
        if (isStdoutPiped) {
            savedStdoutFd = dup(1)
            dup2(2, 1)
        }

        try {
            runMosaicBlocking {
                var activeIndex by remember { mutableStateOf(0) }
                var shouldExit by remember { mutableStateOf(false) }
                var currentDiffText by remember { mutableStateOf("Loading diff...") }
                var diffScrollOffset by remember { mutableStateOf(0) }
                var focusLeft by remember { mutableStateOf(true) }

                val activeCommit = commits.getOrNull(activeIndex)

                LaunchedEffect(activeIndex) {
                    currentDiffText = "Loading diff..."
                    diffScrollOffset = 0
                    if (activeCommit != null) {
                        if (activeCommit.hash == "latest") {
                            currentDiffText =
                                "No changes in diff."
                        } else {
                            val diff = withContext(Dispatchers.Default) {
                                SystemUtils.runCommandAndCaptureOutput("git -C \"${paths.repoPath}\" show --color=always ${activeCommit.hash}")
                            }
                            currentDiffText = diff
                        }
                    } else {
                        currentDiffText = ""
                    }
                }

                val diffLines = currentDiffText.lines()
                val termSize = SystemUtils.getTerminalSize() ?: Pair(80, 24)
                val cols = termSize.first
                val rows = termSize.second

                val useSideBySide = cols >= 100
                val usableHeight = (rows - 3).coerceAtLeast(5)

                val maxContentLength = commits.maxOfOrNull { commit ->
                    val shortHash = commit.hash.take(7)
                    val messageLine = commit.message.substringBefore('\n')
                    val authorInfo = commit.authorName
                    val content = config.leftPanelFormat
                        .replace("{hash}", shortHash)
                        .replace("{message}", messageLine)
                        .replace("{author}", authorInfo)
                    content.length
                } ?: 20

                val leftWidth = (maxContentLength + 5).coerceIn(12, 50)
                val rightWidth = cols - leftWidth - 6

                val listHeight = if (useSideBySide) usableHeight else 5
                val diffPaneHeight =
                    if (useSideBySide) usableHeight else (usableHeight - listHeight - 2).coerceAtLeast(5)

                val maxScrollOffset = (diffLines.size - diffPaneHeight).coerceAtLeast(0)
                if (diffScrollOffset > maxScrollOffset) {
                    diffScrollOffset = maxScrollOffset
                }

                val listStart = (activeIndex - listHeight / 2)
                    .coerceAtLeast(0)
                    .coerceAtMost(maximumValue = (commits.size - listHeight).coerceAtLeast(0))

                val visibleCommitsIndices = listStart until (listStart + listHeight).coerceAtMost(commits.size)

                fun formatLeftLine(index: Int, commit: CommitInfo, isSelected: Boolean): String {
                    val highlightPrefix = if (isSelected) {
                        if (focusLeft) (cyan + bold)(" > ") else (gray + bold)(" > ")
                    } else {
                        "   "
                    }
                    val hashStyle = if (isSelected) {
                        if (focusLeft) (cyan + bold) else gray
                    } else {
                        yellow
                    }

                    val shortHash = commit.hash.take(7)
                    val messageLine = commit.message.substringBefore('\n')
                    val authorInfo = commit.authorName

                    val content = config.leftPanelFormat
                        .replace("{hash}", shortHash)
                        .replace("{message}", messageLine)
                        .replace("{author}", authorInfo)

                    return if (useSideBySide) {
                        val maxContentLen = leftWidth - 5
                        val truncatedContent = if (content.length > maxContentLen) {
                            content.take(maxContentLen - 3) + "..."
                        } else {
                            content
                        }
                        val ansiLine = "$highlightPrefix${hashStyle(truncatedContent)}"
                        SystemUtils.padAnsiString(ansiLine, leftWidth)
                    } else {
                        val maxContentLen = cols - 5
                        val truncatedContent = if (content.length > maxContentLen) {
                            content.take(maxContentLen - 3) + "..."
                        } else {
                            content
                        }
                        "$highlightPrefix${hashStyle(truncatedContent)}"
                    }
                }

                Column(
                    modifier = Modifier.onKeyEvent { event ->
                        handleKeyEvent(
                            key = event.key,
                            commitsSize = commits.size,
                            maxScrollOffset = maxScrollOffset,
                            diffPaneHeight = diffPaneHeight,
                            currentActiveIndex = activeIndex,
                            currentDiffScrollOffset = diffScrollOffset,
                            currentFocusLeft = focusLeft,
                            setActiveIndex = { activeIndex = it },
                            setDiffScrollOffset = { diffScrollOffset = it },
                            setFocusLeft = { focusLeft = it },
                            setSelectedIndex = { selectedIndex = it },
                            setConfirmed = { confirmed = it },
                            setShouldExit = { shouldExit = it },
                            setCancelled = { cancelled = it }
                        )
                    }
                ) {
                    val focusInfo =
                        if (focusLeft) "${(cyan + bold)("[Commits]")} | Diff" else "Commits | ${(cyan + bold)("[Diff]")}"
                    val headerText = bold("Browse ($focusInfo) | UP/DOWN: move | ENTER: select | ESC: exit")
                    Text(SystemUtils.truncateAnsiString(headerText, (cols - 2).coerceAtLeast(10)))

                    if (useSideBySide) {
                        val visibleDiffLines = diffLines.drop(diffScrollOffset).take(usableHeight)
                        for (i in 0 until usableHeight) {
                            val commitIndex = listStart + i
                            val leftLine = if (commitIndex < commits.size) {
                                val isSelected = commitIndex == activeIndex
                                val commit = commits[commitIndex]
                                formatLeftLine(commitIndex, commit, isSelected)
                            } else {
                                " ".repeat(leftWidth)
                            }
                            val rawRightLine =
                                (visibleDiffLines.getOrNull(i) ?: "").replace("\t", "    ").replace("\r", "")
                            val rightLine = SystemUtils.truncateAnsiString(rawRightLine, rightWidth)
                            val separator = if (focusLeft) " ${cyan("┃")} " else " ${magenta("┃")} "
                            Text(leftLine + separator + rightLine)
                        }
                    } else {
                        visibleCommitsIndices.forEach { index ->
                            val isSelected = index == activeIndex
                            val commit = commits[index]
                            Text(formatLeftLine(index, commit, isSelected))
                        }

                        val borderCols = (cols - 2).coerceAtLeast(0)
                        val borderLine = "─".repeat(borderCols)
                        val border = if (focusLeft) cyan(borderLine) else magenta(borderLine)
                        Text(border)

                        val visibleDiffLines = diffLines.drop(diffScrollOffset).take(diffPaneHeight)
                        visibleDiffLines.forEach { line ->
                            val rawLine = line.replace("\t", "    ").replace("\r", "")
                            Text(SystemUtils.truncateAnsiString(rawLine, borderCols))
                        }
                        val diffLinesCount = visibleDiffLines.size
                        for (i in diffLinesCount until diffPaneHeight) {
                            Text("")
                        }
                    }
                }

                if (!shouldExit) {
                    LaunchedEffect(Unit) {
                        awaitCancellation()
                    }
                }
            }
        } finally {
            if (isStdoutPiped && savedStdoutFd != -1) {
                fflush(stdout)
                dup2(savedStdoutFd, 1)
                close(savedStdoutFd)
            }
        }

        return if (confirmed && !cancelled) commits.getOrNull(selectedIndex) else null
    }
}

fun handleKeyEvent(
    key: String,
    commitsSize: Int,
    maxScrollOffset: Int,
    diffPaneHeight: Int,
    currentActiveIndex: Int,
    currentDiffScrollOffset: Int,
    currentFocusLeft: Boolean,
    setActiveIndex: (Int) -> Unit,
    setDiffScrollOffset: (Int) -> Unit,
    setFocusLeft: (Boolean) -> Unit,
    setSelectedIndex: (Int) -> Unit,
    setConfirmed: (Boolean) -> Unit,
    setShouldExit: (Boolean) -> Unit,
    setCancelled: (Boolean) -> Unit
): Boolean {
    return when (key) {
        "ArrowUp" -> {
            if (currentFocusLeft) {
                if (currentActiveIndex > 0) setActiveIndex(currentActiveIndex - 1)
            } else {
                if (currentDiffScrollOffset > 0) setDiffScrollOffset(currentDiffScrollOffset - 1)
            }
            true
        }

        "ArrowDown" -> {
            if (currentFocusLeft) {
                if (currentActiveIndex < commitsSize - 1) setActiveIndex(currentActiveIndex + 1)
            } else {
                if (currentDiffScrollOffset < maxScrollOffset) setDiffScrollOffset(currentDiffScrollOffset + 1)
            }
            true
        }

        "ArrowRight" -> {
            setFocusLeft(false)
            true
        }

        "ArrowLeft" -> {
            setFocusLeft(true)
            true
        }

        "w", "W" -> {
            if (currentDiffScrollOffset > 0) setDiffScrollOffset(currentDiffScrollOffset - 1)
            true
        }

        "s", "S" -> {
            if (currentDiffScrollOffset < maxScrollOffset) setDiffScrollOffset(currentDiffScrollOffset + 1)
            true
        }

        "PageUp" -> {
            setDiffScrollOffset((currentDiffScrollOffset - diffPaneHeight).coerceAtLeast(0))
            true
        }

        "PageDown" -> {
            setDiffScrollOffset(
                (currentDiffScrollOffset + diffPaneHeight).coerceAtLeast(0).coerceAtMost(maxScrollOffset)
            )
            true
        }

        "Enter" -> {
            setSelectedIndex(currentActiveIndex)
            setConfirmed(true)
            setShouldExit(true)
            true
        }

        "Escape", "Esc", "q", "Q" -> {
            setCancelled(true)
            setShouldExit(true)
            true
        }

        else -> false
    }
}