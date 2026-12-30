package com.orion.emu.mods

import android.content.Context

const val MOD_TOOL_API = 2

data class ToolModInfo(val archiveId: Int, val name: String, val enabled: Boolean, val version: Int)
data class ToolInstallResult(val archiveId: Int, val name: String)
class ToolVariationRequired(val names: List<String>) : Exception("Choose a variation")

data class GameMatcher(val title: String, val executables: List<String>)

enum class ToolRowType {
    BUTTON, PICK_ARCHIVE, PICK_FOLDER, INFO,
    TOGGLE, TEXT_INPUT, NUMBER_INPUT, DROPDOWN,
}

data class ToolRow(
    val id: String,
    val type: ToolRowType,
    val label: String,
    val detail: String? = null,
    val value: String? = null,
    val options: List<String> = emptyList(),
    val key: String? = null,
)

data class ToolSection(val title: String, val rows: List<ToolRow>)

data class ToolDescriptor(
    val title: String,
    val game: GameMatcher,
    val sections: List<ToolSection>,
)

data class ToolActionParams(
    val path: String? = null,
    val variation: String? = null,
    val text: String? = null,
    val flag: Boolean? = null,
    val number: Int? = null,
    val key: String? = null,
)

data class ToolActionResult(
    val message: String? = null,
    val refresh: Boolean = true,
)

interface ModToolPlugin {
    fun describe(): ToolDescriptor

    fun executeAction(
        context: Context,
        gameFolder: String,
        actionId: String,
        params: ToolActionParams,
        progress: ((Float) -> Unit)?,
    ): ToolActionResult?

    fun listMods(context: Context, gameFolder: String): List<ToolModInfo>
    fun setEnabled(context: Context, gameFolder: String, archiveId: Int, enabled: Boolean, progress: ((Float) -> Unit)?)
    fun uninstall(context: Context, gameFolder: String, archiveId: Int, progress: ((Float) -> Unit)?)
}
