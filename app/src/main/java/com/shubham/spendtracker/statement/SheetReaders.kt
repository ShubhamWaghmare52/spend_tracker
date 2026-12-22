package com.shubham.spendtracker.statement

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Opens whatever a bank's net banking hands out as a statement: Excel 97–2003 (.xls), Excel (.xlsx), CSV or
 * tab-separated text, or an HTML table saved with an .xls name (several banks do this). All become an [XlsSheet].
 */
object SheetFile {
    fun read(bytes: ByteArray, password: String? = null): XlsSheet {
        if (bytes.size >= 8 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte()) return XlsReader.read(bytes)
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return XlsxReader.read(bytes)
        if (bytes.size >= 5 && String(bytes, 0, 5, Charsets.ISO_8859_1) == "%PDF-") {
            return PdfReader.read(bytes, password)
        }
        val text = TextDecoding.decode(bytes)
        return if (Regex("""<\s*table""", RegexOption.IGNORE_CASE).containsMatchIn(text.take(200_000))) HtmlTableReader.read(text)
        else CsvReader.read(text)
    }
}

internal object TextDecoding {
    /** UTF-8 (with or without a BOM, or UTF-16 with one); text that isn't valid UTF-8 is read as Windows-1252. */
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        val decoder = Charsets.UTF_8.newDecoder()
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes, start, bytes.size - start)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            String(bytes, start, bytes.size - start, Charset.forName("windows-1252"))
        }
    }
}

/** Comma-, semicolon- or tab-separated text, quoted fields allowed (and line breaks inside them). */
object CsvReader {
    fun read(text: String): XlsSheet {
        val delimiter = guessDelimiter(text)
        val rows = sortedMapOf<Int, Map<Int, Any>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var r = 0
        var i = 0
        fun endField() { row += field.toString(); field.clear() }
        fun endRow() {
            endField()
            val cells = row.withIndex().filter { it.value.isNotBlank() }.associate { it.index to (it.value.trim() as Any) }
            if (cells.isNotEmpty()) rows[r] = cells
            r++
            row = mutableListOf()
        }
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { field.append('"'); i++ }
                ch == '"' && (quoted || field.isBlank()) -> { if (!quoted) field.clear(); quoted = !quoted }
                quoted -> field.append(ch)
                ch == delimiter -> endField()
                ch == '\r' -> {}
                ch == '\n' -> endRow()
                else -> field.append(ch)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        if (rows.isEmpty()) throw NotAStatement("The file is empty")
        return XlsSheet(rows)
    }

    /** The separator that splits the first lines into the most columns, outside quotes. */
    private fun guessDelimiter(text: String): Char {
        val sample = text.lineSequence().take(60).toList()
        return listOf(',', ';', '\t', '|').maxBy { d ->
            sample.sumOf { line -> var q = false; line.count { c -> if (c == '"') q = !q; !q && c == d } }
        }
    }
}

/** The first worksheet of an Office Open XML workbook (.xlsx): a zip of XML files. */
object XlsxReader {
    private const val MAX_ENTRY = 64L * 1024 * 1024

    fun read(bytes: ByteArray): XlsSheet {
        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.removePrefix("/")
                if (name.startsWith("xl/") && (name.endsWith(".xml") || name.endsWith(".rels"))) {
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_ENTRY) throw NotAStatement("The file is too big to be a statement")
                        out.write(buf, 0, n)
                    }
                    entries[name] = out.toByteArray()
                }
            }
        }
        if ("xl/workbook.xml" !in entries) throw NotAStatement("Not an Excel file")
        val strings = entries["xl/sharedStrings.xml"]?.let(::sharedStrings) ?: emptyList()
        val sheetPath = firstSheetPath(entries) ?: throw NotAStatement("The workbook has no sheets")
        val sheet = entries[sheetPath] ?: throw NotAStatement("The workbook's first sheet is missing")
        return cells(sheet, strings)
    }

    private fun firstSheetPath(entries: Map<String, ByteArray>): String? {
        var relId: String? = null
        parse(entries.getValue("xl/workbook.xml"), object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String, a: Attributes) {
                if (relId == null && local(qName) == "sheet") relId = (0 until a.length).firstOrNull { a.getQName(it).endsWith(":id") }?.let(a::getValue)
            }
        })
        var target: String? = null
        entries["xl/_rels/workbook.xml.rels"]?.let { rels ->
            parse(rels, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String, a: Attributes) {
                    if (local(qName) == "Relationship" && a.getValue("Id") == relId) target = a.getValue("Target")
                }
            })
        }
        val path = target?.let { if (it.startsWith("/")) it.removePrefix("/") else "xl/" + it.removePrefix("./") }
        return path?.takeIf { it in entries } ?: entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }.minOrNull()
    }

    private fun sharedStrings(xml: ByteArray): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inT = false
        var inPhonetic = false
        parse(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String, a: Attributes) {
                when (local(qName)) {
                    "si" -> sb.clear()
                    "rPh" -> inPhonetic = true
                    "t" -> inT = !inPhonetic
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (local(qName)) {
                    "si" -> out += sb.toString()
                    "rPh" -> inPhonetic = false
                    "t" -> inT = false
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inT) sb.append(ch, start, length) }
        })
        return out
    }

    private fun cells(xml: ByteArray, strings: List<String>): XlsSheet {
        val rows = sortedMapOf<Int, MutableMap<Int, Any>>()
        var ref: String? = null
        var type: String? = null
        var nextCol = 0
        var rowIndex = -1
        val value = StringBuilder()
        var inValue = false
        parse(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String, a: Attributes) {
                when (local(qName)) {
                    "row" -> { rowIndex = a.getValue("r")?.toIntOrNull()?.minus(1) ?: (rowIndex + 1); nextCol = 0 }
                    "c" -> { ref = a.getValue("r"); type = a.getValue("t"); value.clear() }
                    "v", "t" -> inValue = true
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (local(qName)) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val col = ref?.let(::column) ?: nextCol
                        nextCol = col + 1
                        val raw = value.toString()
                        val v: Any? = when (type) {
                            "s" -> raw.trim().toIntOrNull()?.let { strings.getOrNull(it) }
                            "str", "inlineStr" -> raw
                            "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                            "e" -> null
                            else -> raw.trim().toDoubleOrNull() ?: raw.ifBlank { null }
                        }
                        if (v != null && !(v is String && v.isBlank())) rows.getOrPut(rowIndex) { sortedMapOf() }[col] = v
                    }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inValue) value.append(ch, start, length) }
        })
        return XlsSheet(rows)
    }

    /** "C12" → 2. */
    private fun column(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break }
        return n - 1
    }

    private fun local(qName: String) = qName.substringAfter(':')

    private fun parse(xml: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        // Statements never need outside entities; refuse them (XXE).
        for (f in listOf("http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities")) {
            runCatching { factory.setFeature(f, false) }
        }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        try {
            factory.newSAXParser().parse(InputSource(ByteArrayInputStream(xml)), handler)
        } catch (e: org.xml.sax.SAXException) {
            throw NotAStatement("The file is damaged")
        }
    }
}

/** An HTML page's tables, row by row (rows of every table, in order); what some banks save as ".xls". */
object HtmlTableReader {
    private val rowRe = Regex("""<tr\b[^>]*>(.*?)(?=<tr\b|</table|$)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val cellRe = Regex("""<t([dh])\b([^>]*)>(.*?)(?=<t[dh]\b|</tr|$)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val colspanRe = Regex("""colspan\s*=\s*["']?(\d+)""", RegexOption.IGNORE_CASE)

    fun read(html: String): XlsSheet {
        val body = html.replace(Regex("""<!--.*?-->|<script\b.*?</script>|<style\b.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
        val rows = sortedMapOf<Int, Map<Int, Any>>()
        var r = 0
        for (tr in rowRe.findAll(body)) {
            val cells = mutableMapOf<Int, Any>()
            var c = 0
            for (td in cellRe.findAll(tr.groupValues[1])) {
                val text = clean(td.groupValues[3])
                if (text.isNotEmpty()) cells[c] = text
                c += colspanRe.find(td.groupValues[2])?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 50) ?: 1
            }
            if (cells.isNotEmpty()) rows[r++] = cells
        }
        if (rows.isEmpty()) throw NotAStatement("Couldn't find the list of payments in this statement")
        return XlsSheet(rows)
    }

    private fun clean(cell: String): String =
        cell.replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""<[^>]+>"""), "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
            .replace(Regex("""&#([xX]?)([0-9a-fA-F]+);""")) { m ->
                m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
                    ?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: ""
            }
            .replace(Regex("""\s+"""), " ").trim()
}
