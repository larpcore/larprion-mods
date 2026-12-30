package com.orion.emu.mods.tr

import java.io.ByteArrayOutputStream
import java.io.IOException

/** Minimal RIFF/WAVE (Wwise .wem) patcher matching TrRebootModTools' sound conversion behavior for mods. */
object WwiseSound {
    private const val RIFF = 0x46464952
    private const val WAVE = 0x45564157
    private const val FMT = 0x20746D66
    private const val CUE = 0x20657563
    private const val LIST = 0x5453494C

    private data class Chunk(val id: Int, val data: ByteArray)

    private fun fourcc(bytes: ByteArray, off: Int): Int = bytes.i32(off)

    private fun parse(data: ByteArray): List<Chunk> {
        if (data.size < 12 || fourcc(data, 0) != RIFF || fourcc(data, 8) != WAVE) {
            throw IOException("Not a valid .wem file")
        }
        val out = ArrayList<Chunk>()
        var pos = 12
        while (pos + 8 <= data.size) {
            val id = fourcc(data, pos)
            val size = data.i32(pos + 4)
            if (size < 0 || pos + 8 + size > data.size) throw IOException("Invalid .wem chunk")
            out.add(Chunk(id, data.copyOfRange(pos + 8, pos + 8 + size)))
            pos += 8 + size
            if (size and 1 != 0 && pos < data.size) pos++
        }
        return out
    }

    private fun write(chunks: List<Chunk>): ByteArray {
        val body = ByteWriter()
        for (c in chunks) {
            body.writeIntLE(c.id)
            body.writeIntLE(c.data.size)
            body.writeBytes(c.data)
            if (c.data.size and 1 != 0) body.writeByte(0)
        }
        val w = ByteWriter()
        w.writeIntLE(RIFF)
        w.writeIntLE(4 + body.size())
        w.writeIntLE(WAVE)
        w.writeBytes(body.bytes())
        return w.bytes()
    }

    fun patch(modData: ByteArray, origData: ByteArray): ByteArray {
        if (modData.isEmpty()) return modData
        val modChunks = parse(modData)
        if (modChunks.any { it.id == CUE }) return modData
        val modFmt = modChunks.firstOrNull { it.id == FMT } ?: return modData
        if (modFmt.data.size < 8) return modData
        val modFreq = modFmt.data.i32(4)
        val origChunks = parse(origData)
        val origFmt = origChunks.firstOrNull { it.id == FMT }
        val origFreq = origFmt?.data?.takeIf { it.size >= 8 }?.i32(4) ?: modFreq

        val insertIdx = modChunks.indexOfFirst { it.id == FMT } + 1
        val result = ArrayList<Chunk>()
        result.addAll(modChunks.subList(0, insertIdx))
        for (c in origChunks) {
            if (c.id == CUE) {
                val cueData = if (modFreq != origFreq) adjustCue(c.data, modFreq, origFreq) else c.data
                result.add(Chunk(CUE, cueData))
            } else if (c.id == LIST) {
                result.add(Chunk(LIST, c.data))
            }
        }
        result.addAll(modChunks.subList(insertIdx, modChunks.size))
        return write(result)
    }

    private fun adjustCue(data: ByteArray, modFreq: Int, origFreq: Int): ByteArray {
        val out = data.copyOf()
        if (out.size < 4) return out
        val numPoints = out.i32(0)
        var off = 4
        repeat(numPoints) {
            if (off + 24 <= out.size) {
                val pos = out.i32(off + 4)
                val newPos = ((pos.toLong() * modFreq) / origFreq).toInt()
                out.putI32(off + 4, newPos)
            }
            off += 24
        }
        return out
    }
}
