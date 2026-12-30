package com.orion.emu.mods.tr

import android.content.Context
import java.io.File
import java.io.IOException

data class TrModInfo(val archiveId: Int, val name: String, val enabled: Boolean, val version: Int)

/** Public entry point for the native TR2013 mod installer port. */
object TrModEngine {
    private val lock = Any()

    fun ensureHashFile(file: java.io.File) {
        if (!file.isFile) throw IOException("Tool package is missing TR2013_PC_Release.list")
        CdcHash.load { file.inputStream() }
    }

    private fun ensureHash(context: Context) {
        ensureHashFile(java.io.File(context.filesDir, "modtools/tr2013-mod-installer/TR2013_PC_Release.list"))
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

    fun restoreVanilla(context: Context, folder: String, progress: ((Float) -> Unit)? = null): Int =
        withInstaller(context, folder, progress) { installer -> installer.uninstallAll(progress) }

    fun verifyMods(context: Context, folder: String): String {
        val list = listMods(context, folder)
        val enabled = list.count { it.enabled }
        return if (list.isEmpty()) "No mods installed — game files are vanilla"
        else "${list.size} mod(s) installed, $enabled enabled, ${list.size - enabled} disabled"
    }

    fun packFolder(folderPath: String): ByteArray {
        val base = File(folderPath)
        if (!base.isDirectory) throw IOException("Folder not found: $folderPath")
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            val files = ArrayList<File>()
            base.walkTopDown().forEach { if (it.isFile) files.add(it) }
            for (f in files.sortedBy { it.relativeTo(base).path }) {
                val rel = f.relativeTo(base).path.replace('\\', '/')
                zip.putNextEntry(java.util.zip.ZipEntry(rel))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    fun checkConflicts(context: Context, folder: String): List<String> =
        withInstaller(context, folder, null) { it.checkConflicts() }

    fun moveModOrder(context: Context, folder: String, archiveId: Int, delta: Int): Boolean =
        withInstaller(context, folder, null) { it.moveModOrder(archiveId, delta) }

    fun extractFile(context: Context, folder: String, name: String): ByteArray {
        ensureHash(context)
        val hash = CdcHash.calculate(name.replace('/', '\\'), true)
        val archiveSet = ArchiveSet(folder, true, true)
        try {
            val file = archiveSet.getFile(hash, NO_LOCALE)
                ?: archiveSet.files.firstOrNull { it.nameHash == hash }
                ?: throw IOException("File not found in archives: $name")
            return archiveSet.openFile(file).use { it.readBytes() }
        } finally { archiveSet.dispose() }
    }

    fun exportFileList(context: Context, folder: String): ByteArray {
        ensureHash(context)
        val archiveSet = ArchiveSet(folder, true, true)
        try {
            val lines = archiveSet.files.mapNotNull { CdcHash.lookup(it.nameHash) }.distinct().sorted()
            return lines.joinToString("\n").toByteArray()
        } finally { archiveSet.dispose() }
    }
}
