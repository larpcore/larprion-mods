package com.orion.emu.mods

import android.content.Context

data class ToolModInfo(val archiveId: Int, val name: String, val enabled: Boolean, val version: Int)
data class ToolInstallResult(val archiveId: Int, val name: String)
class ToolVariationRequired(val names: List<String>) : Exception("Choose a variation")

interface ModToolPlugin {
    fun title(): String
    fun listMods(context: Context, gameFolder: String): List<ToolModInfo>
    fun variationsForArchive(context: Context, gameFolder: String, archivePath: String): List<String>
    fun installArchive(context: Context, gameFolder: String, archivePath: String, variation: String?, progress: ((Float) -> Unit)?): ToolInstallResult?
    fun setEnabled(context: Context, gameFolder: String, archiveId: Int, enabled: Boolean, progress: ((Float) -> Unit)?)
    fun uninstall(context: Context, gameFolder: String, archiveId: Int, progress: ((Float) -> Unit)?)
    fun reinstallAll(context: Context, gameFolder: String, progress: ((Float) -> Unit)?)
}
