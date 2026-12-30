package com.orion.emu.mods.tr

import android.content.Context
import com.orion.emu.mods.*
import java.io.File

class Tr2013Plugin : ModToolPlugin, ModToolListPlugin, ModToolOrderPlugin {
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
                ToolRow("verify", ToolRowType.BUTTON, "Verify installed mods", "Report installed mod count and enabled state"),
                ToolRow("restore", ToolRowType.BUTTON, "Restore vanilla game", "Remove all installed mods and rebuild original archives", confirm = "Remove all installed mods and restore the original game archives?"),
                ToolRow("pack", ToolRowType.PICK_FOLDER, "Pack folder as mod", "Choose a mod folder to export as an installable .zip"),
                ToolRow("conflicts", ToolRowType.BUTTON, "Check mod conflicts", "Find overlapping resources between enabled mods"),
            )),
            ToolSection("Extractor", listOf(
                ToolRow("extract_path", ToolRowType.TEXT_INPUT, "Game file path", "Original path, e.g. code\\bin\\pc\\tras.arg", key = "extract_path"),
                ToolRow("extract_file", ToolRowType.BUTTON, "Extract file", "Export the file at the path above to storage"),
                ToolRow("export_file_list", ToolRowType.BUTTON, "Export archive file list", "Export all known archive file paths as a text file"),
                ToolRow("convert_dds", ToolRowType.PICK_FILE, "Convert DDS texture to CDC", "Choose a .dds file to convert to TR2013 texture format"),
            )),
        ),
        lists = listOf(ToolList("load-order", "Load order", "No mods installed")),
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
                    throw ToolVariationRequired(e.names, e.descriptions)
                }
            }
            "reinstall" -> {
                TrModEngine.reinstallAll(context, gameFolder, progress)
                ToolActionResult("Mods reinstalled")
            }
            "verify" -> ToolActionResult(TrModEngine.verifyMods(context, gameFolder))
            "restore" -> {
                val count = TrModEngine.restoreVanilla(context, gameFolder, progress)
                ToolActionResult("Restored vanilla game ($count mod(s) removed)")
            }
            "extract_path" -> {
                context.getSharedPreferences("tr2013_plugin", Context.MODE_PRIVATE)
                    .edit().putString("extract_path", params.text ?: "").apply()
                ToolActionResult("Extraction path saved", refresh = false)
            }
            "extract_file" -> {
                val path = context.getSharedPreferences("tr2013_plugin", Context.MODE_PRIVATE).getString("extract_path", "") ?: ""
                if (path.isBlank()) throw java.io.IOException("Enter a game file path first")
                val bytes = TrModEngine.extractFile(context, gameFolder, path)
                val name = path.substringAfterLast('\\').substringAfterLast('/').ifBlank { "extracted.bin" }
                ToolActionResult("File extracted", exportFileName = name, exportBytes = bytes)
            }
            "convert_dds" -> {
                val file = params.path ?: error("No file selected")
                val bytes = CdcTexture.readFromDds(File(file).readBytes()).writeToCdc()
                ToolActionResult("Texture converted", exportFileName = File(file).nameWithoutExtension + ".pcd9", exportBytes = bytes)
            }
            "export_file_list" -> {
                val bytes = TrModEngine.exportFileList(context, gameFolder)
                ToolActionResult("Archive file list exported", exportFileName = "tr2013-archive-files.txt", exportBytes = bytes)
            }
            "conflicts" -> {
                val report = TrModEngine.checkConflicts(context, gameFolder)
                ToolActionResult(report.firstOrNull() ?: "Conflict check complete", logs = report)
            }
            "pack" -> {
                val folder = params.path ?: error("No folder selected")
                val bytes = TrModEngine.packFolder(folder)
                ToolActionResult("Mod package created", exportFileName = File(folder).name + ".zip", exportBytes = bytes)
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

    override fun listItems(context: Context, gameFolder: String, listId: String): List<ToolListItem> {
        if (listId != "load-order") return emptyList()
        ensure(context)
        return TrModEngine.listMods(context, gameFolder).sortedBy { it.version }.map {
            ToolListItem(it.archiveId.toString(), it.name, detail = if (it.enabled) "Enabled" else "Disabled", checked = it.enabled, reorder = true)
        }
    }

    override fun moveItem(context: Context, gameFolder: String, listId: String, itemId: String, delta: Int): Boolean {
        if (listId != "load-order") return false
        ensure(context)
        return TrModEngine.moveModOrder(context, gameFolder, itemId.toIntOrNull() ?: return false, delta)
    }
}
