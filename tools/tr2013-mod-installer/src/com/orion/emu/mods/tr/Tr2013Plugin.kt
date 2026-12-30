package com.orion.emu.mods.tr

import android.content.Context
import com.orion.emu.mods.ModToolPlugin
import com.orion.emu.mods.ToolInstallResult
import com.orion.emu.mods.ToolModInfo
import com.orion.emu.mods.ToolVariationRequired
import java.io.File

class Tr2013Plugin : ModToolPlugin {
    override fun title(): String = "TR2013 Mod Manager"

    private fun ensure(context: Context) {
        TrModEngine.ensureHashFile(File(context.filesDir, "modtools/tr2013-mod-installer/TR2013_PC_Release.list"))
    }

    override fun listMods(context: Context, gameFolder: String): List<ToolModInfo> {
        ensure(context)
        return TrModEngine.listMods(context, gameFolder).map { ToolModInfo(it.archiveId, it.name, it.enabled, it.version) }
    }

    override fun variationsForArchive(context: Context, gameFolder: String, archivePath: String): List<String> {
        ensure(context)
        return TrModEngine.variationsForArchive(context, gameFolder, archivePath)
    }

    override fun installArchive(
        context: Context, gameFolder: String, archivePath: String, variation: String?, progress: ((Float) -> Unit)?,
    ): ToolInstallResult? {
        ensure(context)
        return try {
            TrModEngine.installArchive(context, gameFolder, archivePath, variation, progress)
                ?.let { ToolInstallResult(it.archiveId, it.name) }
        } catch (e: ModVariationRequiredException) {
            throw ToolVariationRequired(e.names)
        }
    }

    override fun setEnabled(context: Context, gameFolder: String, archiveId: Int, enabled: Boolean, progress: ((Float) -> Unit)?) {
        ensure(context)
        TrModEngine.setEnabled(context, gameFolder, archiveId, enabled, progress)
    }

    override fun uninstall(context: Context, gameFolder: String, archiveId: Int, progress: ((Float) -> Unit)?) {
        ensure(context)
        TrModEngine.uninstall(context, gameFolder, archiveId, progress)
    }

    override fun reinstallAll(context: Context, gameFolder: String, progress: ((Float) -> Unit)?) {
        ensure(context)
        TrModEngine.reinstallAll(context, gameFolder, progress)
    }
}
