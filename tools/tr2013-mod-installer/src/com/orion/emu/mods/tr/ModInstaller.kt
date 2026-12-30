package com.orion.emu.mods.tr

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.TreeMap
import java.util.zip.ZipFile

@Suppress("unused")
class ModVariationRequiredException(val names: List<String>, val descriptions: List<String> = emptyList()) : Exception("Select a variation: ${names.joinToString()}")

data class InstalledMod(val archiveId: Int, val name: String, var enabled: Boolean)

class ModArchiveExtractor(private val archiveFile: File) {
    fun extract(targetDir: File, progress: ((Float) -> Unit)? = null) {
        targetDir.mkdirs()
        val name = archiveFile.name.lowercase(Locale.ROOT)
        if (name.endsWith(".zip")) extractZip(targetDir, progress)
        else if (name.endsWith(".7z")) extract7z(targetDir, progress)
        else throw IOException("Only .zip and .7z files are supported for direct mod installation")
    }

    private fun safeTarget(root: File, entryName: String): File {
        val normalized = entryName.replace('\\', '/').trimStart('/')
        if (normalized.isEmpty()) throw IOException("Invalid archive entry")
        val target = File(root, normalized)
        val rootPath = root.canonicalFile.path + File.separator
        if (!target.canonicalFile.path.startsWith(rootPath)) throw IOException("Archive entry escapes target folder: $entryName")
        return target
    }

    private fun extractZip(targetDir: File, progress: ((Float) -> Unit)?) {
        ZipFile(archiveFile).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
            var i = 0
            for (entry in entries) {
                val target = safeTarget(targetDir, entry.name)
                target.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input -> target.outputStream().use { input.copyTo(it) } }
                i++
                progress?.invoke(i.toFloat() / maxOf(entries.size, 1))
            }
        }
    }

    private fun extract7z(targetDir: File, progress: ((Float) -> Unit)?) {
        SevenZFile(archiveFile).use { sz ->
            val entries = sz.entries.filter { !it.isDirectory }
            var i = 0
            while (true) {
                val entry = sz.nextEntry ?: break
                if (entry.isDirectory) continue
                val target = safeTarget(targetDir, entry.name)
                target.parentFile?.mkdirs()
                target.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    var remaining = entry.size
                    while (remaining > 0) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val n = sz.read(buf, 0, toRead)
                        if (n < 0) throw IOException("Unexpected end of 7z archive")
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
                i++
                progress?.invoke(i.toFloat() / maxOf(entries.size, 1))
            }
        }
    }
}

class ModInstaller(
    private val archiveSet: ArchiveSet,
    private val gameResourceUsageCache: ResourceUsageCache,
) {
    private data class ResourceCollectionItem(val collection: Tr2013ResourceCollection, val resourceIndex: Int)

    fun installFromZip(filePath: String, variationName: String? = null, progress: ((Float) -> Unit)? = null): InstalledMod? {
        val modName = File(filePath).nameWithoutExtension.replace(Regex("(-\\d+)+$"), "")
        if (isInstalled(modName)) return null
        val temp = File.createTempFile("trmod", "")
        temp.delete()
        temp.mkdirs()
        try {
            ModArchiveExtractor(File(filePath)).extract(temp, progress)
            FolderModPackage(modName, temp.absolutePath, false, archiveSet, gameResourceUsageCache).use { pkg ->
                return installWithVariation(pkg, variationName, false, progress)
            }
        } finally {
            temp.deleteRecursively()
        }
    }

    fun installFromFolder(folderPath: String, variationName: String? = null, progress: ((Float) -> Unit)? = null): InstalledMod? {
        val folder = File(folderPath)
        val modName = folder.name
        val existing = archiveSet.allArchives.firstOrNull {
            val n = it.modName
            n != null && n.replace(Regex(" \\(.+\\)$"), "") == modName
        }
        if (existing != null) {
            archiveSet.delete(existing.id, gameResourceUsageCache, progress)
        }
        FolderModPackage(modName, folderPath, true, archiveSet, gameResourceUsageCache).use { pkg ->
            return installWithVariation(pkg, variationName, false, progress)
        }
    }

    fun listVariationsForZip(filePath: String): List<String> {
        val temp = File.createTempFile("trmod", "")
        temp.delete(); temp.mkdirs()
        try {
            ModArchiveExtractor(File(filePath)).extract(temp)
            FolderModPackage(File(filePath).nameWithoutExtension, temp.absolutePath, false, archiveSet, gameResourceUsageCache).use { pkg ->
                return pkg.variations.map { it.name }
            }
        } finally { temp.deleteRecursively() }
    }

    fun enable(archiveId: Int, progress: ((Float) -> Unit)? = null) {
        archiveSet.enable(archiveId, gameResourceUsageCache, progress)
    }

    fun disable(archiveId: Int, progress: ((Float) -> Unit)? = null) {
        archiveSet.disable(archiveId, gameResourceUsageCache, progress)
    }

    fun uninstall(archiveId: Int, progress: ((Float) -> Unit)? = null) {
        archiveSet.disable(archiveId, gameResourceUsageCache, progress)
        archiveSet.delete(archiveId, gameResourceUsageCache, progress)
        updateFlatArchiveIfNeeded(progress)
    }

    fun reinstallAll(progress: ((Float) -> Unit)? = null) {
        data class OriginalModInfo(val modName: String, val enabled: Boolean, val nfoFilePath: String, val archiveFilePaths: MutableList<String>)
        val originalMods = ArrayList<OriginalModInfo>()
        val grouped = (archiveSet.allArchives + archiveSet.duplicateList)
            .filter { it.modName != null }
            .groupBy { it.id }
            .entries
            .sortedByDescending { (_, list) -> list.first().metaData?.version ?: 0 }
        for ((archiveId, list) in grouped) {
            archiveSet.closeStreams()
            val meta = list.first().metaData ?: continue
            val info = OriginalModInfo(list.first().modName ?: "", meta.enabled, meta.filePath + ".orig", ArrayList())
            archiveSet.disable(archiveId, gameResourceUsageCache, progress)
            File(info.nfoFilePath).delete()
            File(meta.filePath).renameTo(File(info.nfoFilePath))
            for (archive in list) {
                val orig = archive.baseFilePath + ".orig"
                File(orig).delete()
                File(archive.baseFilePath).renameTo(File(orig))
                info.archiveFilePaths.add(orig)
            }
            archiveSet.delete(archiveId, gameResourceUsageCache, progress)
            originalMods.add(0, info)
        }
        for (orig in originalMods) {
            TigerModPackage(orig.nfoFilePath, orig.archiveFilePaths).use { pkg ->
                val installed = install(pkg, null, false, progress) ?: return@use
                if (!orig.enabled) archiveSet.disable(installed.archiveId, gameResourceUsageCache, progress)
            }
            File(orig.nfoFilePath).delete()
            orig.archiveFilePaths.forEach { File(it).delete() }
        }
    }

    fun updateFlatModArchive(progress: ((Float) -> Unit)? = null) {
        val ident = archiveSet.activeFlattenedIdentity ?: return
        val origGameArchive = archiveSet.getArchive(ident.id, 0)
            ?: throw IOException("Archive with ID ${ident.id} not found")
        val packages = ArrayList<TigerModPackage>()
        packages.add(TigerModPackage(listOf(origGameArchive)))
        val grouped = archiveSet.allArchives
            .filter { it.modName != null && it.metaData?.enabled == true }
            .groupBy { it.id }
            .entries
            .sortedBy { (_, list) -> list.first().metaData?.version ?: 0 }
        for ((_, list) in grouped) {
            packages.add(TigerModPackage(list))
        }
        MultiTigerModPackage(ident.fileName.replace(".000.tiger", ""), packages).use { pkg ->
            install(pkg, null, true, progress)
        }
    }

    private fun updateFlatArchiveIfNeeded(progress: ((Float) -> Unit)?) {
        if (archiveSet.activeFlattenedIdentity != null) updateFlatModArchive(progress)
    }

    private fun isInstalled(modName: String): Boolean =
        archiveSet.allArchives.any { it.modName == modName }

    private fun installWithVariation(pkg: ModPackage, variationName: String?, flattened: Boolean, progress: ((Float) -> Unit)?): InstalledMod? {
        var variation: ModVariation? = null
        if (pkg.variations.isNotEmpty()) {
            if (variationName == null) throw ModVariationRequiredException(pkg.variations.map { it.name }, pkg.variations.map { it.description ?: "" })
            variation = pkg.variations.firstOrNull { it.name == variationName }
                ?: throw IOException("Variation \"$variationName\" not found")
        }
        return install(pkg, variation, flattened, progress)
    }

    private fun install(pkg: ModPackage, variation: ModVariation?, flattened: Boolean, progress: ((Float) -> Unit)?): InstalledMod? {
        val modName = if (variation != null) "${pkg.name} (${variation.name})" else pkg.name
        var tempArchiveSet: ArchiveSet? = null
        var createdArchives: Map<Long, Archive>? = null
        try {
            archiveSet.closeStreams()
            val fullCache = if (!flattened) getFullResourceUsageCache() else gameResourceUsageCache
            val localArchiveSet = if (!flattened) archiveSet else ArchiveSet(archiveSet.folderPath, true, false)
            if (flattened) tempArchiveSet = localArchiveSet

            val resourceKeys = ResourceKeyLookup(pkg.resources)
            if (variation != null) {
                for (key in variation.resources) {
                    if (resourceKeys.contains(key)) {
                        val ext = ResourceNaming.getExtension(key.type, key.subType)
                        throw IOException("The resource ${key.id}$ext exists in both the base mod and the selected variation.")
                    }
                    resourceKeys.add(key)
                }
            }

            val modResourceUsages = LinkedHashMap<ResourceKey, ArrayList<ResourceCollectionItemReference>>()
            for (key in resourceKeys.allKeys) {
                val usages = if (key.locale == NO_LOCALE) {
                    fullCache.getResourceUsages(localArchiveSet, key.type, key.id)
                } else {
                    fullCache.getResourceUsages(localArchiveSet, key)
                }
                if (usages.isNotEmpty()) modResourceUsages[key] = ArrayList(usages)
            }

            val modResourceCollections = LinkedHashMap<ArchiveFileKey, Tr2013ResourceCollection>()
            for (usageList in modResourceUsages.values) {
                for (u in usageList) {
                    val k = u.collectionReference.key()
                    if (!modResourceCollections.containsKey(k)) {
                        val c = localArchiveSet.getResourceCollection(u.collectionReference)
                            ?: throw IOException("Resource collection not found")
                        modResourceCollections[k] = c
                    }
                }
            }

            val modResourceCollectionItems = LinkedHashMap<ResourceKey, ArrayList<ResourceCollectionItem>>()
            for ((key, usageList) in modResourceUsages) {
                val items = ArrayList<ResourceCollectionItem>()
                for (u in usageList) {
                    val col = modResourceCollections[u.collectionReference.key()] ?: continue
                    items.add(ResourceCollectionItem(col, u.resourceIndex))
                }
                modResourceCollectionItems[key] = items
            }

            val resourcesToAdd = getResourcesToAdd(pkg, variation, resourceKeys, fullCache)
            addResourcesToCollections(modResourceCollections, modResourceCollectionItems, resourcesToAdd, fullCache)

            val fileKeys = ArrayList<ArchiveFileKey>()
            fileKeys.addAll(modResourceCollections.keys)
            fileKeys.addAll(pkg.files)
            if (variation != null) fileKeys.addAll(variation.files)
            val fileCountsByLocale = HashMap<Long, Int>()
            for (k in fileKeys) fileCountsByLocale[k.locale] = (fileCountsByLocale[k.locale] ?: 0) + 1
            if (!fileCountsByLocale.containsKey(NO_LOCALE)) fileCountsByLocale[NO_LOCALE] = 0

            val archives: Map<Long, Archive> = if (!flattened) {
                localArchiveSet.createModArchives(modName, fileCountsByLocale)
            } else {
                mapOf(NO_LOCALE to localArchiveSet.createFlattenedModArchive(fileCountsByLocale.values.sum()))
            }
            createdArchives = archives

            addResourcesToArchive(archives[NO_LOCALE]!!, pkg, variation, modResourceCollectionItems, progress)
            addFilesToArchives(archives, pkg, variation, modResourceCollections.values)

            val distinct = archives.values.distinct()
            for (archive in distinct) {
                archive.closeStreams()
                if (!flattened) localArchiveSet.addArchive(archive, gameResourceUsageCache, progress)
            }
            return InstalledMod(distinct.first().id, modName, true)
        } catch (e: Exception) {
            createdArchives?.values?.distinct()?.forEach { archive ->
                runCatching { archive.closeStreams() }
                runCatching { archive.metaData?.let { File(it.filePath).delete() } }
                runCatching { File(archive.baseFilePath).delete() }
            }
            throw e
        } finally {
            if (tempArchiveSet != null) {
                tempArchiveSet.closeStreams()
                tempArchiveSet.dispose()
            } else {
                archiveSet.closeStreams()
            }
        }
    }

    private fun getFullResourceUsageCache(): ResourceUsageCache {
        val full = ResourceUsageCache(gameResourceUsageCache)
        val modSet = ArchiveSet(archiveSet.folderPath, false, true)
        try {
            full.addArchiveSet(modSet)
        } finally {
            modSet.dispose()
        }
        return full
    }

    private fun getResourcesToAdd(
        pkg: ModPackage,
        variation: ModVariation?,
        modResourceKeys: ResourceKeyLookup,
        fullCache: ResourceUsageCache,
    ): MutableMap<ArchiveFileKey, LinkedHashSet<ResourceKey>> {
        val resourcesToAdd = LinkedHashMap<ArchiveFileKey, LinkedHashSet<ResourceKey>>()
        for (modKey in modResourceKeys.allKeys) {
            val externalKeys = LinkedHashSet<ResourceKey>()
            collectExternalResourceKeys(pkg, variation, modResourceKeys, modKey, externalKeys, fullCache)
            if (externalKeys.isEmpty()) continue
            for (usage in fullCache.getResourceUsages(archiveSet, modKey)) {
                resourcesToAdd.getOrPut(usage.collectionReference.key()) { LinkedHashSet() }.addAll(externalKeys)
            }
        }
        return resourcesToAdd
    }

    private fun collectExternalResourceKeys(
        pkg: ModPackage,
        variation: ModVariation?,
        modResourceKeys: ResourceKeyLookup,
        resourceKey: ResourceKey,
        allExternal: MutableSet<ResourceKey>,
        fullCache: ResourceUsageCache,
    ) {
        if (!mightHaveRefDefinitions(resourceKey)) return
        val resource = fullCache.getResourceDescriptor(archiveSet, resourceKey)
        if (resource != null && resource.refDefinitionsSize == 0) return

        val stream: ByteArray = when {
            modResourceKeys.contains(resourceKey) -> variation?.openResource(resourceKey) ?: pkg.openResource(resourceKey)
            resource != null -> runCatching { archiveSet.openResource(resource).use { it.readBytes() } }.getOrNull()
            else -> null
        } ?: return

        val reader = ResourceReader(stream, resource)
        val keys = ArrayList<ResourceKey>()
        for (ref in reader.externalRefs()) {
            val ext = ref.externalResource ?: continue
            for (localeKey in localeSpecificKeys(ext, modResourceKeys, fullCache)) {
                keys.add(withAddedSubType(localeKey, modResourceKeys))
            }
        }
        for (ext in keys) {
            if (resourceKey.subType == ResourceSubType.Model && ext.type == ResourceType.Model) continue
            if (allExternal.add(ext)) {
                collectExternalResourceKeys(pkg, variation, modResourceKeys, ext, allExternal, fullCache)
            }
        }
    }

    private fun localeSpecificKeys(key: ResourceKey, modResourceKeys: ResourceKeyLookup, cache: ResourceUsageCache): List<ResourceKey> {
        if (key.locale != NO_LOCALE) return listOf(key)
        val cacheLocales = cache.getResourceLocales(key.type, key.id) ?: emptySet()
        val modLocales = modResourceKeys.getLocales(key.type, key.id) ?: emptyList()
        if (cacheLocales.isEmpty() && modLocales.isEmpty()) return listOf(key)
        val union = LinkedHashSet<Long>()
        union.addAll(cacheLocales); union.addAll(modLocales)
        return union.map { key.copy(locale = it) }
    }

    private fun withAddedSubType(key: ResourceKey, modResourceKeys: ResourceKeyLookup): ResourceKey = when (key.type) {
        ResourceType.Texture -> key.copy(subType = ResourceSubType.Texture)
        ResourceType.Model -> {
            val sub = modResourceKeys.getSubType(key.type, key.id)
            if (sub != null) key.copy(subType = sub) else key
        }
        else -> key
    }

    private fun addResourcesToCollections(
        modCollections: LinkedHashMap<ArchiveFileKey, Tr2013ResourceCollection>,
        items: LinkedHashMap<ResourceKey, ArrayList<ResourceCollectionItem>>,
        resourcesToAdd: Map<ArchiveFileKey, Set<ResourceKey>>,
        cache: ResourceUsageCache,
    ) {
        for ((collectionKey, resources) in resourcesToAdd) {
            val modCollection = modCollections[collectionKey] ?: continue
            for (resourceKey in resources) {
                if (modCollection.contains(resourceKey)) continue
                var idx = -1
                val existing = cache.getResourceUsages(archiveSet, resourceKey).firstOrNull()
                if (existing != null) {
                    val source = archiveSet.getResourceCollection(existing.collectionReference)
                    if (source != null) idx = modCollection.add(source, existing.resourceIndex)
                }
                items.getOrPut(resourceKey) { ArrayList() }.add(ResourceCollectionItem(modCollection, idx))
            }
        }
    }

    private fun addResourcesToArchive(
        archive: Archive,
        pkg: ModPackage,
        variation: ModVariation?,
        items: LinkedHashMap<ResourceKey, ArrayList<ResourceCollectionItem>>,
        progress: ((Float) -> Unit)?,
    ) {
        var resourceIdx = 0
        var decompressionOffset = 0L
        for ((key, collectionItems) in items) {
            resourceIdx++
            progress?.invoke(resourceIdx.toFloat() / maxOf(items.size, 1))
            val bytes = variation?.openResource(key) ?: pkg.openResource(key) ?: continue
            var refDefs: Int? = null
            if (mightHaveRefDefinitions(key)) {
                val first = collectionItems.first()
                val existingResource = if (first.resourceIndex >= 0) first.collection.resources.getOrNull(first.resourceIndex) else null
                if (existingResource == null || (existingResource.refDefinitionsSize ?: 0) > 0) {
                    refDefs = ResourceReader(bytes, null).refDefinitionsSize
                }
            }
            val blob = archive.addResource(bytes)
            val newDesc = ResourceDescriptor(
                key.type, key.subType, key.id, key.locale,
                blob.archiveId, blob.archiveSubId, blob.archivePart, blob.offset, blob.length,
                decompressionOffset, refDefs, bytes.size.toLong() - (refDefs ?: 0).toLong()
            )
            for (item in collectionItems) {
                if (item.resourceIndex < 0) item.collection.add(newDesc) else item.collection.set(item.resourceIndex, newDesc)
            }
            decompressionOffset += bytes.size
            decompressionOffset = (decompressionOffset + 0xF) and -16L
        }
    }

    private fun addFilesToArchives(
        archives: Map<Long, Archive>,
        pkg: ModPackage,
        variation: ModVariation?,
        collections: Collection<Tr2013ResourceCollection>,
    ) {
        val files = TreeMap<ArchiveFileKey, Any>()
        for (k in pkg.files) files[k] = pkg
        if (variation != null) for (k in variation.files) files[k] = variation
        for (c in collections) files[ArchiveFileKey(c.nameHash, c.locale)] = c

        for ((fileKey, value) in files) {
            when (value) {
                is Tr2013ResourceCollection -> {
                    val data = value.write()
                    val archive = archives[value.locale] ?: archives[NO_LOCALE] ?: continue
                    archive.addFile(fileKey, data)
                }
                is ModPackage -> {
                    val data = pkg.openFile(fileKey) ?: continue
                    (archives[fileKey.locale] ?: archives[NO_LOCALE])?.addFile(fileKey, data)
                }
                is ModVariation -> {
                    val data = variation?.openFile(fileKey) ?: continue
                    (archives[fileKey.locale] ?: archives[NO_LOCALE])?.addFile(fileKey, data)
                }
            }
        }
    }

    fun checkConflicts(): List<String> {
        val mods = archiveSet.allArchives.filter { it.modName != null && it.subId == 0 }
        val resourcesByMod = LinkedHashMap<String, Set<ResourceKey>>()
        for (archive in mods) {
            val keys = LinkedHashSet<ResourceKey>()
            for (file in archive.fileList) {
                val c = archive.getResourceCollection(file) ?: continue
                for (r in c.resources) if (r.archiveId == archive.id) keys.add(r.key())
            }
            resourcesByMod[archive.modName ?: "?"] = keys
        }
        val result = ArrayList<String>()
        val names = resourcesByMod.keys.toList()
        for (i in names.indices) for (j in i + 1 until names.size) {
            val a = resourcesByMod[names[i]] ?: continue
            val b = resourcesByMod[names[j]] ?: continue
            val overlap = a.intersect(b)
            if (overlap.isNotEmpty()) result.add("${names[i]} conflicts with ${names[j]}: ${overlap.size} resource(s)")
        }
        if (result.isEmpty()) result.add("No conflicts found between installed mods")
        return result
    }

    fun moveModOrder(archiveId: Int, delta: Int): Boolean {
        val mods = archiveSet.allArchives.filter { it.modName != null && it.subId == 0 }
            .sortedBy { it.metaData?.version ?: 0 }.toMutableList()
        val idx = mods.indexOfFirst { it.id == archiveId }
        val otherIdx = idx + delta
        if (idx < 0 || otherIdx !in mods.indices) return false
        val a = mods[idx].metaData ?: return false
        val b = mods[otherIdx].metaData ?: return false
        val v = a.version
        a.version = b.version
        b.version = v
        a.save(); b.save()
        updateFlatModArchive(null)
        return true
    }

    fun uninstallAll(progress: ((Float) -> Unit)? = null): Int {
        val ids = archiveSet.allArchives.filter { it.modName != null && it.subId == 0 }.map { it.id }.distinct()
        for (id in ids) uninstall(id, progress)
        return ids.size
    }

    private fun mightHaveRefDefinitions(key: ResourceKey): Boolean =
        key.type != ResourceType.Texture && key.type != ResourceType.ShaderLib && key.type != ResourceType.SoundBank
}
