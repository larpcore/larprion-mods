package com.orion.emu.mods.tr

import android.content.Context
import com.orion.emu.mods.*
import java.io.File

class Tr2013Plugin : ModToolPlugin {
    private fun ensure(context: Context) {
        TrModEngine.ensureHashFile(File(context.filesDir, "modtools/tr2013-mod-installer/TR2013_PC_Release.list"))
    }

    override fun describe(): ToolDescriptor = ToolDescriptor(
        title = "TR2013 Mod Manager",
        game = GameMatcher("Tomb Raider 2013 GOTY", listOf("TombRaider.exe", "gamelaunchhelper.exe")),
        sections = listOf(
            ToolSection("Mod installer", listOf(
                ToolRow("install", ToolRowType.PICK_ARCHIVE, "Install mod archive", "Choose a .zip or .7z mod package"),
                ToolRow("reinstall", ToolRowType.BUTTON, "Reinstall all mods", "Rebuild mod archives after a game update"),
                ToolRow("info", ToolRowType.INFO, "Native Android installer", "Modifies TR2013 files directly — no Wine container needed", value = "No container"),
            ))
        ),
    )

    override fun executeAction(
        context: Context, gameFolder: String, actionId: String, params: ToolActionParams, progress: ((Float) -> Unit)?,
    ): ToolActionResult? {
        ensure(context)
        return when (actionId) {
            "install" -> {
                val path = params.path ?: error("No archive selected")
                try {
                    TrModEngine.installArchive(context, gameFolder, path, params.variation, progress)
                    ToolActionResult("Mod installed")
                } catch (e: ModVariationRequiredException) {
                    throw ToolVariationRequired(e.names)
                }
            }
            "reinstall" -> {
                TrModEngine.reinstallAll(context, gameFolder, progress)
                ToolActionResult("Mods reinstalled")
            }
            else -> null
        }
    }

    override fun listMods(context: Context, gameFolder: String): List<ToolModInfo> {
        ensure(context)
        return TrModEngine.listMods(context, gameFolder).map { ToolModInfo(it.archiveId, it.name, it.enabled, it.version) }
    }

    override fun setEnabled(context: Context, gameFolder: String, archiveId: Int, enabled: Boolean, progress: ((Float) -> Unit)?) {
        ensure(context)
        TrModEngine.setEnabled(context, gameFolder, archiveId, enabled, progress)
    }

    override fun uninstall(context: Context, gameFolder: String, archiveId: Int, progress: ((Float) -> Unit)?) {
        ensure(context)
        TrModEngine.uninstall(context, gameFolder, archiveId, progress)
    }
}
