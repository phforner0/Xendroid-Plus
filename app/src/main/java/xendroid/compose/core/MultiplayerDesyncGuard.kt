package xendroid.compose.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xendroid.compose.data.Game
import xendroid.compose.patches.AssetPatchAssets
import xendroid.compose.patches.PatchFile
import xendroid.compose.patches.PatchPaths
import xendroid.compose.patches.PatchStore
import xendroid.compose.patches.PluginManager
import xendroid.compose.settings.ConfigStore
import java.io.File

/**
 * Analyzes a [Game] before multiplayer launch to flag common desync or anti-cheat triggers:
 * - Enabled 60 FPS / framerate / unlock / cheat / speed / fov patches
 * - Enabled XEX plugins when `General|allow_plugins` is true
 * - Title ID / Media ID and installed Title Update (TU) state
 */
object MultiplayerDesyncGuard {

    data class DesyncReport(
        val titleId: String,
        val mediaId: String?,
        val flaggedPatches: List<String>,
        val activePluginCount: Int,
        val allowPlugins: Boolean,
        val installedTuVersions: List<String>,
        val applyTitleUpdate: Boolean,
        val allowIncompatibleTu: Boolean,
    ) {
        val hasPatchWarning: Boolean get() = flaggedPatches.isNotEmpty()
        val hasPluginWarning: Boolean get() = allowPlugins && activePluginCount > 0
        val hasWarnings: Boolean get() = hasPatchWarning || hasPluginWarning
        val isReady: Boolean get() = !hasWarnings
    }

    private val NAME_DESYNC_PATTERNS = listOf(
        Regex("""\b\d+\s*fps\b"""),
        Regex("""\bfps\b"""),
        Regex("""\bframe\s*rate\b"""),
        Regex("""\bframerate\b"""),
        Regex("""\bunlock(?:ed|s)?\s+(?:fps|frame\s*rate|framerate|all)\b"""),
        Regex("""\bcheat(?:s|ing)?\b"""),
        Regex("""\bgod\s*mode\b"""),
        Regex("""\binfinite\b"""),
        Regex("""\binvincib(?:le|ility)\b"""),
        Regex("""\bspeed\s*hack\b"""),
        Regex("""\b(?:game|simulation|movement)\s+speed\b"""),
        Regex("""\btimescale\b"""),
        Regex("""\bno\s*clip\b"""),
        Regex("""\btrainer\b"""),
        Regex("""\bfov\b"""),
        Regex("""\bfield\s+of\s+view\b"""),
    )

    private val DESC_DESYNC_PATTERNS = listOf(
        Regex("""\b\d+\s*fps\b"""),
        Regex("""\bunlock(?:s|ed)?\s+(?:the\s+)?(?:fps|frame\s*rate|framerate)\b"""),
        Regex("""\bcheat(?:s|ing)?\b"""),
        Regex("""\bgod\s*mode\b"""),
        Regex("""\bspeed\s*hack\b"""),
        Regex("""\binfinite\s+(?:ammo|health|hp|lives|money|stamina|boost|nitro|magicka|energy|shield|grenades|items|resources)\b"""),
        Regex("""\binvincib(?:le|ility)\b"""),
        Regex("""\bno\s*clip\b"""),
        Regex("""\bfov\b"""),
        Regex("""\bfield\s+of\s+view\b"""),
    )

    internal fun isDesyncPronePatchName(name: String, desc: String? = null): Boolean {
        val lowerName = name.lowercase()
        if (NAME_DESYNC_PATTERNS.any { it.containsMatchIn(lowerName) }) return true
        val lowerDesc = desc?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        return DESC_DESYNC_PATTERNS.any { it.containsMatchIn(lowerDesc) }
    }

    /** Pure evaluation suitable for JVM unit tests without Android Context. */
    fun evaluate(
        titleId: String,
        mediaId: String?,
        patchFiles: List<PatchFile>,
        activePluginCount: Int,
        allowPlugins: Boolean,
        installedTuVersions: List<String>,
        applyTitleUpdate: Boolean,
        allowIncompatibleTu: Boolean,
        applyPatches: Boolean = true,
    ): DesyncReport {
        val flagged = if (!applyPatches) {
            emptyList()
        } else {
            patchFiles.flatMap { file ->
                file.entries
                    .filter { it.isEnabled && isDesyncPronePatchName(it.name, it.desc) }
                    .map { it.name }
            }.distinct()
        }
        return DesyncReport(
            titleId = titleId.uppercase(),
            mediaId = mediaId?.uppercase()?.takeIf { it.isNotBlank() },
            flaggedPatches = flagged,
            activePluginCount = activePluginCount,
            allowPlugins = allowPlugins,
            installedTuVersions = installedTuVersions,
            applyTitleUpdate = applyTitleUpdate,
            allowIncompatibleTu = allowIncompatibleTu,
        )
    }

    suspend fun inspect(context: Context, game: Game): DesyncReport? = withContext(Dispatchers.IO) {
        val titleId = SystemLink.normalizeTitleId(game.titleId) ?: return@withContext null
        val appContext = context.applicationContext
        // ConfigStore reads through the native parser, not loaded yet on delay-load devices.
        runCatching { EmulatorRuntime.ensureLoaded() }

        val patchFiles = runCatching {
            PatchStore(AssetPatchAssets(appContext), PatchPaths.patchesDir()).readPatchesForTitle(titleId)
        }.getOrDefault(emptyList())

        var allowPlugins = false
        var applyPatches = true
        var applyTu = true
        var allowIncompatibleTu = true
        runCatching {
            val store = ConfigStore(appContext)
            val handle = store.openLiveSnapshot()
            try {
                allowPlugins = handle.getBool("General", "allow_plugins", false)
                applyPatches = handle.getBool("General", "apply_patches", true)
                applyTu = handle.getBool("Kernel", "apply_title_update", true)
                allowIncompatibleTu = handle.getBool("Kernel", "allow_incompatible_title_update", true)
            } finally {
                handle.closeDiscard()
            }
            val gameHandle = store.openGameConfig(titleId)
            try {
                gameHandle.getString("General", "apply_patches")?.trim()?.lowercase()?.let { raw ->
                    when (raw) {
                        "true", "1" -> applyPatches = true
                        "false", "0" -> applyPatches = false
                    }
                }
            } finally {
                gameHandle.closeDiscard()
            }
        }

        val activePlugins = runCatching {
            PluginManager.load(titleId = titleId).entries.count { it.isEnabled }
        }.getOrDefault(0)

        val tuVersions = runCatching {
            EmulatorRuntime.ensureLoaded()
            val root = ContentPaths.contentRoot().absolutePath
            val items = EmulatorRuntime.emulator?.list_content(root, titleId, ContentPaths.TU_CONTENT_TYPE).orEmpty()
            val tuDir = ContentPaths.contentDir(titleId, ContentPaths.TU_CONTENT_TYPE)
            items.mapNotNull { item ->
                ContentVersion.ofInstalled(File(tuDir, item.pkgDir))
                    ?: item.displayName?.takeIf { it.isNotBlank() }
                    ?: item.pkgDir
            }
        }.getOrDefault(emptyList())

        evaluate(
            titleId = titleId,
            mediaId = game.mediaId,
            patchFiles = patchFiles,
            activePluginCount = activePlugins,
            allowPlugins = allowPlugins,
            installedTuVersions = tuVersions,
            applyTitleUpdate = applyTu,
            allowIncompatibleTu = allowIncompatibleTu,
            applyPatches = applyPatches,
        )
    }
}
