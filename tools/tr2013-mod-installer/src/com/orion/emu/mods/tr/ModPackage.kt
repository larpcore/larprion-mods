package com.orion.emu.mods.tr

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.Locale

abstract class ModPackage : Closeable {
    abstract val name: String
    abstract val files: Collection<ArchiveFileKey>
    abstract fun openFile(key: ArchiveFileKey): ByteArray?
    abstract val resources: Collection<ResourceKey>
    abstract fun openResource(key: ResourceKey): ByteArray?
    val variations = ArrayList<ModVariation>()
    override fun close() {
        variations.forEach { it.close() }
    }
    override fun toString(): String = name
}

abstract class ModVariation(val name: String, val description: String?) : Closeable {
    abstract val files: Collection<ArchiveFileKey>
    abstract fun openFile(key: ArchiveFileKey): ByteArray?
    abstract val resources: Collection<ResourceKey>
    abstract fun openResource(key: ResourceKey): ByteArray?
    override fun close() {}
}

class ResourceKeyLookup(keys: Collection<ResourceKey>) {
    private data class Info(val subType: Int, val locales: ArrayList<Long>)
    private val lookup = HashMap<Pair<Int, Int>, Info>()

    init { keys.forEach { add(it) } }

    val allKeys: List<ResourceKey>
        get() {
            val out = ArrayList<ResourceKey>()
            for ((k, info) in lookup) for (l in info.locales) out.add(ResourceKey(k.first, info.subType, k.second, l))
            return out
        }

    val count: Int get() = lookup.values.sumOf { it.locales.size }

    fun contains(key: ResourceKey): Boolean {
        val info = lookup[key.type to key.id] ?: return false
        return info.locales.contains(key.locale)
    }

    fun getSubType(type: Int, id: Int): Int? = lookup[type to id]?.subType

    fun getLocales(type: Int, id: Int): List<Long>? = lookup[type to id]?.locales

    fun add(key: ResourceKey) {
        val info = lookup.getOrPut(key.type to key.id) { Info(key.subType, ArrayList()) }
        if (!info.locales.contains(key.locale)) info.locales.add(key.locale)
    }
}

class FolderModPackage(
    override val name: String,
    private val folderPath: String,
    private val checkForDuplicates: Boolean,
    private val archiveSet: ArchiveSet,
    private val resourceUsageCache: ResourceUsageCache,
) : ModPackage() {
    private val gameFileLocales = HashMap<Long, Long?>()
    private val fileMap = LinkedHashMap<ArchiveFileKey, String>()
    private val physicalMap = LinkedHashMap<ResourceKey, String>()
    private val virtualMap = LinkedHashMap<ResourceKey, ByteArray>()

    init {
        for (fileKey in archiveSet.files) {
            if (fileKey.locale != NO_LOCALE) {
                gameFileLocales[fileKey.nameHash] = if (!gameFileLocales.containsKey(fileKey.nameHash)) fileKey.locale else null
            }
        }
        scanFolder(folderPath, folderPath)
    }

    override val files: Collection<ArchiveFileKey> get() = fileMap.keys
    override val resources: Collection<ResourceKey> get() = physicalMap.keys + virtualMap.keys

    override fun openFile(key: ArchiveFileKey): ByteArray? = readModFile(fileMap, key)

    override fun openResource(key: ResourceKey): ByteArray? = readModResource(physicalMap, virtualMap, key)

    private fun scanFolder(baseFolderPath: String, folderPath: String) {
        addFilesAndResources(baseFolderPath, folderPath, fileMap, physicalMap, false)
        val dirs = File(folderPath).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return
        for (sub in dirs) {
            if (File(sub, VARIATION_DESCRIPTION_FILE).exists() || File(sub, VARIATION_IMAGE_FILE).exists()) {
                variations.add(FolderModVariation(sub.name, sub))
            } else {
                scanFolder(baseFolderPath, sub.absolutePath)
            }
        }
    }

    private fun addFilesAndResources(
        baseFolderPath: String,
        folderPath: String,
        filesOut: LinkedHashMap<ArchiveFileKey, String>,
        resourcesOut: LinkedHashMap<ResourceKey, String>,
        recursive: Boolean,
    ) {
        val base = File(baseFolderPath)
        val root = File(folderPath)
        val all: List<File> = if (recursive) {
            val out = ArrayList<File>()
            root.walkTopDown().forEach { if (it.isFile) out.add(it) }
            out.sortedBy { it.relativeTo(base).path }
        } else {
            (root.listFiles()?.filter { it.isFile }?.sortedBy { it.name }) ?: emptyList()
        }
        for (file in all) {
            val filePath = file.absolutePath
            val rel = file.relativeTo(base).path.replace('\\', '/')
            val key = tryGetResourceKey(baseFolderPath, filePath)
            if (key != null) {
                if (checkForDuplicates) {
                    val existing = resourcesOut[key]
                    if (existing != null) {
                        val e = File(existing).relativeTo(base).path
                        throw IOException("The mod contains a duplicate resource:\r\n$e\r\n$rel")
                    }
                }
                resourcesOut[key] = filePath
                continue
            }
            val extension = ResourceNaming.extensionOf(filePath).lowercase(Locale.ROOT)
            if (extension in setOf(".txt", ".png", ".drm", ".tmp")) continue

            var filePathToHash = rel
            var locale: Long? = Tr2013GameInfo.languageCodeToLocale(file.nameWithoutExtension)
            if (locale != null) {
                filePathToHash = if ('/' in filePathToHash) filePathToHash.substringBeforeLast('/') else ""
            }
            if (filePathToHash.endsWith(".ips32")) filePathToHash = filePathToHash.dropLast(6)
            val nameHash = CdcHash.calculate(filePathToHash, true)
            if (locale == null) locale = gameFileLocales[nameHash]
            filesOut[ArchiveFileKey(nameHash, locale ?: NO_LOCALE)] = filePath
        }
    }

    private fun tryGetResourceKey(baseFolderPath: String, filePath: String): ResourceKey? {
        ResourceNaming.tryGetResourceKey(filePath)?.let { return it }
        tryGetResourceKeyByOriginalFilePath(filePath)?.let { return it }
        return tryGetResourceKeyFromRefIndex(baseFolderPath, filePath)
    }

    private fun tryGetResourceKeyByOriginalFilePath(filePath: String): ResourceKey? {
        val (type, _) = ResourceNaming.getType(filePath)
        if (type == ResourceType.Unknown) return null
        val original = ResourceNaming.readOriginalFilePath(File(filePath).readBytes(), type) ?: return null
        val key = resourceUsageCache.tryGetResourceKeyByOriginalFilePath(original) ?: return null
        var locale = key.locale
        val parent = File(filePath).parentFile
        if (ResourceNaming.extensionOf(filePath) == ResourceNaming.extensionOf(parent?.path ?: "")) {
            val newLocale = Tr2013GameInfo.languageCodeToLocale(File(filePath).nameWithoutExtension)
            if (newLocale != null) locale = newLocale
        }
        return ResourceKey(key.type, key.subType, key.id, locale)
    }

    private val refIndexRegex = Regex("^(?:Section|Replace)\\s+(\\d+)$")

    private fun tryGetResourceKeyFromRefIndex(baseFolderPath: String, resourceFilePath: String): ResourceKey? {
        val name = File(resourceFilePath).nameWithoutExtension
        val m = refIndexRegex.matchEntire(name) ?: return null
        val base = File(baseFolderPath)
        var folder = File(resourceFilePath).parentFile
        var collectionFile: File? = null
        while (folder != null) {
            collectionFile = folder.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".drm") }
            if (collectionFile != null) break
            if (folder.absolutePath.trimEnd(File.separatorChar) == base.absolutePath.trimEnd(File.separatorChar)) break
            folder = folder.parentFile
        }
        if (collectionFile == null) return null
        val collection = runCatching { Tr2013ResourceCollection.open(0, 0, collectionFile.readBytes()) }.getOrNull() ?: return null
        val idx = m.groupValues[1].toIntOrNull()?.minus(1) ?: return null
        return collection.resources.getOrNull(idx)?.key()
    }

    private fun readModFile(filesMap: Map<ArchiveFileKey, String>, key: ArchiveFileKey): ByteArray? {
        val path = filesMap[key] ?: return null
        val lower = path.lowercase(Locale.ROOT)
        val data = File(path).readBytes()
        return when {
            lower.endsWith(".json") && File(path).parentFile?.name == "locals.bin" -> patchLocalsBin(data, key)
            lower.endsWith(".wem") -> patchWem(data, key)
            lower.endsWith(".ips32") -> patchIps32(data, key)
            else -> data
        }
    }

    private fun readModResource(resourcesMap: Map<ResourceKey, String>, virtual: Map<ResourceKey, ByteArray>, key: ResourceKey): ByteArray? {
        virtual[key]?.let { return it }
        val path = resourcesMap[key] ?: return null
        val ext = ResourceNaming.extensionOf(path).lowercase(Locale.ROOT)
        return when {
            key.type == ResourceType.Texture && ext == ".dds" -> convertTexture(File(path).readBytes(), key)
            key.type == ResourceType.SoundBank && ext == ".bnk" -> convertSoundBank(File(path).readBytes())
            else -> File(path).readBytes()
        }
    }

    private fun patchLocalsBin(jsonBytes: ByteArray, fileKey: ArchiveFileKey): ByteArray {
        val file = archiveSet.getFile(fileKey) ?: throw IOException("File $fileKey not found for locals.bin")
        val orig = archiveSet.openFile(file).use { it.readBytes() }
        val locals = Tr2013LocalsBin(orig)
        val json = try {
            JSONObject(String(jsonBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw IOException("Failed to parse JSON file for locals.bin: ${e.message}", e)
        }
        locals.applyJson(json)
        return locals.write()
    }

    private fun patchIps32(ipsBytes: ByteArray, fileKey: ArchiveFileKey): ByteArray {
        val file = archiveSet.getFile(fileKey) ?: throw IOException("File $fileKey not found for IPS32 patching")
        val data = archiveSet.openFile(file).use { it.readBytes() }
        Ips32Patch(ipsBytes).apply(data)
        return data
    }

    private fun patchWem(data: ByteArray, fileKey: ArchiveFileKey): ByteArray {
        if (data.isEmpty()) return data
        val origFile = archiveSet.getFile(fileKey) ?: return data
        val orig = archiveSet.openFile(origFile).use { it.readBytes() }
        return WwiseSound.patch(data, orig)
    }

    private fun convertTexture(dds: ByteArray, key: ResourceKey): ByteArray {
        val tex = CdcTexture.readFromDds(dds)
        val orig = resourceUsageCache.getResourceDescriptor(archiveSet, key)
        if (orig != null) {
            val origBytes = archiveSet.openResource(orig).use { it.readBytes() }
            val origFormat = CdcTexture.readFormatFromCdc(origBytes)
            if (CdcTexture.isSrgbFormat(origFormat)) {
                tex.format = CdcTexture.mapRegularFormatToSrgb(tex.format)
            }
        }
        return tex.writeToCdc()
    }

    private fun convertSoundBank(bnk: ByteArray): ByteArray {
        val out = ByteArray(8 + bnk.size)
        System.arraycopy(bnk, 0, out, 8, bnk.size)
        out.putI32(0, 0)
        out.putI32(4, bnk.size)
        val id = if (out.size >= 0x18) out.u32(0x14).toInt() else 0
        out.putI32(0, id)
        return out
    }

    inner class FolderModVariation(
        name: String,
        private val folder: File,
    ) : ModVariation(name, File(folder, VARIATION_DESCRIPTION_FILE).takeIf { it.isFile }?.readText()) {
        private val vFiles = LinkedHashMap<ArchiveFileKey, String>()
        private val vPhysical = LinkedHashMap<ResourceKey, String>()
        private val vVirtual = LinkedHashMap<ResourceKey, ByteArray>()

        init {
            addFilesAndResources(folder.absolutePath, folder.absolutePath, vFiles, vPhysical, true)
        }

        override val files: Collection<ArchiveFileKey> get() = vFiles.keys
        override val resources: Collection<ResourceKey> get() = vPhysical.keys + vVirtual.keys
        override fun openFile(key: ArchiveFileKey): ByteArray? = readModFile(vFiles, key)
        override fun openResource(key: ResourceKey): ByteArray? = readModResource(vPhysical, vVirtual, key)
    }

    companion object {
        const val VARIATION_DESCRIPTION_FILE = "variation.txt"
        const val VARIATION_IMAGE_FILE = "variation.png"
    }
}

class TigerModPackage : ModPackage {
    private val archivesBySubId: Map<Int, Archive>
    private val fileMap = LinkedHashMap<ArchiveFileKey, ArchiveFileDescriptor>()
    private val resourceMap = LinkedHashMap<ResourceKey, ResourceDescriptor>()
    override val name: String

    constructor(nfoFilePath: String?, archiveFilePaths: List<String>) {
        val meta = if (nfoFilePath != null) ArchiveMetaData.load(nfoFilePath) else null
        val archives = archiveFilePaths.map { Archive.open(it, meta, false) }
        archivesBySubId = archives.associateBy { it.subId }
        name = archives.firstOrNull()?.modName ?: ""
        index()
    }

    constructor(archives: List<Archive>) {
        archivesBySubId = archives.associateBy { it.subId }
        name = archives.firstOrNull()?.modName ?: ""
        index()
    }

    private fun index() {
        for (archive in archivesBySubId.values) {
            for (file in archive.fileList) {
                if (file.archiveId != archive.id) continue
                val filePath = CdcHash.lookup(file.nameHash)
                if (filePath == null || !filePath.endsWith(".drm")) {
                    fileMap[file.key()] = file
                    continue
                }
                val collection = archive.getResourceCollection(file) ?: continue
                for (res in collection.resources) {
                    if (res.archiveId == archive.id && (res.locale and Tr2013GameInfo.LOCALE_PLATFORM_MASK) == Tr2013GameInfo.LOCALE_PLATFORM_MASK) {
                        resourceMap[res.key()] = res
                    }
                }
            }
        }
    }

    override val files: Collection<ArchiveFileKey> get() = fileMap.keys
    override val resources: Collection<ResourceKey> get() = resourceMap.keys

    override fun openFile(key: ArchiveFileKey): ByteArray? {
        val file = fileMap[key] ?: return null
        return archivesBySubId[file.archiveSubId]?.readFileBytes(file)
    }

    override fun openResource(key: ResourceKey): ByteArray? {
        val res = resourceMap[key] ?: return null
        return archivesBySubId[res.archiveSubId]?.readResourceBytes(res)
    }

    override fun close() {
        super.close()
        archivesBySubId.values.forEach { it.closeStreams() }
    }
}

class MultiTigerModPackage(
    override val name: String,
    packages: List<TigerModPackage>,
) : ModPackage() {
    private val packages = packages.toList()
    private val fileMap = LinkedHashMap<ArchiveFileKey, TigerModPackage>()
    private val resourceMap = LinkedHashMap<ResourceKey, TigerModPackage>()

    init {
        for (p in packages) {
            for (k in p.files) fileMap[k] = p
            for (k in p.resources) resourceMap[k] = p
        }
    }

    override val files: Collection<ArchiveFileKey> get() = fileMap.keys
    override val resources: Collection<ResourceKey> get() = resourceMap.keys
    override fun openFile(key: ArchiveFileKey): ByteArray? = fileMap[key]?.openFile(key)
    override fun openResource(key: ResourceKey): ByteArray? = resourceMap[key]?.openResource(key)
    override fun close() {
        super.close()
        packages.forEach { it.close() }
    }
}
