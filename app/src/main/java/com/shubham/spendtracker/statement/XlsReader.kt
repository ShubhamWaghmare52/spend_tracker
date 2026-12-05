package com.shubham.spendtracker.statement

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The cells of a spreadsheet's first sheet: text as String, numbers as Double, by row then column. */
class XlsSheet(val rows: Map<Int, Map<Int, Any>>) {
    fun text(row: Int, col: Int): String? = when (val v = rows[row]?.get(col)) {
        null -> null
        is Double -> if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    fun number(row: Int, col: Int): Double? = when (val v = rows[row]?.get(col)) {
        is Double -> v
        is String -> v.replace(",", "").trim().toDoubleOrNull()
        else -> null
    }

    val lastRow: Int get() = rows.keys.maxOrNull() ?: -1
}

/**
 * Reads the first sheet of an Excel 97–2003 `.xls` file (BIFF8 inside an OLE2 compound file), the format
 * banks' net banking exports use. Only cell values: no formatting, formulas' cached results only.
 * Written for this instead of Apache POI, which adds megabytes and isn't built for Android.
 */
object XlsReader {
    class NotXls(message: String) : IllegalArgumentException(message)

    fun read(bytes: ByteArray): XlsSheet = readBiff(workbookStream(bytes))

    // ---- OLE2 compound file ----

    private val OLE_SIGNATURE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())
    private const val END_OF_CHAIN = -2
    private const val FREE = -1

    private fun workbookStream(file: ByteArray): ByteArray {
        if (file.size < 512 || !OLE_SIGNATURE.indices.all { file[it] == OLE_SIGNATURE[it] }) throw NotXls("Not an Excel 97–2003 file")
        val h = le(file)
        val sectorSize = 1 shl h.getShort(30).toInt()
        val miniSectorSize = 1 shl h.getShort(32).toInt()
        val dirStart = h.getInt(48)
        val miniCutoff = h.getInt(56)
        val miniFatStart = h.getInt(60)
        var difatNext = h.getInt(68)
        val difatCount = h.getInt(72)

        fun sectorOffset(s: Int) = 512 + s.toLong() * sectorSize
        fun sector(s: Int): ByteBuffer {
            val off = sectorOffset(s)
            if (s < 0 || off + sectorSize > file.size) throw NotXls("The file is cut short")
            return ByteBuffer.wrap(file, off.toInt(), sectorSize).slice().order(ByteOrder.LITTLE_ENDIAN)
        }

        // The FAT's own sectors: 109 listed in the header, the rest in DIFAT sectors.
        val fatSectors = mutableListOf<Int>()
        for (i in 0 until 109) h.getInt(76 + i * 4).takeIf { it >= 0 }?.let(fatSectors::add)
        repeat(difatCount) {
            if (difatNext < 0) return@repeat
            val d = sector(difatNext)
            val per = sectorSize / 4 - 1
            for (i in 0 until per) d.getInt(i * 4).takeIf { it >= 0 }?.let(fatSectors::add)
            difatNext = d.getInt(per * 4)
        }
        val fat = IntArray(fatSectors.size * sectorSize / 4)
        fatSectors.forEachIndexed { i, s -> val b = sector(s); for (j in 0 until sectorSize / 4) fat[i * sectorSize / 4 + j] = b.getInt(j * 4) }

        fun chain(start: Int, table: IntArray): List<Int> {
            val out = mutableListOf<Int>()
            var s = start
            while (s >= 0 && s != END_OF_CHAIN && s != FREE) {
                if (s >= table.size || out.size > table.size) throw NotXls("The file is damaged")
                out += s
                s = table[s]
            }
            return out
        }

        fun readChain(start: Int, size: Long? = null): ByteArray {
            val sectors = chain(start, fat)
            val all = ByteArray(sectors.size * sectorSize)
            sectors.forEachIndexed { i, s -> System.arraycopy(file, sectorOffset(s).toInt(), all, i * sectorSize, sectorSize) }
            return if (size != null && size <= all.size) all.copyOf(size.toInt()) else all
        }

        // Directory: 128-byte entries; the root entry (0) holds the mini stream.
        val dir = le(readChain(dirStart))
        data class Entry(val name: String, val type: Int, val start: Int, val size: Long)
        val entries = (0 until dir.capacity() / 128).map { i ->
            val base = i * 128
            val nameLen = (dir.getShort(base + 64).toInt() and 0xFFFF).coerceIn(0, 64)
            val name = String(CharArray(maxOf(0, nameLen / 2 - 1)) { dir.getChar(base + it * 2) })
            Entry(name, dir.get(base + 66).toInt(), dir.getInt(base + 116), dir.getInt(base + 120).toLong() and 0xFFFFFFFFL)
        }
        val book = entries.firstOrNull { it.type == 2 && (it.name.equals("Workbook", true) || it.name.equals("Book", true)) }
            ?: throw NotXls("No workbook inside the file")

        if (book.size >= miniCutoff) return readChain(book.start, book.size)

        // Small workbooks live in the mini stream, addressed by the mini FAT.
        val root = entries.first { it.type == 5 }
        val miniStream = readChain(root.start, root.size)
        val miniFatBytes = le(readChain(miniFatStart))
        val miniFat = IntArray(miniFatBytes.capacity() / 4) { miniFatBytes.getInt(it * 4) }
        val out = ByteArray(book.size.toInt())
        var written = 0
        for (s in chain(book.start, miniFat)) {
            val n = minOf(miniSectorSize, out.size - written)
            if (n <= 0) break
            System.arraycopy(miniStream, s * miniSectorSize, out, written, n)
            written += n
        }
        return out
    }

    // ---- BIFF8 records ----

    private const val BOF = 0x0809
    private const val EOF = 0x000A
    private const val FILEPASS = 0x002F
    private const val SST = 0x00FC
    private const val CONTINUE = 0x003C
    private const val LABELSST = 0x00FD
    private const val LABEL = 0x0204
    private const val NUMBER = 0x0203
    private const val RK = 0x027E
    private const val MULRK = 0x00BD
    private const val FORMULA = 0x0006
    private const val STRING = 0x0207

    private fun readBiff(stream: ByteArray): XlsSheet {
        val b = le(stream)
        data class Rec(val type: Int, val data: ByteBuffer)
        val records = mutableListOf<Rec>()
        var p = 0
        while (p + 4 <= stream.size) {
            val type = b.getShort(p).toInt() and 0xFFFF
            val len = b.getShort(p + 2).toInt() and 0xFFFF
            if (p + 4 + len > stream.size) break
            records += Rec(type, ByteBuffer.wrap(stream, p + 4, len).slice().order(ByteOrder.LITTLE_ENDIAN))
            p += 4 + len
        }
        if (records.firstOrNull()?.type != BOF) throw NotXls("Not an Excel 97–2003 file")

        var sst: List<String> = emptyList()
        val cells = sortedMapOf<Int, MutableMap<Int, Any>>()
        fun put(r: Int, c: Int, v: Any) { cells.getOrPut(r) { sortedMapOf() }[c] = v }

        var substream = 0 // 1 = workbook globals, 2 = first sheet
        var pendingString: Pair<Int, Int>? = null
        var i = 0
        while (i < records.size) {
            val (type, d) = records[i]
            when (type) {
                BOF -> substream++
                EOF -> if (substream >= 2) break
                FILEPASS -> throw NotXls("The file is password-protected. Download it again without a password.")
                SST -> if (substream == 1) {
                    val parts = mutableListOf(d)
                    while (i + 1 < records.size && records[i + 1].type == CONTINUE) parts += records[++i].data
                    sst = readSst(parts)
                }
                LABELSST -> if (substream == 2) {
                    val idx = d.getInt(6)
                    put(d.u16(0), d.u16(2), sst.getOrElse(idx) { "" })
                }
                LABEL -> if (substream == 2) put(d.u16(0), d.u16(2), Segments(listOf(d), 6).unicodeString())
                NUMBER -> if (substream == 2) put(d.u16(0), d.u16(2), d.getDouble(6))
                RK -> if (substream == 2) put(d.u16(0), d.u16(2), rk(d.getInt(6)))
                MULRK -> if (substream == 2) {
                    val row = d.u16(0)
                    val first = d.u16(2)
                    val count = (d.capacity() - 6) / 6
                    for (k in 0 until count) put(row, first + k, rk(d.getInt(4 + k * 6 + 2)))
                }
                FORMULA -> if (substream == 2) {
                    val row = d.u16(0)
                    val col = d.u16(2)
                    val special = d.u16(12) == 0xFFFF
                    when {
                        !special -> put(row, col, d.getDouble(6))
                        d.get(6).toInt() == 0 -> pendingString = row to col // text result follows in a STRING record
                    }
                }
                STRING -> pendingString?.let { (r, c) ->
                    put(r, c, Segments(listOf(d), 0).unicodeString())
                    pendingString = null
                }
            }
            i++
        }
        return XlsSheet(cells)
    }

    /** RK: a compressed number, an integer or the top 30 bits of a double, optionally ÷100. */
    private fun rk(v: Int): Double {
        val n = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 1 != 0) n / 100 else n
    }

    private fun readSst(parts: List<ByteBuffer>): List<String> {
        val s = Segments(parts, 0)
        s.int() // total
        val unique = s.int()
        return List(unique.coerceAtLeast(0)) { if (s.atEnd()) "" else s.unicodeString() }
    }

    /**
     * Bytes of a record and its CONTINUE records read as one. When a string's characters run into the
     * next CONTINUE, that record starts with a fresh flags byte saying whether they're 8- or 16-bit.
     */
    private class Segments(private val parts: List<ByteBuffer>, start: Int) {
        private var seg = 0
        private var pos = start

        fun atEnd(): Boolean {
            while (seg < parts.size && pos >= parts[seg].capacity()) { seg++; pos = 0 }
            return seg >= parts.size
        }

        private fun ensure() { if (atEnd()) throw NotXls("The file is damaged") }
        fun byte(): Int { ensure(); return parts[seg].get(pos++).toInt() and 0xFF }
        fun short(): Int = byte() or (byte() shl 8)
        fun int(): Int = short() or (short() shl 16)
        fun skip(n: Long) { repeat(n.toInt()) { byte() } }

        fun unicodeString(): String {
            val count = short()
            val flags = byte()
            var wide = flags and 1 != 0
            val runs = if (flags and 8 != 0) short() else 0
            val ext = if (flags and 4 != 0) int().toLong() and 0xFFFFFFFFL else 0L
            val sb = StringBuilder(count)
            while (sb.length < count) {
                if (pos >= parts[seg].capacity()) {
                    // Characters continue in the next record, after a new flags byte.
                    seg++; pos = 0
                    ensure()
                    wide = byte() and 1 != 0
                }
                sb.append(if (wide) short().toChar() else byte().toChar())
            }
            skip(runs * 4L + ext)
            return sb.toString()
        }
    }

    private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF
    private fun le(a: ByteArray) = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN)
    private fun le(b: ByteBuffer) = b.order(ByteOrder.LITTLE_ENDIAN)
}
