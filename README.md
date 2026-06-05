# Lifeline

[![official JetBrains project](https://jb.gg/badges/official-plastic.svg)](https://confluence.jetbrains.com/display/ALL/JetBrains+on+GitHub)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-blue.svg?style=flat&logo=kotlin)](https://kotlinlang.org)

**Lifeline** is a lightweight, background daemon-driven file history and revision-tracking tool written in **Kotlin/Native**. It monitors file changes (creations, edits, deletions) in your current workspace, automatically snapshotting state in a local Git repository, and provides an interactive terminal UI for revision history comparison.

---

## Key Features

- **Automated Directory Watcher:** Runs as a double-forked background daemon process, scanning the workspace for changes and snapshotting them automatically.
- **Git Backed Storage:** Uses `libgit2` under the hood to store snapshots efficiently.
- **Interactive Terminal UI:** Features a terminal-based selector built using JetBrains Mosaic (Jetpack Compose for console) and Mordant, supporting:
  - Side-by-side or unified diff comparisons of different history states.
  - Interactive selection and scrolling in history logs.
  - Keyboard navigation (Arrow keys, PageUp/PageDown, Enter, Esc).
- **Customizable Configuration:** Exclude specific directories (`.git`, `.gradle`, `build`) and format logs to your liking.

---

## Commands

```bash
lifeline <command> [options]
```

- **`start`**: Spawns the file history watcher daemon process in the background.
- **`status`**: Displays the daemon status, PID, and current log file path.
- **`log`**: Tail/print the background daemon log output.
- **`stop`**: Safely signals the daemon process to stop monitoring and shutdown.
- **`restart`**: Stops the running daemon and starts it fresh.
- **`commit [-m "message"]`**: Manually creates a history snapshot with an optional custom message.
- **`select`**: Launches the interactive Terminal UI to browse revisions and view diffs.
- **`delete [-f|--force]`**: Stops the daemon and purges all historical backups and cache.

---

## Configuration (`config.yaml`)

Customize the behavior of Lifeline by adding or editing a `config.yaml` file in your workspace:

```yaml
client_timeout_sec: 2
daemon_timeout_sec: 1
exclude_dir_names: [ .git, .gradle, .idea, .kotlin, build ]
left_panel_format: "{hash} - {message}"
side_by_side_diff: true
```

### Options:
- `left_panel_format`: Controls how history items appear in the Selector UI. Supports `{hash}`, `{message}`, and `{author}` placeholders.
- `side_by_side_diff`: Default view mode for diff inspection (can be toggled in the UI with `d` key).

---

## Getting Started

### Prerequisites
Make sure `libgit2` is installed on your system (e.g. via homebrew: `brew install libgit2`).

### 1. Build the Project
To compile the Kotlin/Native executable, run:
```bash
./gradlew assemble
```
This produces the native executable at `build/bin/macosArm64/debugExecutable/lifeline.kexe`.

### 2. Run Tests
Ensure everything compiles and works correctly by running:
```bash
./gradlew macosArm64Test
```

### 3. Start Monitoring
To start the daemon in your current folder:
```bash
./build/bin/macosArm64/debugExecutable/lifeline.kexe start
```
