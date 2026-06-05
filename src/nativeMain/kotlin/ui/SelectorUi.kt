@file:OptIn(ExperimentalForeignApi::class)

package ui

import androidx.compose.runtime.*
import com.github.ajalt.mordant.rendering.BorderType
import com.github.ajalt.mordant.rendering.TextColors.*
import com.github.ajalt.mordant.rendering.TextStyles.bold
import com.github.ajalt.mordant.table.Borders
import com.github.ajalt.mordant.table.table
import com.github.ajalt.mordant.widgets.Panel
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
import com.github.ajalt.mordant.widgets.Text as MordantText

class SelectorUi(
    private val commits: List<CommitInfo>,
    private val paths: ProjectPaths
) {
    private val terminal = com.github.ajalt.mordant.terminal.Terminal()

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
                var sideBySide by remember { mutableStateOf(config.sideBySideDiff) }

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
                                SystemUtils.runCommandAndCaptureOutput("git -C \"${paths.repoPath}\" show ${activeCommit.hash}")
                            }
                            currentDiffText = diff
                        }
                    } else {
                        currentDiffText = ""
                    }
                }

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

                val leftWidth = (maxContentLength + 5).coerceIn(22, (cols / 3).coerceAtLeast(22))
                val rightWidth = cols - leftWidth

                val layoutTable = if (useSideBySide) {
                    val contentHeight = (usableHeight - 2).coerceAtLeast(3)
                    val leftPanel = createHistoryPanel(
                        commits = commits,
                        activeIndex = activeIndex,
                        contentHeight = contentHeight,
                        leftWidth = leftWidth,
                        focusLeft = focusLeft,
                        useSideBySide = true,
                        cols = cols
                    )

                    val maxScroll = calculateMaxScrollOffset(currentDiffText, contentHeight, sideBySide)
                    if (diffScrollOffset > maxScroll) {
                        diffScrollOffset = maxScroll
                    }

                    if (sideBySide) {
                        val (middlePanel, rightPanel) = createSideBySideDiffPanels(
                            diffText = currentDiffText,
                            diffScrollOffset = diffScrollOffset,
                            contentHeight = contentHeight,
                            totalWidth = rightWidth,
                            focusLeft = focusLeft
                        )
                        table {
                            cellBorders = Borders.NONE
                            body {
                                row(leftPanel, middlePanel, rightPanel)
                            }
                        }
                    } else {
                        val rightPanel = createUnifiedDiffPanel(
                            diffText = currentDiffText,
                            diffScrollOffset = diffScrollOffset,
                            contentHeight = contentHeight,
                            width = rightWidth,
                            focusLeft = focusLeft
                        )
                        table {
                            cellBorders = Borders.NONE
                            body {
                                row(leftPanel, rightPanel)
                            }
                        }
                    }
                } else {
                    // Stacked layout (useSideBySide = false)
                    val listHeight = 6
                    val diffPaneHeight = (usableHeight - listHeight).coerceAtLeast(5)

                    val listContentHeight = listHeight - 2
                    val diffContentHeight = diffPaneHeight - 2

                    val leftPanel = createHistoryPanel(
                        commits = commits,
                        activeIndex = activeIndex,
                        contentHeight = listContentHeight,
                        leftWidth = leftWidth,
                        focusLeft = focusLeft,
                        useSideBySide = false,
                        cols = cols
                    )

                    val maxScroll = calculateMaxScrollOffset(currentDiffText, diffContentHeight, sideBySide)
                    if (diffScrollOffset > maxScroll) {
                        diffScrollOffset = maxScroll
                    }

                    val diffPanel = if (sideBySide) {
                        val (middlePanel, rightPanel) = createSideBySideDiffPanels(
                            diffText = currentDiffText,
                            diffScrollOffset = diffScrollOffset,
                            contentHeight = diffContentHeight,
                            totalWidth = cols,
                            focusLeft = focusLeft
                        )
                        table {
                            cellBorders = Borders.NONE
                            body {
                                row(middlePanel, rightPanel)
                            }
                        }
                    } else {
                        createUnifiedDiffPanel(
                            diffText = currentDiffText,
                            diffScrollOffset = diffScrollOffset,
                            contentHeight = diffContentHeight,
                            width = cols,
                            focusLeft = focusLeft
                        )
                    }

                    table {
                        cellBorders = Borders.NONE
                        body {
                            row(leftPanel)
                            row(diffPanel)
                        }
                    }
                }

                val contentHeightForScroll = if (useSideBySide) {
                    (usableHeight - 2).coerceAtLeast(3)
                } else {
                    ((usableHeight - 6).coerceAtLeast(5) - 2)
                }
                val maxScrollOffset = calculateMaxScrollOffset(currentDiffText, contentHeightForScroll, sideBySide)

                Column(
                    modifier = Modifier.onKeyEvent { event ->
                        handleKeyEvent(
                            key = event.key,
                            commitsSize = commits.size,
                            maxScrollOffset = maxScrollOffset,
                            diffPaneHeight = contentHeightForScroll,
                            currentActiveIndex = activeIndex,
                            currentDiffScrollOffset = diffScrollOffset,
                            currentFocusLeft = focusLeft,
                            currentSideBySide = sideBySide,
                            setActiveIndex = { activeIndex = it },
                            setDiffScrollOffset = { diffScrollOffset = it },
                            setFocusLeft = { focusLeft = it },
                            setSideBySide = { sideBySide = it },
                            setSelectedIndex = { selectedIndex = it },
                            setConfirmed = { confirmed = it },
                            setShouldExit = { shouldExit = it },
                            setCancelled = { cancelled = it }
                        )
                    }
                ) {
                    val focusInfo =
                        if (focusLeft) "${(cyan + bold)("[Commits]")} | Diff" else "Commits | ${(cyan + bold)("[Diff]")}"
                    val sideBySideInfo = if (sideBySide) "Side-by-Side" else "Unified"
                    val headerText = bold("Browse ($focusInfo) | D: $sideBySideInfo | UP/DOWN: move | ENTER: select | ESC: exit")
                    Text(SystemUtils.truncateAnsiString(headerText, (cols - 2).coerceAtLeast(10)))

                    val rendered = terminal.render(layoutTable)
                    Text(rendered)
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

    private fun formatLeftLine(
        commit: CommitInfo,
        isSelected: Boolean,
        focusLeft: Boolean,
        targetPadding: Int
    ): String {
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

        val maxContentLen = targetPadding - 3
        val truncatedContent = if (content.length > maxContentLen) {
            content.take(maxContentLen - 3) + "..."
        } else {
            content
        }
        val ansiLine = "$highlightPrefix${hashStyle(truncatedContent)}"
        return SystemUtils.padAnsiString(ansiLine, targetPadding)
    }

    private fun createHistoryPanel(
        commits: List<CommitInfo>,
        activeIndex: Int,
        contentHeight: Int,
        leftWidth: Int,
        focusLeft: Boolean,
        useSideBySide: Boolean,
        cols: Int
    ): Panel {
        val listStart = (activeIndex - contentHeight / 2)
            .coerceAtLeast(0)
            .coerceAtMost((commits.size - contentHeight).coerceAtLeast(0))

        val visibleCommitsIndices = listStart until (listStart + contentHeight).coerceAtMost(commits.size)
        val targetPadding = if (useSideBySide) leftWidth - 2 else cols - 2

        val visibleCommits = visibleCommitsIndices.map { index ->
            val isSelected = index == activeIndex
            val commit = commits[index]
            formatLeftLine(commit, isSelected, focusLeft, targetPadding)
        }
        val paddedCommits = visibleCommits + List((contentHeight - visibleCommits.size).coerceAtLeast(0)) {
            " ".repeat(targetPadding)
        }

        val leftTitle = if (focusLeft) (cyan + bold)("History Revisions") else bold("History Revisions")
        return Panel(
            content = MordantText(paddedCommits.joinToString("\n")),
            title = MordantText(leftTitle),
            borderType = BorderType.ROUNDED
        )
    }

    private fun calculateMaxScrollOffset(
        diffText: String,
        contentHeight: Int,
        sideBySide: Boolean
    ): Int {
        return if (sideBySide) {
            val (beforeLines, _) = splitUnifiedDiff(diffText)
            (beforeLines.size - contentHeight).coerceAtLeast(0)
        } else {
            (diffText.lines().size - contentHeight).coerceAtLeast(0)
        }
    }

    private fun createSideBySideDiffPanels(
        diffText: String,
        diffScrollOffset: Int,
        contentHeight: Int,
        totalWidth: Int,
        focusLeft: Boolean
    ): Pair<Panel, Panel> {
        val (beforeLines, afterLines) = splitUnifiedDiff(diffText)
        val middleWidth = totalWidth / 2
        val exactRightWidth = totalWidth - middleWidth

        val visibleBefore = beforeLines.drop(diffScrollOffset).take(contentHeight).map {
            formatDiffLine(it, middleWidth - 2)
        }
        val visibleAfter = afterLines.drop(diffScrollOffset).take(contentHeight).map {
            formatDiffLine(it, exactRightWidth - 2)
        }

        val paddedBefore = visibleBefore + List((contentHeight - visibleBefore.size).coerceAtLeast(0)) {
            formatDiffLine(DiffLine("", "", DiffLineType.BLANK), middleWidth - 2)
        }
        val paddedAfter = visibleAfter + List((contentHeight - visibleAfter.size).coerceAtLeast(0)) {
            formatDiffLine(DiffLine("", "", DiffLineType.BLANK), exactRightWidth - 2)
        }

        val beforeTitle = if (!focusLeft) (cyan + bold)("Before (Repository)") else red("Before (Repository)")
        val afterTitle = if (!focusLeft) (cyan + bold)("After (Local Changes)") else green("After (Local Changes)")

        val middlePanel = Panel(
            content = MordantText(paddedBefore.joinToString("\n")),
            title = MordantText(beforeTitle),
            borderType = BorderType.ROUNDED
        )
        val rightPanel = Panel(
            content = MordantText(paddedAfter.joinToString("\n")),
            title = MordantText(afterTitle),
            borderType = BorderType.ROUNDED
        )
        return Pair(middlePanel, rightPanel)
    }

    private fun createUnifiedDiffPanel(
        diffText: String,
        diffScrollOffset: Int,
        contentHeight: Int,
        width: Int,
        focusLeft: Boolean
    ): Panel {
        val visibleDiff = diffText.lines().drop(diffScrollOffset).take(contentHeight).map {
            formatUnifiedLine(it, width - 2)
        }
        val paddedDiff = visibleDiff + List((contentHeight - visibleDiff.size).coerceAtLeast(0)) {
            " ".repeat(width - 2)
        }

        val unifiedTitle = if (!focusLeft) (cyan + bold)("Diff (Unified)") else cyan("Diff (Unified)")
        return Panel(
            content = MordantText(paddedDiff.joinToString("\n")),
            title = MordantText(unifiedTitle),
            borderType = BorderType.ROUNDED
        )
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
    currentSideBySide: Boolean,
    setActiveIndex: (Int) -> Unit,
    setDiffScrollOffset: (Int) -> Unit,
    setFocusLeft: (Boolean) -> Unit,
    setSideBySide: (Boolean) -> Unit,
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

        "d", "D" -> {
            setSideBySide(!currentSideBySide)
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

class DiffLine(
    val lineNum: String,
    val content: String,
    val type: DiffLineType
)

enum class DiffLineType {
    HEADER,
    COMMIT_INFO,
    HUNK_HEADER,
    UNCHANGED,
    ADDED,
    REMOVED,
    BLANK
}

fun splitUnifiedDiff(diffText: String): Pair<List<DiffLine>, List<DiffLine>> {
    val lines = diffText.lines()
    val before = mutableListOf<DiffLine>()
    val after = mutableListOf<DiffLine>()

    val hasHunks = lines.any { it.startsWith("@@") }
    if (!hasHunks) {
        val list = lines.map { DiffLine("", it, DiffLineType.COMMIT_INFO) }
        return Pair(list, list)
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.startsWith("diff --git") || line.startsWith("---") || line.startsWith("+++") || line.startsWith("index")) {
            val type = if (line.startsWith("---")) DiffLineType.REMOVED else if (line.startsWith("+++")) DiffLineType.ADDED else DiffLineType.HEADER
            val dl = DiffLine("", line, type)
            before.add(dl)
            after.add(dl)
            i++
        } else if (line.startsWith("@@")) {
            val dl = DiffLine("", line, DiffLineType.HUNK_HEADER)
            before.add(dl)
            after.add(dl)

            val parts = line.split(" ")
            var oldLineNum = 1
            var newLineNum = 1
            if (parts.size >= 3) {
                val oldPart = parts[1].removePrefix("-").split(",")
                val newPart = parts[2].removePrefix("+").split(",")
                oldLineNum = oldPart[0].toIntOrNull() ?: 1
                newLineNum = newPart[0].toIntOrNull() ?: 1
            }

            i++
            val hunkLines = mutableListOf<String>()
            while (i < lines.size && !lines[i].startsWith("diff --git") && !lines[i].startsWith("@@")) {
                hunkLines.add(lines[i])
                i++
            }

            val (hunkBefore, hunkAfter) = splitHunkSideBySide(hunkLines, oldLineNum, newLineNum)
            before.addAll(hunkBefore)
            after.addAll(hunkAfter)
        } else {
            val type = if (line.startsWith("commit ")) DiffLineType.COMMIT_INFO else DiffLineType.HEADER
            val dl = DiffLine("", line, type)
            before.add(dl)
            after.add(dl)
            i++
        }
    }
    return Pair(before, after)
}

private fun splitHunkSideBySide(
    hunkLines: List<String>,
    startOld: Int,
    startNew: Int
): Pair<List<DiffLine>, List<DiffLine>> {
    val beforeResult = mutableListOf<DiffLine>()
    val afterResult = mutableListOf<DiffLine>()
    var oldLine = startOld
    var newLine = startNew

    var j = 0
    while (j < hunkLines.size) {
        val currentLine = hunkLines[j]
        if (currentLine.startsWith("-")) {
            val removed = mutableListOf<String>()
            while (j < hunkLines.size && hunkLines[j].startsWith("-")) {
                removed.add(hunkLines[j].substring(1))
                j++
            }
            val added = mutableListOf<String>()
            while (j < hunkLines.size && hunkLines[j].startsWith("+")) {
                added.add(hunkLines[j].substring(1))
                j++
            }

            val maxLen = maxOf(removed.size, added.size)
            for (k in 0 until maxLen) {
                val hasRemoved = k < removed.size
                val hasAdded = k < added.size

                val leftContent = if (hasRemoved) removed[k] else ""
                val rightContent = if (hasAdded) added[k] else ""

                val leftLineNumStr = if (hasRemoved) oldLine.toString() else ""
                val rightLineNumStr = if (hasAdded) newLine.toString() else ""

                if (hasRemoved) oldLine++
                if (hasAdded) newLine++

                beforeResult.add(DiffLine(leftLineNumStr, leftContent, if (hasRemoved) DiffLineType.REMOVED else DiffLineType.BLANK))
                afterResult.add(DiffLine(rightLineNumStr, rightContent, if (hasAdded) DiffLineType.ADDED else DiffLineType.BLANK))
            }
        } else if (currentLine.startsWith("+")) {
            val added = mutableListOf<String>()
            while (j < hunkLines.size && hunkLines[j].startsWith("+")) {
                added.add(hunkLines[j].substring(1))
                j++
            }
            for (k in 0 until added.size) {
                val rightContent = added[k]
                val rightLineNumStr = newLine.toString()
                newLine++

                beforeResult.add(DiffLine("", "", DiffLineType.BLANK))
                afterResult.add(DiffLine(rightLineNumStr, rightContent, DiffLineType.ADDED))
            }
        } else if (currentLine.startsWith(" ")) {
            val content = currentLine.substring(1)
            val leftLineNumStr = oldLine.toString()
            val rightLineNumStr = newLine.toString()
            oldLine++
            newLine++
            j++

            beforeResult.add(DiffLine(leftLineNumStr, content, DiffLineType.UNCHANGED))
            afterResult.add(DiffLine(rightLineNumStr, content, DiffLineType.UNCHANGED))
        } else {
            j++
        }
    }
    return Pair(beforeResult, afterResult)
}

fun formatDiffLine(dl: DiffLine, width: Int): String {
    val lineNumWidth = 4
    val sep = " │ "
    val contentWidth = (width - lineNumWidth - sep.length).coerceAtLeast(2)

    val cleanContent = dl.content.replace("\t", "    ").replace("\r", "")
    val truncated = if (cleanContent.length > contentWidth) {
        cleanContent.take(contentWidth - 1) + "…"
    } else {
        cleanContent.padEnd(contentWidth)
    }

    return when (dl.type) {
        DiffLineType.HEADER -> {
            val raw = dl.content.replace("\t", "    ").replace("\r", "")
            val trunc = if (raw.length > width) raw.take(width - 1) + "…" else raw.padEnd(width)
            bold(trunc)
        }
        DiffLineType.COMMIT_INFO -> {
            val raw = dl.content.replace("\t", "    ").replace("\r", "")
            val trunc = if (raw.length > width) raw.take(width - 1) + "…" else raw.padEnd(width)
            if (trunc.startsWith("commit ")) yellow(trunc) else trunc
        }
        DiffLineType.HUNK_HEADER -> {
            val raw = dl.content.replace("\t", "    ").replace("\r", "")
            val trunc = if (raw.length > width) raw.take(width - 1) + "…" else raw.padEnd(width)
            cyan(trunc)
        }
        DiffLineType.REMOVED -> {
            val paddedLineNum = dl.lineNum.padStart(lineNumWidth)
            gray(paddedLineNum) + gray(sep) + red(truncated)
        }
        DiffLineType.ADDED -> {
            val paddedLineNum = dl.lineNum.padStart(lineNumWidth)
            gray(paddedLineNum) + gray(sep) + green(truncated)
        }
        DiffLineType.UNCHANGED -> {
            val paddedLineNum = dl.lineNum.padStart(lineNumWidth)
            gray(paddedLineNum) + gray(sep) + truncated
        }
        DiffLineType.BLANK -> {
            gray("".padStart(lineNumWidth)) + gray(sep) + "".padEnd(contentWidth)
        }
    }
}

fun formatUnifiedLine(line: String, width: Int): String {
    val cleanLine = line.replace("\t", "    ").replace("\r", "")
    val truncated = if (cleanLine.length > width) {
        cleanLine.take(width - 1) + "…"
    } else {
        cleanLine.padEnd(width)
    }
    return when {
        truncated.startsWith("+") && !truncated.startsWith("+++") -> green(truncated)
        truncated.startsWith("-") && !truncated.startsWith("---") -> red(truncated)
        truncated.startsWith("---") -> red(truncated)
        truncated.startsWith("+++") -> green(truncated)
        truncated.startsWith("@@") -> cyan(truncated)
        truncated.startsWith("commit ") -> yellow(truncated)
        else -> truncated
    }
}