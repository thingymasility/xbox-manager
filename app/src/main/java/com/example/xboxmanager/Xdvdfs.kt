package com.example.xboxmanager

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

abstract class DiscImage {
    abstract fun read(pos: Long, buf: ByteArray, off: Int, len: Int)
    abstract fun close()
}

class IsoImage(file: File) : DiscImage() {
    private val raf = RandomAccessFile(file, "r")

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) {
        raf.seek(pos)
        raf.readFully(buf, off, len)
    }

    override fun close() {
        raf.close()
    }
}

class GodImage(private val dataDir: File) : DiscImage() {
    private val parts = HashMap<Int, RandomAccessFile>()

    private fun part(i: Int): RandomAccessFile =
        parts.getOrPut(i) { RandomAccessFile(File(dataDir, "Data%04d".format(i)), "r") }

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int) {
        var p = pos
        var o = off
        var left = len
        while (left > 0) {
            val block = p / 4096L
            val inBlock = (p % 4096L).toInt()
            val partIdx = (block / 41412L).toInt()
            val r = block % 41412L
            val sub = r / 204L
            val blk = r % 204L
            val fileOff = 4096L + sub * (205L * 4096L) + 4096L + blk * 4096L + inBlock
            val avail = ((204L - blk) * 4096L - inBlock).toInt()
            val n = minOf(left, avail)
            val f = part(partIdx)
            f.seek(fileOff)
            f.readFully(buf, o, n)
            p += n
            o += n
            left -= n
        }
    }

    override fun close() {
        parts.values.forEach {
            try { it.close() } catch (e: Exception) { }
        }
    }
}

class XdvdfsExtractor(
    private val img: DiscImage,
    private val total: Long,
    private val onStatus: (String) -> Unit
) {
    private val magic = "MICROSOFT*XBOX*MEDIA".toByteArray(Charsets.ISO_8859_1)
    private val offsets = longArrayOf(0L, 0x0FD90000L, 0x02080000L, 0x18300000L, 0x89D80000L)
    private var base = 0L
    private var done = 0L

    private fun mb(b: Long) = "%.1f MB".format(b / 1048576.0)

    fun run(outDir: File) {
        try {
            val head = ByteArray(0x20)
            var found = false
            for (o in offsets) {
                try {
                    img.read(o + 0x10000L, head, 0, head.size)
                } catch (e: Exception) {
                    continue
                }
                if (head.copyOfRange(0, magic.size).contentEquals(magic)) {
                    base = o
                    found = true
                    break
                }
            }
            if (!found) throw Exception("Not a valid Xbox 360 ISO/GOD (volume descriptor not found)")
            val bb = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val rootSector = bb.getInt(0x14).toLong() and 0xFFFFFFFFL
            val rootSize = bb.getInt(0x18).toLong() and 0xFFFFFFFFL
            walkDir(rootSector, rootSize.toInt(), outDir)
        } finally {
            img.close()
        }
    }

    private fun walkDir(sector: Long, size: Int, outDir: File) {
        outDir.mkdirs()
        if (size <= 0) return
        val table = ByteArray(size)
        img.read(base + sector * 2048L, table, 0, size)
        val bb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        visit(table, bb, 0, outDir)
    }

    private fun visit(table: ByteArray, bb: ByteBuffer, off: Int, outDir: File) {
        if (off < 0 || off + 14 > table.size) return
        val left = bb.getShort(off).toInt() and 0xFFFF
        if (left == 0xFFFF) return
        val right = bb.getShort(off + 2).toInt() and 0xFFFF
        val start = bb.getInt(off + 4).toLong() and 0xFFFFFFFFL
        val length = bb.getInt(off + 8).toLong() and 0xFFFFFFFFL
        val attr = table[off + 12].toInt() and 0xFF
        val nlen = table[off + 13].toInt() and 0xFF
        if (off + 14 + nlen > table.size) return
        val name = String(table, off + 14, nlen, Charsets.ISO_8859_1)
            .replace('/', '_').replace('\\', '_')

        if (left != 0) visit(table, bb, left * 4, outDir)

        if (name.isNotEmpty() && name != "." && name != "..") {
            val target = File(outDir, name)
            if ((attr and 0x10) != 0) {
                walkDir(start, length.toInt(), target)
            } else {
                copyFile(base + start * 2048L, length, target)
            }
        }

        if (right != 0) visit(table, bb, right * 4, outDir)
    }

    private fun copyFile(pos: Long, length: Long, target: File) {
        target.parentFile?.mkdirs()
        val buf = ByteArray(1 shl 20)
        var p = pos
        var left = length
        FileOutputStream(target).use { out ->
            while (left > 0) {
                val n = minOf(left, buf.size.toLong()).toInt()
                img.read(p, buf, 0, n)
                out.write(buf, 0, n)
                p += n
                left -= n
                done += n
                onStatus("Extracting ${target.name}\n${mb(done)} / ${mb(total)}")
            }
        }
    }
}
