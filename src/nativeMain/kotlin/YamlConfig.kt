@file:OptIn(ExperimentalForeignApi::class)

package interop

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString

@Serializable
internal data class YamlConfig(
    @SerialName("client_timeout_sec") val clientTimeoutSec: Int = 2,
    @SerialName("daemon_timeout_sec") val daemonTimeoutSec: Int = 1,
    @SerialName("exclude_dir_names") val excludeDirNames: List<String> = listOf(".git", ".gradle", ".idea", ".kotlin", "build"),
    @SerialName("left_panel_format") val leftPanelFormat: String = "{hash} - {message} ({author})",
    @SerialName("side_by_side_diff") val sideBySideDiff: Boolean = false
) {
    fun getExcludeDirs(repoPath: String): Set<String> {
        return excludeDirNames.toSet() + repoPath
    }
}

internal val config = run {
    val content = readTextFile("config.yaml")
    if (content == null) return@run YamlConfig()
    runCatching {
        Yaml.decodeFromString<YamlConfig>(content)
    }.getOrNull() ?: YamlConfig()
}

