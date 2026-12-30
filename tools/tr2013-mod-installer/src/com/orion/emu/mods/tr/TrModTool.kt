package com.orion.emu.mods.tr

import android.content.Context
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

object TrModTool {
    const val ID = "tr2013-mod-installer"
    const val LIST_NAME = "TR2013_PC_Release.list"

    fun dir(context: Context): File = File(context.filesDir, "modtools/$ID")
    fun listFile(context: Context): File = File(dir(context), LIST_NAME)

    fun isInstalled(context: Context): Boolean = listFile(context).let { it.isFile && it.length() > 0 }

    fun remove(context: Context) { dir(context).deleteRecursively() }

    fun installFromCatalog(context: Context, tool: CatalogTool, progress: (Long, Long) -> Unit = { _, _ -> }): Unit {
        val archive = ModCatalog.download(context, tool, progress)
        val ok = extractInto(context, archive)
        archive.delete()
        if (!ok) throw IOException("Tool package did not contain $LIST_NAME")
    }

    fun importArchive(context: Context, archive: File): Unit {
        val ok = extractInto(context, archive)
        archive.delete()
        if (!ok) throw IOException("Tool package did not contain $LIST_NAME")
    }

    private fun extractInto(context: Context, archive: File): Boolean {
        val temp = File(context.cacheDir, "trtool-${System.nanoTime()}").apply { mkdirs() }
        try {
            val lower = archive.name.lowercase()
            if (lower.endsWith(".zip")) {
                ZipFile(archive).use { zip ->
                    zip.entries().asSequence().filter { !it.isDirectory }.forEach { e ->
                        val t = safeTarget(temp, e.name)
                        t.parentFile?.mkdirs()
                        zip.getInputStream(e).use { input -> t.outputStream().use { input.copyTo(it) } }
                    }
                }
            } else if (lower.endsWith(".7z")) {
                SevenZFile(archive).use { sz ->
                    while (true) {
                        val e = sz.nextEntry ?: break
                        if (e.isDirectory) continue
                        val t = safeTarget(temp, e.name)
                        t.parentFile?.mkdirs()
                        t.outputStream().use { out ->
                            val buf = ByteArray(65536)
                            var remaining = e.size
                            while (remaining > 0) {
                                val n = sz.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                                if (n < 0) throw IOException("Unexpected end of 7z archive")
                                out.write(buf, 0, n)
                                remaining -= n
                            }
                        }
                    }
                }
            } else throw IOException("Tool packages must be .zip or .7z")

            val found = temp.walkTopDown().firstOrNull { it.isFile && it.name == LIST_NAME } ?: return false
            val target = dir(context)
            target.deleteRecursively()
            target.mkdirs()
            found.copyTo(File(target, LIST_NAME), overwrite = true)
            return true
        } finally {
            temp.deleteRecursively()
        }
    }

    private fun safeTarget(root: File, name: String): File {
        val clean = name.replace('\\', '/').trim('/')
        require(clean.isNotEmpty() && !clean.contains("..")) { "Unsafe archive path" }
        val target = File(root, clean)
        val rootPath = root.canonicalFile.path + File.separator
        require(target.canonicalFile.path.startsWith(rootPath)) { "Archive path escapes target" }
        return target
    }
}
