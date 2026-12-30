package com.orion.emu.mods.tr

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.Inflater

class ArchiveMetaData private constructor(filePath: String) {
    var filePath: String = filePath
        private set
    private val enabledFilePath: String = filePath.replace(Regex("\\.disabled$"), "")

    var name: String? = null
    var gameId: Int = 0
    var packageId: Int = 0
    var chunk: Int = 0
    var version: Int = 0
    var required: Boolean = true
    var bigFile: Boolean = true
    var dlcIndex: Int = 0
    var mount: Boolean = false
    var unmount: Boolean = true
    val features = ArrayList<String>()
    val licenses = ArrayList<String>()
    val customEntries = ArrayList<String>()

    var enabled: Boolean
        get() = File(enabledFilePath).exists()
        set(value) {
            val disabledFilePath = "$enabledFilePath.disabled"
            if (value) {
                if (File(disabledFilePath).exists()) {
                    File(disabledFilePath).renameTo(File(enabledFilePath))
                    filePath = enabledFilePath
                }
            } else {
                if (File(enabledFilePath).exists()) {
                    File(enabledFilePath).renameTo(File(disabledFilePath))
                    filePath = disabledFilePath
                }
            }
        }

    fun save() {
        val sb = StringBuilder()
        sb.append(name ?: "")
        sb.append(" bap ").append(gameId)
        sb.append(" package ").append(packageId)
        sb.append(" chunk ").append(chunk)
        sb.append(" version ").append(version)
        sb.append(" required ").append(if (required) 1 else 0)
        sb.append(" bigfile ").append(if (bigFile) 1 else 0)
        sb.append(" dlcindex ").append(dlcIndex)
        sb.append(" mount ").append(if (mount) 1 else 0)
        sb.append(" unmount ").append(if (unmount) 1 else 0)
        sb.append("\n")
        for (v in features) sb.append("feature ").append(v).append("\n")
        for (v in licenses) sb.append("license ").append(v).append("\n")
        for (v in customEntries) sb.append("custom ").append(v).append("\n")
        File(filePath).writeText(sb.toString(), Charsets.UTF_8)
    }

    private fun setProperty(key: String, value: Int) {
        when (key) {
            "bap" -> gameId = value
            "package" -> packageId = value
            "chunk" -> chunk = value
            "version" -> version = value
            "required" -> required = value != 0
            "bigfile" -> bigFile = value != 0
            "dlcindex" -> dlcIndex = value
            "mount" -> mount = value != 0
            "unmount" -> unmount = value != 0
            else -> throw IllegalArgumentException("Unrecognized .nfo property name \"$key\"")
        }
    }

    companion object {
        fun create(filePath: String, gameId: Int, version: Int, packageId: Int, dlcIndex: Int): ArchiveMetaData {
            val m = ArchiveMetaData(filePath)
            m.name = File(filePath).nameWithoutExtension.replace("bigfile.", "").replace(".000", "")
            m.gameId = gameId
            m.version = version
            m.packageId = packageId
            m.dlcIndex = dlcIndex
            m.save()
            return m
        }

        fun load(filePath: String): ArchiveMetaData {
            val file = File(filePath)
            if (!file.isFile) throw IOException("Archive metadata file $filePath does not exist")
            val m = ArchiveMetaData(filePath)
            val lines = file.readLines(Charsets.UTF_8)
            val first = lines.firstOrNull() ?: throw IOException("Archive metadata file $filePath is empty")
            val parts = first.split(' ')
            m.name = parts[0]
            var i = 1
            while (i + 1 < parts.size) {
                m.setProperty(parts[i], parts[i + 1].toInt())
                i += 2
            }
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                val sp = line.indexOf(' ')
                if (sp < 0) continue
                val key = line.substring(0, sp)
                val value = line.substring(sp + 1)
                when (key) {
                    "feature" -> m.features.add(value)
                    "license" -> m.licenses.add(value)
                    "custom" -> m.customEntries.add(value)
                    else -> throw IOException("Unrecognized .nfo entry: $key")
                }
            }
            return m
        }
    }
}

class WindowedInputStream(
    private val raf: RandomAccessFile,
    private val startPos: Long,
    private val length: Long,
) : InputStream() {
    private var pos = 0L
    override fun read(): Int {
        if (pos >= length) return -1
        raf.seek(startPos + pos)
        val b = raf.read()
        if (b >= 0) pos++
        return b
    }
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        val n = minOf(len.toLong(), length - pos).toInt()
        raf.seek(startPos + pos)
        val r = raf.read(b, off, n)
        if (r > 0) pos += r
        return r
    }
}

class ArchiveDecompressionInputStream(
    private val raf: RandomAccessFile,
    private val blob: ArchiveBlobDescriptor,
    private val leaveOpen: Boolean = true,
) : InputStream() {
    private data class Chunk(val offset: Long, val uncompressedSize: Int, val compressedSize: Int)
    private val chunks = ArrayList<Chunk>()
    private var currentIndex = -1
    private var currentData: ByteArray = ByteArray(0)
    private var currentPos = 0
    private var totalLength = 0L
    private var position = 0L

    init {
        val head = raf.readFullyAt(blob.offset, 16)
        val magic = head.i32(0)
        if (magic != 0x4D524443) throw IOException("Not a compressed resource")
        val numChunks = head.i32(8)
        var chunkOffset = blob.offset + 16 + 8L * numChunks
        chunkOffset = alignUp(chunkOffset, 16)
        for (i in 0 until numChunks) {
            val ent = raf.readFullyAt(blob.offset + 16 + 8L * i, 8)
            val uncompressed = ent.i32(0) ushr 8
            val compressed = ent.i32(4)
            chunks.add(Chunk(chunkOffset, uncompressed, compressed))
            chunkOffset += compressed
            chunkOffset = alignUp(chunkOffset, 16)
            totalLength += uncompressed
        }
    }

    private fun nextChunk(): Boolean {
        currentIndex++
        if (currentIndex >= chunks.size) {
            currentData = ByteArray(0); currentPos = 0; return false
        }
        val c = chunks[currentIndex]
        if (c.compressedSize == c.uncompressedSize) {
            currentData = raf.readFullyAt(c.offset, c.compressedSize)
        } else {
            val raw = raf.readFullyAt(c.offset + 2, maxOf(0, c.compressedSize - 2))
            val out = ByteArray(c.uncompressedSize)
            val inflater = Inflater(true)
            try {
                inflater.setInput(raw)
                var off = 0
                while (off < out.size) {
                    val n = inflater.inflate(out, off, out.size - off)
                    if (n == 0) {
                        if (inflater.finished() || inflater.needsInput()) break
                    }
                    off += n
                }
                currentData = if (off == out.size) out else out.copyOf(off)
            } finally {
                inflater.end()
            }
        }
        currentPos = 0
        return true
    }

    override fun read(): Int {
        if (currentPos >= currentData.size && !nextChunk()) return -1
        position++
        return currentData[currentPos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var total = 0
        while (total < len) {
            if (currentPos >= currentData.size && !nextChunk()) break
            val n = minOf(len - total, currentData.size - currentPos)
            System.arraycopy(currentData, currentPos, b, off + total, n)
            currentPos += n
            total += n
            position += n
        }
        return if (total == 0) -1 else total
    }
}

class Archive private constructor(
    val baseFilePath: String,
    val metaData: ArchiveMetaData?,
    private val writable: Boolean,
) {
    private var numParts = 1
    private var partStreams: Array<RandomAccessFile>? = null
    private val files = ArrayList<ArchiveFileDescriptor>()
    private var nextFileDescPos: Long = 0
    private var maxFiles = 0
    private var hasWrittenResources = false

    var id: Int = 0
        private set
    var subId: Int = 0
        private set

    val modName: String?
        get() = metaData?.customEntries?.firstOrNull { it.startsWith("mod:") }?.substring(4)

    val fileList: List<ArchiveFileDescriptor> get() = files

    private fun partStreams(): Array<RandomAccessFile> {
        var ps = partStreams
        if (ps == null) {
            val arr = arrayOfNulls<RandomAccessFile>(numParts)
            for (i in 0 until numParts) {
                val path = partFilePath(i)
                arr[i] = openPart(path, writable)
            }
            @Suppress("UNCHECKED_CAST")
            ps = arr as Array<RandomAccessFile>
            partStreams = ps
        }
        return ps
    }

    private fun partFilePath(part: Int): String = baseFilePath.replace(".000.tiger", ".%03d.tiger".format(part))

    private fun openPart(path: String, rw: Boolean): RandomAccessFile {
        return try {
            RandomAccessFile(path, if (rw) "rw" else "r")
        } catch (e: Exception) {
            RandomAccessFile(path, "r")
        }
    }

    fun openFile(file: ArchiveFileDescriptor): InputStream {
        if (file.archiveId != id || file.archiveSubId != subId)
            throw IllegalArgumentException("File reference does not match archive")
        val raf = partStreams()[file.archivePart]
        synchronized(raf) {
            raf.seek(file.offset)
            val magic = ByteArray(4)
            if (raf.read(magic) < 4) return ByteArrayInputStream(ByteArray(0))
            if (magic.i32(0) == 0x4D524443) return ArchiveDecompressionInputStream(raf, file, true)
        }
        return WindowedInputStream(raf, file.offset, file.length)
    }

    fun readFileBytes(file: ArchiveFileDescriptor): ByteArray =
        openFile(file).use { it.readBytes() }

    fun openResource(resource: ResourceDescriptor): InputStream {
        if (resource.archiveId != id || resource.archiveSubId != subId)
            throw IllegalArgumentException("Resource reference does not match archive")
        val raf = partStreams()[resource.archivePart]
        val refDefs = resource.refDefinitionsSize
        if (refDefs != null && refDefs.toLong() + resource.bodySize == resource.length) {
            return WindowedInputStream(raf, resource.offset, resource.length)
        }
        return ArchiveDecompressionInputStream(raf, resource, true)
    }

    fun readResourceBytes(resource: ResourceDescriptor): ByteArray = openResource(resource).use { it.readBytes() }

    fun getResourceCollection(file: ArchiveFileDescriptor): Tr2013ResourceCollection? {
        if (file.archiveId != id || file.archiveSubId != subId) return null
        val filePath = CdcHash.lookup(file.nameHash) ?: return null
        if (!filePath.endsWith(".drm")) return null
        return try {
            Tr2013ResourceCollection.open(file.nameHash, file.locale, readFileBytes(file))
        } catch (e: Exception) {
            null
        }
    }

    fun writeFileBytes(file: ArchiveFileDescriptor, data: ByteArray) {
        val raf = partStreams()[file.archivePart]
        synchronized(raf) {
            raf.seek(file.offset)
            raf.write(data)
        }
    }

    fun addFile(key: ArchiveFileKey, data: ByteArray): ArchiveFileDescriptor {
        if (files.size == maxFiles) throw IllegalStateException("Can't add any further files")
        val ps = partStreams()
        val content = ps.last()
        content.seek(content.length())
        val aligned = alignUp(content.length(), CONTENT_ALIGNMENT)
        if (aligned > content.length()) {
            content.seek(content.length())
            content.write(ByteArray((aligned - content.length()).toInt()))
        }
        val offset = content.length()
        content.write(data)

        val index = ps[0]
        val desc = ArchiveFileDescriptor(key.nameHash, key.locale, id, subId, ps.size - 1, offset, data.size.toLong())
        synchronized(index) {
            index.seek(nextFileDescPos)
            writeFileDescriptor(index, desc)
            nextFileDescPos = index.filePointer
            files.add(desc)
            index.seek(0xC)
            writeIntLE(index, files.size)
        }
        return desc
    }

    fun addResource(content: ByteArray): ArchiveBlobDescriptor {
        val ps = partStreams()
        val partIndex = ps.size - 1
        val part = ps[partIndex]
        synchronized(part) {
            part.seek(part.length())
            var resourceOffset = alignUp(part.filePointer, CONTENT_ALIGNMENT)
            if (hasWrittenResources) {
                val nextMarkerOffset = part.filePointer - 0x10
                part.seek(part.filePointer - 0xC)
                writeIntLE(part, (resourceOffset - nextMarkerOffset).toInt())
                part.seek(part.filePointer + 8)
            }
            if (resourceOffset > part.filePointer) {
                part.seek(part.filePointer)
                part.write(ByteArray((resourceOffset - part.filePointer).toInt()))
            }
            part.seek(resourceOffset)
            writeResource(content, part)
            val resourceLength = part.filePointer - resourceOffset
            alignRaf(part, 0x10)
            writeIntLE(part, 0x5458454E)
            writeIntLE(part, 0)
            alignRaf(part, 0x10)
            hasWrittenResources = true
            return ArchiveBlobDescriptor(id, subId, partIndex, resourceOffset, resourceLength)
        }
    }

    private fun writeResource(content: ByteArray, part: RandomAccessFile) {
        val maxChunk = 0x40000
        val numChunks = (content.size + maxChunk - 1) / maxChunk
        writeIntLE(part, 0x4D524443)
        writeIntLE(part, 0)
        writeIntLE(part, numChunks)
        writeIntLE(part, 0)
        val chunkSizesOffset = part.filePointer
        repeat(numChunks) {
            writeIntLE(part, 0)
            writeIntLE(part, 0)
        }
        alignRaf(part, 0x10)

        var pos = 0
        var chunkSizePos = chunkSizesOffset
        for (i in 0 until numChunks) {
            val len = minOf(maxChunk, content.size - pos)
            val uncompressed = content.copyOfRange(pos, pos + len)
            val chunkPos = part.filePointer
            writeByteRaf(part, 0x78)
            writeByteRaf(part, 0x9C)
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            val out = ByteArrayOutputStream()
            try {
                deflater.setInput(uncompressed)
                deflater.finish()
                val buf = ByteArray(65536)
                while (!deflater.finished()) {
                    val n = deflater.deflate(buf)
                    if (n > 0) out.write(buf, 0, n)
                }
            } finally {
                deflater.end()
            }
            val compressed = out.toByteArray()
            part.write(compressed)
            writeByteRaf(part, 0)
            var compressedSize = (part.filePointer - chunkPos).toInt()
            var compressionType = 2
            if (compressedSize > maxChunk) {
                part.seek(chunkPos)
                part.write(uncompressed)
                part.setLength(part.filePointer)
                compressedSize = uncompressed.size
                compressionType = 1
            }
            val end = part.filePointer
            part.seek(chunkSizePos)
            writeIntLE(part, (uncompressed.size shl 8) or compressionType)
            writeIntLE(part, compressedSize)
            chunkSizePos += 8
            part.seek(end)
            alignRaf(part, 0x10)
            pos += len
        }
    }

    fun closeStreams() {
        partStreams?.forEach { runCatching { it.close() } }
        partStreams = null
    }

    fun delete() {
        if (subId == 0) {
            metaData?.let { runCatching { File(it.filePath).delete() } }
            runCatching { File(specMaskFilePath(baseFilePath)).delete() }
        }
        closeStreams()
        for (i in 0 until numParts) runCatching { File(partFilePath(i)).delete() }
    }

    companion object {
        const val MAGIC = 0x53464154
        const val HEADER_VERSION = 3
        const val CONTENT_ALIGNMENT = 0x800L

        fun instantiate(baseFilePath: String, metaData: ArchiveMetaData?, writable: Boolean) =
            Archive(baseFilePath, metaData, writable)

        fun create(baseFilePath: String, id: Int, subId: Int, metaData: ArchiveMetaData?, maxFiles: Int): Archive {
            val archive = Archive(baseFilePath, metaData, true)
            archive.id = id
            archive.subId = subId
            archive.maxFiles = maxFiles
            val raf = RandomAccessFile(baseFilePath, "rw")
            raf.setLength(0)
            raf.seek(0)
            writeIntLE(raf, MAGIC)
            writeIntLE(raf, HEADER_VERSION)
            writeIntLE(raf, 1)
            writeIntLE(raf, 0)
            writeIntLE(raf, id)
            val platform = ByteArray(0x20)
            val p = Tr2013GameInfo.ARCHIVE_PLATFORM.toByteArray(Charsets.US_ASCII)
            System.arraycopy(p, 0, platform, 0, minOf(p.size, platform.size))
            raf.write(platform)
            archive.nextFileDescPos = raf.filePointer
            val zero = ArchiveFileDescriptor(0, 0, 0, 0, 0, 0, 0)
            repeat(maxFiles) { archive.writeFileDescriptor(raf, zero) }
            raf.close()
            archive.partStreams = arrayOf(RandomAccessFile(baseFilePath, "rw"))
            return archive
        }

        fun open(baseFilePath: String, metaData: ArchiveMetaData?, writable: Boolean): Archive {
            val archive = Archive(baseFilePath, metaData, writable)
            val raf = archive.openPart(baseFilePath, writable)
            try {
                val header = raf.readFullyAt(0, 20)
                if (header.i32(0) != MAGIC) throw IOException("Invalid magic in tiger file")
                if (header.i32(4) != HEADER_VERSION) throw IOException("Only version $HEADER_VERSION archive files are supported")
                archive.numParts = header.i32(8)
                archive.maxFiles = header.i32(12)
                archive.id = header.i32(16)
                val baseName = File(baseFilePath).name.replace(".000.tiger", "")
                archive.subId = Tr2013GameInfo.LANGUAGES.indexOfFirst { baseName.endsWith(it.name, ignoreCase = true) } + 1
                raf.seek(20 + 0x20)
                repeat(header.i32(12)) {
                    val e = ByteArray(16)
                    raf.readFully(e)
                    archive.files.add(archive.readFileDescriptor(e))
                }
            } finally {
                raf.close()
            }
            return archive
        }
    }

    private fun readFileDescriptor(e: ByteArray): ArchiveFileDescriptor {
        val nameHash = e.u32(0)
        val locale = -0x100000000L or e.u32(4)
        val size = e.u32(8)
        val packed = e.i32(12)
        val archiveId = (packed ushr 4) and 0x7F
        val archivePart = packed and 0xF
        val offset = packed.toLong() and 0xFFFFFFFFL and 0xFFFFF800L
        return ArchiveFileDescriptor(nameHash, locale, archiveId, if (archiveId == id) subId else 0, archivePart, offset, size)
    }

    private fun writeFileDescriptor(raf: RandomAccessFile, file: ArchiveFileDescriptor) {
        writeIntLE(raf, (file.nameHash and 0xFFFFFFFFL).toInt())
        writeIntLE(raf, (file.locale and 0xFFFFFFFFL).toInt())
        writeIntLE(raf, file.length.toInt())
        val packed = (file.offset.toInt() and -0x800) or (file.archiveId shl 4) or file.archivePart
        writeIntLE(raf, packed)
    }
}

fun specMaskFilePath(archivePath: String): String {
    if (archivePath.endsWith(".000.tiger")) return archivePath.removeSuffix(".000.tiger") + ".specmask"
    return archivePath + ".specmask"
}

private fun writeIntLE(raf: RandomAccessFile, v: Int) {
    raf.write(v and 0xFF)
    raf.write((v ushr 8) and 0xFF)
    raf.write((v ushr 16) and 0xFF)
    raf.write((v ushr 24) and 0xFF)
}
private fun writeByteRaf(raf: RandomAccessFile, v: Int) { raf.write(v and 0xFF) }
private fun alignRaf(raf: RandomAccessFile, alignment: Long) {
    while (raf.filePointer % alignment != 0L) raf.write(0)
}

// ---------------- Resource collection (TR2013, .drm v22) ----------------

class Tr2013ResourceCollection private constructor(
    val nameHash: Long,
    val locale: Long,
) {
    private data class Identification(
        var bodySize: Int, var type: Int, var flags: Int, var padding: Int,
        var subTypeAndRef: Int, var id: Int, var locale: Long,
    )
    private data class Location(
        var uniqueKey: Int, var packedOffset: Int, var sizeInArchive: Int, var decompressionOffset: Int,
    )

    private var version = 22
    private var includeLength = 0
    private var dependenciesLength = 0
    private var paddingLength = 0
    private var sizeField = 0
    private var flags = 0
    private var mainResourceIndex = -1
    private val idents = ArrayList<Identification>()
    private val locs = ArrayList<Location>()
    private val dependencies = ArrayList<String>()
    private val includes = ArrayList<String>()
    private var cachedResources: ArrayList<ResourceDescriptor>? = null
    private var keyLookup: HashSet<ResourceKey>? = null

    val resources: List<ResourceDescriptor>
        get() {
            var list = cachedResources
            if (list == null) {
                list = ArrayList(resourcesCount)
                for (i in idents.indices) list.add(makeDescriptor(idents[i], locs[i]))
                cachedResources = list
            }
            return list
        }

    private val resourcesCount: Int get() = idents.size

    val mainResource: ResourceDescriptor?
        get() = if (mainResourceIndex >= 0 && mainResourceIndex < resources.size) resources[mainResourceIndex] else null

    fun contains(key: ResourceKey): Boolean {
        var lookup = keyLookup
        if (lookup == null) {
            lookup = HashSet()
            for (i in idents.indices) lookup.add(toResourceKey(idents[i]))
            keyLookup = lookup
        }
        return lookup.contains(key)
    }

    fun get(key: ResourceKey): ResourceDescriptor? = resources.firstOrNull { it.key() == key }

    fun add(other: Tr2013ResourceCollection, otherResourceIndex: Int): Int {
        val idx = idents.size
        val oi = other.idents[otherResourceIndex]
        val ol = other.locs[otherResourceIndex]
        idents.add(oi.copy())
        locs.add(ol.copy())
        cachedResources = null
        keyLookup?.add(toResourceKey(oi))
        return idx
    }

    fun add(desc: ResourceDescriptor): Int {
        val idx = idents.size
        val ident = makeIdentification(desc)
        val loc = makeLocation(desc)
        idents.add(ident)
        locs.add(loc)
        cachedResources?.add(desc)
        keyLookup?.add(desc.key())
        set(idx, desc)
        return idx
    }

    fun set(index: Int, desc: ResourceDescriptor) {
        val ident = idents[index]
        updateIdentification(ident, desc)
        val loc = locs[index]
        updateLocation(loc, desc)
        cachedResources?.let { if (index < it.size) it[index] = desc }
    }

    private fun toResourceKey(ident: Identification): ResourceKey =
        ResourceKey(ident.type, (ident.subTypeAndRef and 0xFF) ushr 1, ident.id, -0x100000000L or ident.locale)

    private fun subtypeOf(ident: Identification): Int = (ident.subTypeAndRef and 0xFF) ushr 1
    private fun refDefsOf(ident: Identification): Int = ident.subTypeAndRef ushr 8

    private fun makeDescriptor(ident: Identification, loc: Location): ResourceDescriptor {
        val archiveId = (loc.packedOffset ushr 4) and 0x7F
        val archivePart = loc.packedOffset and 0xF
        val offset = loc.packedOffset.toLong() and 0xFFFFFFFFL and 0xFFFFF800L
        val resourceKey = adjustResourceKey(archiveId, ResourceKey(loc.uniqueKey ushr 24, loc.uniqueKey and 0xFFFFFF), true)
        return ResourceDescriptor(
            resourceKey.type,
            subtypeOf(ident),
            resourceKey.id,
            -0x100000000L or ident.locale,
            archiveId,
            0,
            archivePart,
            offset,
            loc.sizeInArchive.toLong() and 0xFFFFFFFFL,
            loc.decompressionOffset.toLong() and 0xFFFFFFFFL,
            refDefsOf(ident),
            ident.bodySize.toLong() and 0xFFFFFFFFL,
        ).also { it.enabled = ident.type != ResourceType.Empty }
    }

    private fun makeIdentification(desc: ResourceDescriptor): Identification {
        val key = adjustResourceKey(desc.archiveId, desc.key(), false)
        return Identification(
            bodySize = 0,
            type = desc.type,
            flags = 0,
            padding = 0,
            subTypeAndRef = (desc.subType shl 1) and 0xFF,
            id = key.id,
            locale = desc.locale and 0xFFFFFFFFL,
        )
    }

    private fun makeLocation(desc: ResourceDescriptor): Location {
        val key = adjustResourceKey(desc.archiveId, desc.key(), false)
        return Location(
            uniqueKey = ((desc.type and 0xFF) shl 24) or (key.id and 0xFFFFFF),
            packedOffset = 0,
            sizeInArchive = 0,
            decompressionOffset = 0,
        )
    }

    private fun updateIdentification(ident: Identification, desc: ResourceDescriptor) {
        if (desc.refDefinitionsSize != null) {
            ident.bodySize = desc.refDefinitionsSize
            ident.subTypeAndRef = (ident.subTypeAndRef and 0xFF) or (desc.refDefinitionsSize shl 8)
            ident.bodySize = desc.bodySize.toInt()
        } else {
            ident.bodySize = (desc.bodySize - refDefsOf(ident)).toInt()
        }
        ident.type = if (desc.enabled) {
            if (desc.type < ResourceType.Max) desc.type else ResourceType.CollisionModel
        } else ResourceType.Empty
        val key = adjustResourceKey(desc.archiveId, desc.key(), false)
        ident.id = key.id
    }

    private fun updateLocation(loc: Location, desc: ResourceDescriptor) {
        val packed = (desc.offset.toInt() and -0x800) or (desc.archiveId shl 4) or desc.archivePart
        loc.packedOffset = packed
        loc.sizeInArchive = desc.length.toInt()
        loc.decompressionOffset = desc.decompressionOffset.toInt()
        val key = adjustResourceKey(desc.archiveId, desc.key(), false)
        loc.uniqueKey = ((desc.type and 0xFF) shl 24) or (key.id and 0xFFFFFF)
    }

    fun write(): ByteArray {
        val w = ByteWriter()
        val depsLen = dependencies.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 }
        val incLen = includes.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 }
        w.writeIntLE(version)
        w.writeIntLE(incLen)
        w.writeIntLE(depsLen)
        w.writeIntLE(paddingLength)
        w.writeIntLE(sizeField)
        w.writeIntLE(flags)
        w.writeIntLE(idents.size)
        w.writeIntLE(mainResourceIndex)
        for ((i, ident) in idents.withIndex()) {
            w.writeIntLE(ident.bodySize)
            w.writeByte(ident.type)
            w.writeByte(ident.flags)
            w.writeShortLE(ident.padding)
            w.writeIntLE(ident.subTypeAndRef)
            w.writeIntLE(ident.id)
            w.writeIntLE(ident.locale.toInt())
        }
        for (d in dependencies) w.writeZeroTerminated(d)
        for (d in includes) w.writeZeroTerminated(d)
        for (loc in locs) {
            w.writeIntLE(loc.uniqueKey)
            w.writeIntLE(loc.packedOffset)
            w.writeIntLE(loc.sizeInArchive)
            w.writeIntLE(loc.decompressionOffset)
        }
        return w.bytes()
    }

    companion object {
        private const val PATCH3_ARCHIVE_ID = 69

        fun open(nameHash: Long, locale: Long, data: ByteArray): Tr2013ResourceCollection {
            val r = ByteReader(data)
            val c = Tr2013ResourceCollection(nameHash, locale)
            c.version = r.readInt32()
            if (c.version != 22) throw IOException("Only version 22 .drm files are supported")
            c.includeLength = r.readInt32()
            c.dependenciesLength = r.readInt32()
            c.paddingLength = r.readInt32()
            c.sizeField = r.readInt32()
            c.flags = r.readInt32()
            val numResources = r.readInt32()
            c.mainResourceIndex = r.readInt32()
            repeat(numResources) {
                val bodySize = r.readInt32()
                val type = r.readByte()
                val flags = r.readByte()
                val padding = r.readByte() or (r.readByte() shl 8)
                val subRef = r.readInt32()
                val id = r.readInt32()
                val loc = r.readUInt32()
                c.idents.add(Identification(bodySize, type, flags, padding, subRef, id, loc))
            }
            val depEnd = r.pos + c.dependenciesLength
            while (r.pos < depEnd) c.dependencies.add(r.readZeroTerminated())
            val incEnd = r.pos + c.includeLength
            while (r.pos < incEnd) c.includes.add(r.readZeroTerminated())
            repeat(numResources) {
                c.locs.add(Location(r.readInt32(), r.readInt32(), r.readInt32(), r.readInt32()))
            }
            return c
        }

        fun adjustResourceKey(archiveId: Int, key: ResourceKey, add: Boolean): ResourceKey {
            if (archiveId != PATCH3_ARCHIVE_ID) return key
            val delta = if (add) 1 else -1
            return when (key.type) {
                ResourceType.Material, ResourceType.Model, ResourceType.Texture,
                ResourceType.ShaderLib, ResourceType.Dtp, ResourceType.Script ->
                    key.copy(id = key.id + delta * 400000)
                ResourceType.GlobalContentReference -> key.copy(id = key.id + delta * 40000)
                else -> key
            }
        }
    }
}

// ---------------- Archive set ----------------

class ArchiveSet(
    val folderPath: String,
    includeGame: Boolean,
    includeMods: Boolean,
) {
    private val archives = LinkedHashMap<Pair<Int, Int>, Archive>()
    private val duplicateArchives = ArrayList<Archive>()
    private val fileMap = HashMap<ArchiveFileKey, ArchiveFileDescriptor>()

    val allArchives: Collection<Archive> get() = archives.values
    val duplicateList: Collection<Archive> get() = duplicateArchives
    val files: Collection<ArchiveFileDescriptor> get() = fileMap.values

    val activeFlattenedIdentity: ArchiveIdentity?
        get() {
            val japanese = isJapaneseLocale() && File(folderPath, "jcontent.000.tiger").exists()
            return if (japanese) ArchiveIdentity(66, "jcontent.000.tiger") else ArchiveIdentity(67, "patch2.000.tiger")
        }

    init {
        ensureFlattenedBackup()
        val metaDatas = HashMap<Int, ArchiveMetaData>()
        val dir = File(folderPath)
        dir.listFiles()?.forEach { f ->
            val n = f.name
            if (n.endsWith(".nfo") || n.endsWith(".nfo.disabled")) {
                val md = ArchiveMetaData.load(f.absolutePath)
                metaDatas[md.dlcIndex] = md
            }
        }
        val tigerFiles = ArrayList<File>()
        dir.walkTopDown().forEach { if (it.isFile && it.name.endsWith(".000.tiger")) tigerFiles.add(it) }
        for (f in tigerFiles) {
            val archivePath = f.absolutePath
            if (!shouldLoad(archivePath, includeGame, includeMods)) continue
            val id = RandomAccessFile(f, "r").use { raf ->
                val h = raf.readFullyAt(0, 20)
                h.i32(16)
            }
            val meta = metaDatas[id]
            loadArchive(archivePath, meta)
        }
        for (a in sortedArchives()) {
            for (f in a.fileList) fileMap[f.key()] = f
        }
    }

    private fun isJapaneseLocale(): Boolean = Locale.getDefault().language == "ja"

    private fun ensureFlattenedBackup() {
        val ident = activeFlattenedIdentity ?: return
        val archiveFile = File(folderPath, ident.fileName)
        val backup = File(folderPath, ORIGINAL_GAME_ARCHIVE_PREFIX + ident.fileName)
        if (archiveFile.exists() && !backup.exists()) {
            archiveFile.copyTo(backup, overwrite = false)
        }
    }

    private fun shouldLoad(archivePath: String, includeGame: Boolean, includeMods: Boolean): Boolean {
        val name = File(archivePath).name
        if (name.startsWith(MOD_ARCHIVE_PREFIX)) {
            if (!includeMods) return false
        } else if (!includeGame) return false

        if (name.startsWith(ORIGINAL_GAME_ARCHIVE_PREFIX)) {
            val sub = name.substring(ORIGINAL_GAME_ARCHIVE_PREFIX.length)
            if (sub != activeFlattenedIdentity?.fileName) return false
        }
        if (allFlattenedIdentities().any { it.fileName == name }) return false
        return true
    }

    private fun allFlattenedIdentities(): List<ArchiveIdentity> =
        listOf(ArchiveIdentity(66, "jcontent.000.tiger"), ArchiveIdentity(67, "patch2.000.tiger"))

    private fun loadArchive(path: String, meta: ArchiveMetaData?) {
        val archive = Archive.open(path, meta, meta != null)
        val key = archive.id to archive.subId
        if (!archives.containsKey(key)) archives[key] = archive else duplicateArchives.add(archive)
    }

    fun getArchive(id: Int, subId: Int): Archive? = archives[id to subId]

    fun sortedArchives(): List<Archive> {
        val base = archives.values.filter { it.metaData?.enabled == true }.toMutableList()
        base.sortWith(Comparator { a, b ->
            val am = a.metaData; val bm = b.metaData
            if (am == null || bm == null) return@Comparator 0
            var c = am.version.compareTo(bm.version)
            if (c != 0) return@Comparator c
            c = bm.required.compareTo(am.required)
            if (c != 0) return@Comparator c
            c = am.packageId.compareTo(bm.packageId)
            if (c != 0) return@Comparator c
            c = am.chunk.compareTo(bm.chunk)
            if (c != 0) return@Comparator c
            a.subId.compareTo(b.subId)
        })
        // TR2013: game archives have id <= 67 and come first, sorted by id.
        val game = archives.values.filter { it.id <= 67 }.sortedBy { it.id }
        return game + base
    }

    fun createFlattenedModArchive(maxFiles: Int): Archive {
        val ident = activeFlattenedIdentity ?: throw IllegalStateException()
        return Archive.create(File(folderPath, ident.fileName).absolutePath, ident.id, 0, null, maxFiles)
    }

    fun createModArchives(modName: String, maxFilesByLocale: Map<Long, Int>): Map<Long, Archive> {
        var simplified = modName.replace(Regex("[^-.\\w]"), "_").lowercase(Locale.ROOT)
        simplified = simplified.replace(Regex("__+"), "_").trim('_')
        val gameId = archives.values.mapNotNull { it.metaData?.gameId }.firstOrNull { it > 0 } ?: 0
        val version = (archives.values.maxOfOrNull { it.metaData?.version ?: 0 } ?: 0) + 1
        val id = (archives.values.maxOfOrNull { it.id } ?: 0) + 1
        val steamId = archives.values.flatMap { it.metaData?.customEntries ?: emptyList() }.firstOrNull { it.startsWith("steamID:") }
        val nfoPath = File(folderPath, "$MOD_ARCHIVE_PREFIX$simplified.000.000.nfo").absolutePath
        val meta = ArchiveMetaData.create(nfoPath, gameId, version, id, id)
        if (steamId != null) meta.customEntries.add(steamId)
        meta.customEntries.add("mod:$modName")
        meta.save()

        val result = LinkedHashMap<Long, Archive>()
        val grouped = maxFilesByLocale.keys.groupBy { makeLocaleSuffix(it) }
        var subId = 0
        for ((suffix, locales) in grouped) {
            val archiveName = "$MOD_ARCHIVE_PREFIX$simplified.000$suffix.000.tiger"
            val maxFiles = locales.sumOf { maxFilesByLocale[it] ?: 0 }
            val archive = Archive.create(File(folderPath, archiveName).absolutePath, id, subId, meta, maxFiles)
            subId++
            for (locale in locales) result[locale] = archive
        }
        return result
    }

    private fun makeLocaleSuffix(locale: Long): String {
        val lang = Tr2013GameInfo.localeToLanguageName(locale)
        return if (lang != null) "_$lang" else ""
    }

    fun addArchive(archive: Archive, gameCache: ResourceUsageCache, progress: ((Float) -> Unit)? = null) {
        archives[archive.id to archive.subId] = archive
        updateResourceDescriptors(gameCache, progress)
    }

    fun enable(id: Int, gameCache: ResourceUsageCache, progress: ((Float) -> Unit)? = null) {
        try {
            val a = archives[id to 0] ?: return
            if (a.metaData == null || a.metaData.enabled) return
            a.metaData.enabled = true
            updateResourceDescriptors(gameCache, progress)
        } finally {
            closeStreams()
        }
    }

    fun disable(id: Int, gameCache: ResourceUsageCache, progress: ((Float) -> Unit)? = null) {
        try {
            val a = archives[id to 0] ?: return
            if (a.metaData == null || !a.metaData.enabled) return
            a.metaData.enabled = false
            updateResourceDescriptors(gameCache, progress)
        } finally {
            closeStreams()
        }
    }

    fun delete(id: Int, gameCache: ResourceUsageCache, progress: ((Float) -> Unit)? = null) {
        disable(id, gameCache, progress)
        val toRemove = archives.values.filter { it.id == id } + duplicateArchives.filter { it.id == id }
        for (a in toRemove) {
            a.delete()
            a.closeStreams()
            duplicateArchives.remove(a)
            archives.remove(a.id to a.subId)
        }
    }

    private fun updateResourceDescriptors(gameCache: ResourceUsageCache, progress: ((Float) -> Unit)?) {
        val sorted = sortedArchives()
        val firstMod = sorted.indexOfFirst { it.modName != null }.let { if (it < 0) sorted.size else it }
        fileMap.clear()
        for (i in 0 until firstMod) for (f in sorted[i].fileList) fileMap[f.key()] = f
        var total = 0
        for (i in firstMod until sorted.size) total += sorted[i].fileList.size
        var updated = 0
        val cache = ResourceUsageCache(gameCache)
        val archiveIds = sorted.map { it.id }.toHashSet()
        val modResources = HashMap<ResourceDescriptor, ResourceDescriptor>()
        for (i in firstMod until sorted.size) {
            val archive = sorted[i]
            for (file in archive.fileList) {
                updated++
                progress?.invoke(updated.toFloat() / maxOf(total, 1))
                val collection = archive.getResourceCollection(file)
                if (collection == null) {
                    fileMap[file.key()] = file
                    continue
                }
                var changes = false
                for (idx in collection.resources.indices) {
                    val resource = collection.resources[idx]
                    if (resource.archiveId == archive.id && resource.archiveSubId == archive.subId) {
                        cache.addResource(this, collection, idx)
                        modResources[resource] = resource
                    } else {
                        val modResource = modResources[resource]
                        if (modResource != null && (resource.archiveId != modResource.archiveId || resource.archiveSubId != modResource.archiveSubId)) {
                            collection.set(idx, modResource)
                            changes = true
                        } else if (!archiveIds.contains(resource.archiveId)) {
                            var gameResource = cache.getResourceDescriptor(this, resource.key())
                            if (gameResource == null) {
                                val first = sorted.first()
                                gameResource = ResourceDescriptor(
                                    resource.type, resource.subType, resource.id, resource.locale,
                                    first.id, first.subId, 0, 0, 0, 0, 0, 0
                                )
                                gameResource.enabled = false
                            }
                            collection.set(idx, gameResource)
                            changes = true
                        }
                    }
                }
                if (changes) archive.writeFileBytes(file, collection.write())
                fileMap[file.key()] = file
            }
        }
    }

    fun getFile(key: ArchiveFileKey): ArchiveFileDescriptor? = fileMap[key]
    fun getFile(nameHash: Long, locale: Long = NO_LOCALE): ArchiveFileDescriptor? = fileMap[ArchiveFileKey(nameHash, locale)]
    fun getFile(name: String, locale: Long = NO_LOCALE): ArchiveFileDescriptor? =
        getFile(CdcHash.calculate(name, true), locale)

    fun getResourceCollection(file: ArchiveFileDescriptor): Tr2013ResourceCollection? =
        archives[file.archiveId to file.archiveSubId]?.getResourceCollection(file)

    fun getResourceCollection(nameHash: Long, locale: Long = NO_LOCALE): Tr2013ResourceCollection? =
        getFile(nameHash, locale)?.let { getResourceCollection(it) }

    fun getResourceCollection(name: String, locale: Long = NO_LOCALE): Tr2013ResourceCollection? =
        getFile(name, locale)?.let { getResourceCollection(it) }

    fun openFile(file: ArchiveFileDescriptor): InputStream =
        archives[file.archiveId to file.archiveSubId]!!.openFile(file)

    fun openResource(resource: ResourceDescriptor): InputStream =
        archives[resource.archiveId to resource.archiveSubId]!!.openResource(resource)

    fun tryOpenResource(resource: ResourceDescriptor): InputStream? =
        archives[resource.archiveId to resource.archiveSubId]?.openResource(resource)

    fun closeStreams() {
        archives.values.forEach { it.closeStreams() }
        duplicateArchives.forEach { it.closeStreams() }
    }

    fun dispose() {
        closeStreams()
        archives.clear()
        duplicateArchives.clear()
    }

    companion object {
        const val MOD_ARCHIVE_PREFIX = "bigfile._mod."
        const val ORIGINAL_GAME_ARCHIVE_PREFIX = "bigfile._orig."
    }
}

data class ArchiveIdentity(val id: Int, val fileName: String)
