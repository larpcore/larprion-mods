package com.orion.emu.mods.tr

import android.content.Context
import java.io.File
import java.io.IOException

data class TrModInfo(val archiveId: Int, val name: String, val enabled: Boolean, val version: Int)

/** Public entry point for the native TR2013 mod installer port. */
object TrModEngine {
    private val lock = Any()

    private fun ensureHash(context: Context) {
        if (!TrModTool.isInstalled(context)) throw IOException("Download or import the TR2013 Mod Installer tool first")
        CdcHash.load { TrModTool.listFile(context).inputStream() }
    }

    private fun <T> withInstaller(
        context: Context,
        folder: String,
        progress: ((Float) -> Unit)?,
        block: (ModInstaller) -> T,
    ): T = synchronized(lock) {
        ensureHash(context)
        val dir = File(folder)
        if (!dir.isDirectory) throw IOException("Game folder not found: $folder")
        val archiveSet = ArchiveSet(folder, true, true)
        try {
            val cache = ResourceUsageCache()
            if (!cache.load(folder)) {
                val gameSet = ArchiveSet(folder, true, false)
                try {
                    cache.addArchiveSet(gameSet, progress)
                } finally {
                    gameSet.dispose()
                }
                cache.save(folder)
            }
            val installer = ModInstaller(archiveSet, cache)
            if (archiveSet.duplicateList.any { it.modName != null }) {
                installer.reinstallAll(progress)
            }
            return block(installer)
        } finally {
            archiveSet.dispose()
        }
    }

    fun listMods(context: Context, folder: String): List<TrModInfo> = synchronized(lock) {
        ensureHash(context)
        val archiveSet = ArchiveSet(folder, true, true)
        try {
            archiveSet.allArchives
                .filter { it.modName != null && it.subId == 0 }
                .sortedBy { it.metaData?.version ?: 0 }
                .map {
                    val m = it.metaData
                    TrModInfo(it.id, it.modName ?: "", m?.enabled == true, m?.version ?: 0)
                }
        } finally {
            archiveSet.dispose()
        }
    }

    fun variationsForArchive(context: Context, folder: String, archivePath: String): List<String> =
        withInstaller(context, folder, null) { it.listVariationsForZip(archivePath) }

    fun installArchive(
        context: Context,
        folder: String,
        archivePath: String,
        variation: String? = null,
        progress: ((Float) -> Unit)? = null,
    ): InstalledMod? = withInstaller(context, folder, progress) { installer ->
        installer.installFromZip(archivePath, variation, progress)?.also {
            installer.updateFlatModArchive(progress)
        }
    }

    fun installFolder(
        context: Context,
        folder: String,
        modFolder: String,
        variation: String? = null,
        progress: ((Float) -> Unit)? = null,
    ): InstalledMod? = withInstaller(context, folder, progress) { installer ->
        installer.installFromFolder(modFolder, variation, progress)?.also {
            installer.updateFlatModArchive(progress)
        }
    }

    fun setEnabled(context: Context, folder: String, archiveId: Int, enabled: Boolean, progress: ((Float) -> Unit)? = null) =
        withInstaller(context, folder, progress) { installer ->
            if (enabled) installer.enable(archiveId, progress) else installer.disable(archiveId, progress)
            installer.updateFlatModArchive(progress)
        }

    fun uninstall(context: Context, folder: String, archiveId: Int, progress: ((Float) -> Unit)? = null) =
        withInstaller(context, folder, progress) { installer ->
            installer.uninstall(archiveId, progress)
        }

    fun reinstallAll(context: Context, folder: String, progress: ((Float) -> Unit)? = null) =
        withInstaller(context, folder, progress) { installer ->
            installer.reinstallAll(progress)
            installer.updateFlatModArchive(progress)
        }
}
