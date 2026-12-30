package com.orion.emu.mods.tr

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class ResourceReader(
    private val data: ByteArray,
    private val resourceDesc: ResourceDescriptor?,
) {
    private val numInternalRefs: Int
    private val numWideExternalRefs: Int
    private val numIntPatches: Int
    private val numShortPatches: Int
    private val numPackedExternalRefs: Int
    val refDefinitionsSize: Int

    init {
        val r = ByteReader(data)
        numInternalRefs = r.readInt32()
        numWideExternalRefs = r.readInt32()
        numIntPatches = r.readInt32()
        numShortPatches = r.readInt32()
        numPackedExternalRefs = r.readInt32()
        refDefinitionsSize = 20 + numInternalRefs * 8 + numWideExternalRefs * 8 +
            numIntPatches * 4 + numShortPatches * 8 + numPackedExternalRefs * 4
    }

    fun externalRefs(): List<ResourceRef> {
        val refs = ArrayList<ResourceRef>()
        var pos = 20
        pos += numInternalRefs * 8
        val archiveId = resourceDesc?.archiveId ?: -1
        repeat(numWideExternalRefs) {
            val value = data.i64(pos); pos += 8
            val refOffset = ((value ushr 16) and 0x7FFFFF).toInt() * 4
            val targetOffset = (value ushr 39).toInt()
            val bodyValue = data.i32(refDefinitionsSize + refOffset)
            val type = bodyValue ushr 24
            val id = bodyValue and 0xFFFFFF
            val key = if (archiveId == 69) Tr2013ResourceCollection.adjustResourceKey(archiveId, ResourceKey(type, id), true) else ResourceKey(type, id)
            refs.add(ResourceRef(key, targetOffset))
        }
        pos += numIntPatches * 4 + numShortPatches * 8
        repeat(numPackedExternalRefs) {
            val value = data.u32(pos).toInt(); pos += 4
            val type = value ushr 25
            val refOffset = (value and 0x1FFFFFF) * 4
            var resourceId = data.i32(refDefinitionsSize + refOffset) and 0x7FFFFFFF
            var key = ResourceKey(type, resourceId)
            if (archiveId == 69) {
                key = Tr2013ResourceCollection.adjustResourceKey(archiveId, key, true)
            }
            refs.add(ResourceRef(key, 0))
        }
        return refs
    }
}

class ResourceUsageCache(private val baseCache: ResourceUsageCache?) {
    constructor() : this(null)

    private val resourceUsages = HashMap<ResourceKey, HashMap<ArchiveFileKey, Int>>()
    private val resourceLocales = HashMap<Pair<Int, Int>, ArrayList<Long>>()
    private val resourceKeysByOriginalFilePath = HashMap<String, ResourceKey>()

    fun addArchiveSet(archiveSet: ArchiveSet, progress: ((Float) -> Unit)? = null) {
        val collectionFiles = archiveSet.files.filter { CdcHash.lookup(it.nameHash)?.endsWith(".drm") == true }
        var idx = 0
        for (f in collectionFiles) {
            val c = archiveSet.getResourceCollection(f)
            if (c != null) addResourceCollection(archiveSet, c)
            idx++
            progress?.invoke(idx.toFloat() / maxOf(collectionFiles.size, 1))
        }
    }

    fun addResourceCollection(archiveSet: ArchiveSet, collection: Tr2013ResourceCollection) {
        val fileKey = ArchiveFileKey(collection.nameHash, collection.locale)
        for (res in collection.resources) {
            resourceUsages[res.key()]?.remove(fileKey)
        }
        for (i in collection.resources.indices) {
            val res = collection.resources[i]
            if ((res.locale and Tr2013GameInfo.LOCALE_PLATFORM_MASK) != Tr2013GameInfo.LOCALE_PLATFORM_MASK) continue
            addResource(archiveSet, collection, i)
        }
    }

    fun addResource(archiveSet: ArchiveSet, collection: Tr2013ResourceCollection, resourceIdx: Int) {
        val resource = collection.resources[resourceIdx]
        val key = resource.key()
        if (!resourceUsages.containsKey(key) && resource.type == ResourceType.SoundBank) {
            val bytes = runCatching { archiveSet.openResource(resource).use { it.readBytes() } }.getOrNull()
            if (bytes != null) {
                val original = ResourceNaming.readOriginalFilePath(bytes, resource.type)
                if (original != null) resourceKeysByOriginalFilePath[original] = key
            }
        }
        val usages = resourceUsages.getOrPut(key) { HashMap() }
        val collectionKey = ArchiveFileKey(collection.nameHash, collection.locale)
        if (collection.locale == NO_LOCALE) {
            val toRemove = usages.keys.filter { it.nameHash == collection.nameHash }
            toRemove.forEach { usages.remove(it) }
        } else {
            if (usages.containsKey(ArchiveFileKey(collection.nameHash, NO_LOCALE))) return
        }
        usages[collectionKey] = resourceIdx
        if (resource.locale != NO_LOCALE) {
            val list = resourceLocales.getOrPut(resource.type to resource.id) { ArrayList() }
            if (!list.contains(resource.locale)) list.add(resource.locale)
        }
    }

    fun tryGetResourceKeyByOriginalFilePath(filePath: String): ResourceKey? = resourceKeysByOriginalFilePath[filePath]

    fun getResourceLocales(type: Int, id: Int): Set<Long>? {
        val mine = resourceLocales[type to id]
        val base = baseCache?.getResourceLocales(type, id)
        if (mine == null && base == null) return null
        val result = LinkedHashSet<Long>()
        base?.let { result.addAll(it) }
        mine?.let { result.addAll(it) }
        return result
    }

    fun getResourceUsages(archiveSet: ArchiveSet, type: Int, id: Int): List<ResourceCollectionItemReference> {
        val locales = getResourceLocales(type, id)
            ?: return getResourceUsages(archiveSet, ResourceKey(type, id))
        return locales.flatMap { getResourceUsages(archiveSet, ResourceKey(type, 0, id, it)) }
    }

    fun getResourceUsages(archiveSet: ArchiveSet, key: ResourceKey): List<ResourceCollectionItemReference> {
        val result = ArrayList<ResourceCollectionItemReference>()
        val usages = resourceUsages[key]
        baseCache?.getResourceUsages(archiveSet, key)?.forEach { baseUsage ->
            if (usages != null) {
                val b = baseUsage.collectionReference
                if (usages.containsKey(ArchiveFileKey(b.nameHash, b.locale))) return@forEach
                if (b.locale != NO_LOCALE && usages.containsKey(ArchiveFileKey(b.nameHash, NO_LOCALE))) return@forEach
            }
            result.add(baseUsage)
        }
        if (usages != null) {
            for ((ck, resourceIdx) in usages) {
                val cf = archiveSet.getFile(ck.nameHash, ck.locale)
                if (cf != null) result.add(ResourceCollectionItemReference(cf, resourceIdx))
            }
        }
        return result
    }

    fun getResourceDescriptor(archiveSet: ArchiveSet, key: ResourceKey): ResourceDescriptor? {
        val usage = getResourceUsages(archiveSet, key).firstOrNull() ?: return null
        val collection = archiveSet.getResourceCollection(usage.collectionReference) ?: return null
        return collection.resources.getOrNull(usage.resourceIndex)
    }

    fun load(archiveFolderPath: String): Boolean {
        val file = java.io.File(archiveFolderPath, "resourceusage.bin")
        if (!file.isFile) return false
        val data = file.readBytes()
        val r = ByteReader(data)
        if (r.readInt32() != 9) return false
        val numResources = r.readInt32()
        repeat(numResources) {
            val type = r.readByte()
            val id = r.readInt32()
            val locale = readLocale(r)
            val key = ResourceKey(type, 0, id, locale)
            val numCollections = r.data.u16(r.pos); r.pos += 2
            val usages = HashMap<ArchiveFileKey, Int>(numCollections)
            repeat(numCollections) {
                val nameHash = r.readInt64()
                val colLocale = readLocale(r)
                val idx = r.data.u16(r.pos); r.pos += 2
                usages[ArchiveFileKey(nameHash, colLocale)] = idx
            }
            resourceUsages[key] = usages
            if (locale != NO_LOCALE) {
                resourceLocales.getOrPut(type to id) { ArrayList() }.add(locale)
            }
        }
        val numPaths = r.readInt32()
        repeat(numPaths) {
            val path = readDotNetString(r)
            val type = r.readByte()
            val id = r.readInt32()
            resourceKeysByOriginalFilePath[path] = ResourceKey(type, id)
        }
        val numSounds = r.readInt32()
        repeat(numSounds) {
            r.readInt32()
            val n = r.readInt32()
            repeat(n) {
                r.readInt32()
                readLocale(r)
                r.readByte()
                r.readInt32()
            }
        }
        return true
    }

    fun save(archiveFolderPath: String) {
        val w = ByteWriter()
        w.writeIntLE(9)
        w.writeIntLE(resourceUsages.size)
        for ((key, usages) in resourceUsages) {
            w.writeByte(key.type)
            w.writeIntLE(key.id)
            writeLocale(w, key.locale)
            w.writeShortLE(usages.size)
            for ((ck, idx) in usages) {
                w.writeLongLE(ck.nameHash)
                writeLocale(w, ck.locale)
                w.writeShortLE(idx)
            }
        }
        w.writeIntLE(resourceKeysByOriginalFilePath.size)
        for ((path, key) in resourceKeysByOriginalFilePath) {
            writeDotNetString(w, path)
            w.writeByte(key.type)
            w.writeIntLE(key.id)
        }
        w.writeIntLE(0)
        java.io.File(archiveFolderPath, "resourceusage.bin").writeBytes(w.bytes())
    }

    private fun readLocale(r: ByteReader): Long {
        return if (r.readByte() == 0) NO_LOCALE else r.readInt64()
    }

    private fun writeLocale(w: ByteWriter, locale: Long) {
        if (locale == NO_LOCALE) w.writeByte(0) else {
            w.writeByte(1); w.writeLongLE(locale)
        }
    }

    private fun readDotNetString(r: ByteReader): String {
        var len = 0
        var shift = 0
        while (true) {
            val b = r.readByte()
            len = len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        val bytes = r.readBytes(len)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun writeDotNetString(w: ByteWriter, s: String) {
        val bytes = s.toByteArray(StandardCharsets.UTF_8)
        var len = bytes.size
        while (len >= 0x80) {
            w.writeByte((len and 0x7F) or 0x80)
            len = len ushr 7
        }
        w.writeByte(len)
        w.writeBytes(bytes)
    }
}

data class ResourceCollectionItemReference(
    val collectionReference: ArchiveFileDescriptor,
    val resourceIndex: Int,
)

class Ips32Patch(data: ByteArray? = null) {
    data class Patch(val position: Int, val data: ByteArray)
    val patches = ArrayList<Patch>()

    init {
        if (data != null) {
            val r = ByteReader(data)
            val magic = String(r.readBytes(5), Charsets.US_ASCII)
            if (magic != "IPS32") throw IOException("Invalid start magic in IPS32 patch")
            while (r.pos < r.size) {
                val pos = flipInt(r.readInt32())
                if (pos == 0x45454F46) break
                val len = flipShort(r.data.u16(r.pos)); r.pos += 2
                patches.add(Patch(pos, r.readBytes(len)))
            }
        }
    }

    fun apply(data: ByteArray) {
        for (p in patches) System.arraycopy(p.data, 0, data, p.position, p.data.size)
    }

    private fun flipInt(v: Int): Int =
        ((v and 0xFF) shl 24) or ((v and 0xFF00) shl 8) or ((v ushr 8) and 0xFF00) or ((v ushr 24) and 0xFF)
    private fun flipShort(v: Int): Int = ((v and 0xFF) shl 8) or ((v ushr 8) and 0xFF)
}

class Tr2013LocalsBin(data: ByteArray) {
    var languageId: Int = data.i32(0)
    var inputSpecificKeys: List<Int> = emptyList()
    val strings = LinkedHashMap<Int, String>()

    init {
        val numInput = data.i32(4)
        val numStrings = data.i32(8)
        var pos = 0xC
        val keys = ArrayList<Int>()
        repeat(numInput) { keys.add(data.i32(pos)); pos += 4 }
        inputSpecificKeys = keys
        repeat(numStrings) {
            val stringPos = data.i32(pos); pos += 4
            if (stringPos != 0) {
                var end = stringPos
                while (end < data.size && data[end].toInt() != 0) end++
                strings[it] = String(data, stringPos, end - stringPos, Charsets.UTF_8)
            }
        }
    }

    fun applyJson(json: JSONObject) {
        val it = json.keys()
        while (it.hasNext()) {
            val key = it.next()
            val value = if (json.isNull(key)) null else json.optString(key, null)
            if (value != null) {
                key.toIntOrNull()?.let { strings[it] = value }
            }
        }
    }

    fun write(): ByteArray {
        val numPositions = if (strings.isEmpty()) 0 else (strings.keys.maxOrNull() ?: 0) + 1
        val w = ByteWriter()
        w.writeIntLE(languageId)
        w.writeIntLE(inputSpecificKeys.size)
        w.writeIntLE(numPositions)
        for (k in inputSpecificKeys) w.writeIntLE(k)
        val positionsPos = w.size()
        repeat(numPositions) { w.writeIntLE(0) }
        val headerSize = w.size()
        val body = ByteWriter()
        val positions = IntArray(numPositions)
        for (i in 0 until numPositions) {
            val s = strings[i] ?: continue
            positions[i] = headerSize + body.size()
            body.writeBytes(s.toByteArray(Charsets.UTF_8))
            body.writeByte(0)
        }
        val result = w.bytes()
        for (i in 0 until numPositions) result.putI32(positionsPos + 4 * i, positions[i])
        return result + body.bytes()
    }
}

class CdcTexture private constructor() {
    var format: Long = 0
    var size: Long = 0
    var highResMipMapLevels: Long = 0
    var width: Int = 0
    var height: Int = 0
    var volumeDepth: Int = 1
    var depth: Int = 0
    var mipMapLevels: Int = 0
    var flags: Int = 0x27
    var clazz: Int = 1
    var tileMode: Int = 0
    var data: ByteArray = ByteArray(0)

    fun writeToCdc(): ByteArray {
        val w = ByteWriter()
        w.writeIntLE(CDC_TEXTURE_MAGIC.toInt())
        w.writeIntLE(format.toInt())
        w.writeIntLE(data.size)
        w.writeIntLE(highResMipMapLevels.toInt())
        w.writeShortLE(width)
        w.writeShortLE(height)
        w.writeShortLE(volumeDepth)
        w.writeByte(depth)
        w.writeByte(mipMapLevels)
        w.writeShortLE(flags)
        w.writeByte(clazz)
        w.writeByte(tileMode)
        w.writeBytes(data)
        return w.bytes()
    }

    companion object {
        const val CDC_TEXTURE_MAGIC = 0x39444350L
        private const val DDS_MAGIC = 0x20534444
        private const val DDS_FOURCC = 0x4L
        private const val DDS_RGB = 0x40L
        private const val DDS_RGBA = 0x41L
        const val DXGI_FORMAT_UNKNOWN = 0L
        const val DXGI_FORMAT_R8G8B8A8_UNORM = 28L
        const val DXGI_FORMAT_R8G8B8A8_UNORM_SRGB = 29L
        const val DXGI_FORMAT_R8G8_UNORM = 49L
        const val DXGI_FORMAT_R8_UNORM = 61L
        const val DXGI_FORMAT_BC1_UNORM = 71L
        const val DXGI_FORMAT_BC1_UNORM_SRGB = 72L
        const val DXGI_FORMAT_BC2_UNORM = 74L
        const val DXGI_FORMAT_BC2_UNORM_SRGB = 75L
        const val DXGI_FORMAT_BC3_UNORM = 77L
        const val DXGI_FORMAT_BC3_UNORM_SRGB = 78L
        const val DXGI_FORMAT_BC4_UNORM = 80L
        const val DXGI_FORMAT_BC5_UNORM = 83L
        const val DXGI_FORMAT_B8G8R8A8_UNORM = 87L
        const val DXGI_FORMAT_BC6H_UF16 = 95L
        const val DXGI_FORMAT_BC7_UNORM = 98L
        const val DXGI_FORMAT_BC7_UNORM_SRGB = 99L

        fun readFormatFromCdc(data: ByteArray): Long {
            if (data.size < 28) return 0
            return data.u32(4)
        }

        fun readFromDds(dds: ByteArray): CdcTexture {
            if (dds.size < 4 + 124 || dds.i32(0) != DDS_MAGIC) throw IOException("Not a valid DDS file")
            val h = 4
            val height = dds.u32(h + 8)
            val width = dds.u32(h + 12)
            val mipMapCount = dds.u32(h + 24)
            val pf = h + 72
            val pfFlags = dds.u32(pf + 4)
            val fourCC = dds.u32(pf + 8)
            val rgbBitCount = dds.u32(pf + 12)
            val rMask = dds.u32(pf + 16)
            val gMask = dds.u32(pf + 20)
            val bMask = dds.u32(pf + 24)
            val aMask = dds.u32(pf + 28)
            var format: Long
            var dataOffset = 4 + 124
            if ((pfFlags and DDS_FOURCC) != 0L) {
                if (fourCC == makeFourCC("DX10")) {
                    val dx10 = h + 124
                    format = dds.u32(dx10)
                    dataOffset += 20
                } else {
                    // TR2013 stores FourCC codes directly.
                    format = fourCC
                }
            } else {
                format = when {
                    (pfFlags and DDS_RGB) != 0L && rgbBitCount == 8L && rMask == 0xFFL -> DXGI_FORMAT_R8_UNORM
                    (pfFlags and DDS_RGB) != 0L && rgbBitCount == 16L && rMask == 0x00FFL && gMask == 0xFF00L -> DXGI_FORMAT_R8G8_UNORM
                    (pfFlags and DDS_RGBA) != 0L && rgbBitCount == 32L && bMask == 0x000000FFL && gMask == 0x0000FF00L && rMask == 0x00FF0000L && aMask == 0xFF000000L -> DXGI_FORMAT_B8G8R8A8_UNORM
                    else -> throw IOException("Unsupported DDS format")
                }
            }
            if (format == DXGI_FORMAT_UNKNOWN) throw IOException("Unsupported DDS format")
            val texture = CdcTexture()
            texture.format = format
            texture.size = (dds.size - dataOffset).toLong()
            texture.width = width.toInt()
            texture.height = height.toInt()
            texture.volumeDepth = 1
            texture.mipMapLevels = mipMapCount.toInt()
            texture.flags = 0x27
            texture.clazz = 1
            texture.data = dds.copyOfRange(dataOffset, dds.size)
            return texture
        }

        fun isSrgbFormat(format: Long): Boolean = mapSrgbFormatToRegular(format) != format

        fun mapSrgbFormatToRegular(format: Long): Long = when (format) {
            DXGI_FORMAT_R8G8B8A8_UNORM_SRGB -> DXGI_FORMAT_R8G8B8A8_UNORM
            DXGI_FORMAT_BC1_UNORM_SRGB -> DXGI_FORMAT_BC1_UNORM
            DXGI_FORMAT_BC2_UNORM_SRGB -> DXGI_FORMAT_BC2_UNORM
            DXGI_FORMAT_BC3_UNORM_SRGB -> DXGI_FORMAT_BC3_UNORM
            DXGI_FORMAT_BC7_UNORM_SRGB -> DXGI_FORMAT_BC7_UNORM
            else -> format
        }

        fun mapRegularFormatToSrgb(format: Long): Long = when (format) {
            DXGI_FORMAT_R8G8B8A8_UNORM -> DXGI_FORMAT_R8G8B8A8_UNORM_SRGB
            DXGI_FORMAT_BC1_UNORM -> DXGI_FORMAT_BC1_UNORM_SRGB
            DXGI_FORMAT_BC2_UNORM -> DXGI_FORMAT_BC2_UNORM_SRGB
            DXGI_FORMAT_BC3_UNORM -> DXGI_FORMAT_BC3_UNORM_SRGB
            DXGI_FORMAT_BC7_UNORM -> DXGI_FORMAT_BC7_UNORM_SRGB
            else -> format
        }

        private fun makeFourCC(s: String): Long =
            (s[0].code.toLong()) or (s[1].code.toLong() shl 8) or (s[2].code.toLong() shl 16) or (s[3].code.toLong() shl 24)
    }
}
