package com.orion.emu.mods.tr

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.GZIPInputStream

const val NO_LOCALE: Long = -1L

object ResourceType {
    const val Unknown = 0
    const val Empty = 1
    const val Animation = 2
    const val SpeedTree = 3
    const val BlendShapeDriver = 4
    const val Texture = 5
    const val SoundBank = 6
    const val Dtp = 7
    const val Script = 8
    const val ShaderLib = 9
    const val Material = 10
    const val GlobalContentReference = 11
    const val Model = 12
    const val CollisionModel = 13
    const val ObjectReference = 14
    const val AnimationLib = 15
    const val Biome = 16
    const val LocalString = 17
    const val Max = 18
}

object ResourceSubType {
    const val Texture = 5
    const val Model = 26
    const val ModelData = 27
    const val ShResource = 116
    const val CubeLut = 117
    const val Level = 9998
    const val StreamLayer = 9999
}

data class ResourceKey(
    val type: Int,
    val subType: Int,
    val id: Int,
    val locale: Long,
) {
    constructor(type: Int, id: Int) : this(type, 0, id, NO_LOCALE)
    constructor(type: Int, subType: Int, id: Int) : this(type, subType, id, NO_LOCALE)

    override fun equals(other: Any?): Boolean =
        other is ResourceKey && other.type == type && other.id == id && other.locale == locale

    override fun hashCode(): Int = type or (id shl 8)

    override fun toString(): String =
        if (locale == NO_LOCALE) "$type:$id" else "$type:$id:${String.format(Locale.ROOT, "%016X", locale)}"
}

data class ArchiveFileKey(val nameHash: Long, val locale: Long) : Comparable<ArchiveFileKey> {
    override fun compareTo(other: ArchiveFileKey): Int {
        val c = java.lang.Long.compareUnsigned(nameHash, other.nameHash)
        return if (c != 0) c else java.lang.Long.compareUnsigned(locale, other.locale)
    }

    override fun toString(): String = String.format(Locale.ROOT, "%016X:%016X", nameHash, locale)
}

open class ArchiveBlobDescriptor(
    val archiveId: Int,
    val archiveSubId: Int,
    val archivePart: Int,
    val offset: Long,
    val length: Long,
) {
    override fun equals(other: Any?): Boolean =
        other is ArchiveBlobDescriptor &&
            archiveId == other.archiveId && archiveSubId == other.archiveSubId &&
            archivePart == other.archivePart && offset == other.offset && length == other.length

    override fun hashCode(): Int {
        var h = archiveId
        h = h * 397 xor archiveSubId
        h = h * 397 xor archivePart
        h = h * 397 xor offset.hashCode()
        h = h * 397 xor length.hashCode()
        return h
    }
}

class ArchiveFileDescriptor(
    val nameHash: Long,
    val locale: Long,
    archiveId: Int,
    archiveSubId: Int,
    archivePart: Int,
    offset: Long,
    length: Long,
) : ArchiveBlobDescriptor(archiveId, archiveSubId, archivePart, offset, length) {
    fun key(): ArchiveFileKey = ArchiveFileKey(nameHash, locale)
}

class ResourceDescriptor(
    val type: Int,
    val subType: Int,
    val id: Int,
    val locale: Long,
    archiveId: Int,
    archiveSubId: Int,
    archivePart: Int,
    offset: Long,
    length: Long,
    val decompressionOffset: Long,
    val refDefinitionsSize: Int?,
    val bodySize: Long,
) : ArchiveBlobDescriptor(archiveId, archiveSubId, archivePart, offset, length) {
    var enabled: Boolean = true

    fun key(): ResourceKey = ResourceKey(type, subType, id, locale)

    override fun toString(): String =
        "${key()} -> Archive $archiveId:$archiveSubId:$archivePart, Offset ${offset.toString(16)}, OffsetInBatch ${decompressionOffset.toString(16)}"
}

data class Language(val locale: Long, val code: String, val name: String)

object Tr2013GameInfo {
    const val ARCHIVE_PLATFORM = "pc-w"
    const val LOCALE_PLATFORM_MASK = 0x80000000L
    const val POINTER_SIZE = 4
    val EXE_NAMES = listOf("TombRaider.exe", "gamelaunchhelper.exe")

    private const val LANG_BASE = -61184L
    val LANGUAGES = listOf(
        Language(LANG_BASE or 1L, "en", "ENGLISH"),
        Language(LANG_BASE or 2L, "fr", "FRENCH"),
        Language(LANG_BASE or 4L, "de", "GERMAN"),
        Language(LANG_BASE or 8L, "it", "ITALIAN"),
        Language(LANG_BASE or 0x10L, "es", "IBERSPANISH"),
        Language(LANG_BASE or 0x20L, "ja", "JAPANESE"),
        Language(LANG_BASE or 0x40L, "pt", "PORTUGUESE"),
        Language(LANG_BASE or 0x80L, "pl", "POLISH"),
        Language(LANG_BASE or 0x200L, "ru", "RUSSIAN"),
        Language(LANG_BASE or 0x400L, "cs", "CZECH"),
        Language(LANG_BASE or 0x800L, "nl", "DUTCH"),
        Language(LANG_BASE or 0x2000L, "ar", "ARABIC"),
        Language(LANG_BASE or 0x4000L, "ko", "KOREAN"),
        Language(LANG_BASE or 0x8000L, "zhhant", "CHINESE"),
    )

    fun localeToLanguageCode(locale: Long): String =
        LANGUAGES.firstOrNull { it.locale == locale }?.code ?: String.format(Locale.ROOT, "%016X", locale)

    fun localeToLanguageName(locale: Long): String? = LANGUAGES.firstOrNull { it.locale == locale }?.name

    fun languageCodeToLocale(code: String): Long? {
        if (code.length == 16) {
            return code.toULongOrNull(16)?.toLong()
        }
        return LANGUAGES.firstOrNull { it.code == code }?.locale
    }
}

object CdcHash {
    private var lookupTable: Map<Long, String>? = null
    private var listLines: List<String>? = null

    fun load(open: () -> InputStream?) {
        if (lookupTable != null) return
        val lines = ArrayList<String>()
        val table = HashMap<Long, String>()
        open()?.use { raw ->
            val gz = try { GZIPInputStream(raw) } catch (_: Exception) { raw }
            gz.bufferedReader(Charsets.UTF_8).useLines { seq ->
                seq.forEach { line ->
                    if (line.isNotEmpty()) {
                        lines.add(line)
                        table[calculate(line)] = line
                    }
                }
            }
        }
        listLines = lines
        lookupTable = table
    }

    fun calculate(filePath: String, convertPathSeparators: Boolean = false): Long {
        val p = if (convertPathSeparators) filePath.replace('/', '\\') else filePath
        return calculate32(p)
    }

    fun calculate32(str: String): Long {
        var dwHash = 0xFFFFFFFFL
        for (c in str) {
            dwHash = dwHash xor ((c.code.toLong() and 0xFFL) shl 24)
            for (j in 0 until 8) {
                dwHash = if ((dwHash and 0x80000000L) != 0L) {
                    ((dwHash shl 1) and 0xFFFFFFFFL) xor 0x04C11DB7L
                } else {
                    (dwHash shl 1) and 0xFFFFFFFFL
                }
            }
        }
        return dwHash.inv() and 0xFFFFFFFFL
    }

    fun lookup(hash: Long): String? = lookupTable?.get(hash and 0xFFFFFFFFL)
}

object ResourceNaming {
    private val mappings: Map<Pair<Int, Int>, List<String>> = mapOf(
        (ResourceType.Animation to 0) to listOf(".tr9anim"),
        (ResourceType.AnimationLib to 0) to listOf(".tr9animlib"),
        (ResourceType.CollisionModel to 0) to listOf(".tr9cmodel"),
        (ResourceType.Dtp to 0) to listOf(".tr9dtp"),
        (ResourceType.Dtp to ResourceSubType.Level) to listOf(".tr9level"),
        (ResourceType.GlobalContentReference to 0) to listOf(".tr9objectref"),
        (ResourceType.Material to 0) to listOf(".tr9material"),
        (ResourceType.Model to 0) to listOf(".tr9modeldata", ".mesh"),
        (ResourceType.ObjectReference to 0) to listOf(".tr9objectref"),
        (ResourceType.BlendShapeDriver to 0) to listOf(".tr9drivers"),
        (ResourceType.Script to 0) to listOf(".tr9script"),
        (ResourceType.ShaderLib to 0) to listOf(".tr9shaderlib"),
        (ResourceType.SoundBank to 0) to listOf(".tr9sound"),
        (ResourceType.Texture to 0) to listOf(".dds", ".pcd9"),
    )

    private val idRegex = Regex("(?:^|[\\\\/.])(\\d+)\\.\\w+$")

    fun getType(filePath: String): Pair<Int, Int> {
        val ext = extensionOf(filePath).lowercase(Locale.ROOT)
        for ((key, exts) in mappings) {
            if (exts.any { it.equals(ext, true) }) return key
        }
        return ResourceType.Unknown to 0
    }

    fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        val i = name.lastIndexOf('.')
        return if (i >= 0) name.substring(i) else ""
    }

    fun tryGetResourceKey(filePath: String): ResourceKey? {
        val (type, subType) = getType(filePath)
        if (type == ResourceType.Unknown) return null
        var path = filePath.replace('\\', '/')
        var locale: Long? = Tr2013GameInfo.languageCodeToLocale(filePath.substringAfterLast('/').substringBeforeLast('.'))
        if (locale != null) path = path.substringBeforeLast('/')
        val m = idRegex.find(path) ?: return null
        val id = m.groupValues[1].toIntOrNull() ?: return null
        return ResourceKey(type, subType, id, locale ?: NO_LOCALE)
    }

    fun readOriginalFilePath(data: ByteArray, type: Int): String? {
        return when (type) {
            ResourceType.SoundBank -> readSoundOriginalFilePath(data)
            else -> null
        }
    }

    private fun readSoundOriginalFilePath(data: ByteArray): String? {
        if (data.size < 0x42) return null
        val magic = String(data, 0x10, 4, Charsets.US_ASCII)
        if (magic != "FSB4") return null
        val start = 0x10 + 4 + 0x2E
        if (start >= data.size) return null
        var end = start
        while (end < data.size && data[end].toInt() != 0) end++
        return String(data, start, end - start, Charsets.UTF_8)
    }

    fun getExtension(type: Int, subType: Int): String =
        mappings[type to subType]?.firstOrNull()
            ?: mappings[type to 0]?.firstOrNull()
            ?: ".type$type"
}

class ResourceRef(
    val externalResource: ResourceKey? = null,
    var offset: Int = 0,
) {
    val isInternal: Boolean get() = externalResource == null
    val isExternal: Boolean get() = externalResource != null
}

// ---- low level binary helpers ----

fun RandomAccessFile.readFullyAt(offset: Long, length: Int): ByteArray {
    val out = ByteArray(length)
    seek(offset)
    readFully(out)
    return out
}

fun ByteArray.u16(off: Int): Int = (this[off].toInt() and 0xFF) or ((this[off + 1].toInt() and 0xFF) shl 8)
fun ByteArray.i16(off: Int): Int = this[off].toInt() and 0xFF or (this[off + 1].toInt() shl 8)
fun ByteArray.i32(off: Int): Int =
    (this[off].toInt() and 0xFF) or ((this[off + 1].toInt() and 0xFF) shl 8) or
        ((this[off + 2].toInt() and 0xFF) shl 16) or (this[off + 3].toInt() shl 24)

fun ByteArray.u32(off: Int): Long = i32(off).toLong() and 0xFFFFFFFFL
fun ByteArray.i64(off: Int): Long = ByteBuffer.wrap(this, off, 8).order(ByteOrder.LITTLE_ENDIAN).long
fun ByteArray.putI32(off: Int, v: Int) {
    this[off] = (v and 0xFF).toByte()
    this[off + 1] = ((v ushr 8) and 0xFF).toByte()
    this[off + 2] = ((v ushr 16) and 0xFF).toByte()
    this[off + 3] = ((v ushr 24) and 0xFF).toByte()
}
fun ByteArray.putI64(off: Int, v: Long) {
    for (i in 0 until 8) this[off + i] = ((v ushr (i * 8)) and 0xFF).toByte()
}

class ByteWriter {
    val out = ByteArrayOutputStream()
    fun writeByte(v: Int) { out.write(v and 0xFF) }
    fun writeBytes(data: ByteArray) { out.write(data) }
    fun writeShortLE(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
    fun writeIntLE(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF); out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF) }
    fun writeLongLE(v: Long) { for (i in 0 until 8) out.write(((v ushr (i * 8)) and 0xFF).toInt()) }
    fun writeZeros(n: Int) { repeat(n) { out.write(0) } }
    fun align(n: Int) { while (out.size() % n != 0) out.write(0) }
    fun writeZeroTerminated(s: String) { out.write(s.toByteArray(Charsets.UTF_8)); out.write(0) }
    fun size(): Int = out.size()
    fun bytes(): ByteArray = out.toByteArray()
}

class ByteReader(val data: ByteArray, var pos: Int = 0) {
    val size: Int get() = data.size
    fun remaining(): Int = data.size - pos
    fun readByte(): Int { if (pos >= data.size) throw EOFException(); return data[pos++].toInt() and 0xFF }
    fun readUInt32(): Long = data.u32(pos).also { pos += 4 }
    fun readInt32(): Int = data.i32(pos).also { pos += 4 }
    fun readInt64(): Long = data.i64(pos).also { pos += 8 }
    fun readBytes(n: Int): ByteArray {
        if (pos + n > data.size) throw EOFException()
        val b = data.copyOfRange(pos, pos + n); pos += n; return b
    }
    fun skip(n: Int) { pos += n }
    fun readZeroTerminated(): String {
        val start = pos
        while (pos < data.size && data[pos].toInt() != 0) pos++
        val s = String(data, start, pos - start, Charsets.UTF_8)
        if (pos < data.size) pos++
        return s
    }
}

fun InputStream.readAllBytesCompat(): ByteArray = use { it.readBytes() }

fun alignUp(value: Long, alignment: Long): Long {
    if (alignment <= 1) return value
    return (value + alignment - 1) and (alignment - 1).inv()
}
