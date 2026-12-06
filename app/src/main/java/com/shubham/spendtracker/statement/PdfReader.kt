package com.shubham.spendtracker.statement

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Pure-Kotlin PDF text-table extractor for digital bank statements (such as Bank of Baroda's
 * bob World PDF). Extracts positioned text spans from page content streams using `/ToUnicode`
 * CMaps and standard PDF encodings, then aligns them into rows and columns as an [XlsSheet].
 */
object PdfReader {
    private const val MAX_DECOMPRESSED = 32 * 1024 * 1024

    fun read(bytes: ByteArray): XlsSheet {
        val raw = String(bytes, Charsets.ISO_8859_1)
        if (!raw.startsWith("%PDF-")) throw NotAStatement("Not a PDF file")
        val objs = parseObjects(bytes, raw)
        if (hasEncryptDict(raw, objs)) {
            throw NotAStatement("This PDF is password-protected. Save or print it without a password first.")
        }

        val pageRefs = findPages(objs)
        val spansByPage = if (pageRefs.isNotEmpty()) {
            pageRefs.map { (dict, inheritedResources) -> extractPageSpans(dict, inheritedResources, objs) }
        } else {
            // Fallback: scan any standalone content streams if /Pages tree wasn't found.
            listOf(objs.values.filter { it.dict.isEmpty() && it.stream != null }.flatMap { extractFromStream(it.stream!!, emptyMap(), objs) })
        }

        val allLines = mutableListOf<List<CellSpan>>()
        spansByPage.forEach { pageSpans ->
            if (pageSpans.isNotEmpty()) allLines += layoutPage(pageSpans)
        }
        if (allLines.isEmpty()) {
            throw NotAStatement("This PDF has no selectable text (it may be a scanned image).")
        }

        val rows = alignRows(allLines)
        if (rows.isEmpty()) throw NotAStatement("Couldn't find any text in this PDF")
        return XlsSheet(rows)
    }

    private data class PdfObj(val dict: String, val stream: ByteArray?)
    private data class FontMap(val unicode: Map<Int, String>, val codeBytes: Int, val encoding: Map<Int, String>)
    private data class TextSpan(val x: Float, val y: Float, val text: String, val fontSize: Float)
    private data class CellSpan(val x: Float, val width: Float, val text: String) {
        val center: Float get() = x + width / 2f
    }

    // --- 1. PDF Object & Stream Extraction ---

    private val objHeaderRe = Regex("""(\d+)\s+(\d+)\s+obj\b""")

    private fun parseObjects(bytes: ByteArray, raw: String): Map<Int, PdfObj> {
        val objs = HashMap<Int, PdfObj>()
        val len = raw.length
        for (m in objHeaderRe.findAll(raw)) {
            val id = m.groupValues[1].toIntOrNull() ?: continue
            val bodyStart = m.range.last + 1
            val endObj = raw.indexOf("endobj", bodyStart)
            if (endObj < 0) continue
            val segment = raw.substring(bodyStart, endObj)
            val streamKw = findStreamKeyword(segment)
            if (streamKw >= 0) {
                val dictPart = segment.substring(0, streamKw).trim()
                val afterStream = bodyStart + streamKw + 6 // "stream".length
                val dataStart = when {
                    afterStream + 1 < len && raw[afterStream] == '\r' && raw[afterStream + 1] == '\n' -> afterStream + 2
                    afterStream < len && (raw[afterStream] == '\n' || raw[afterStream] == '\r') -> afterStream + 1
                    else -> afterStream
                }
                val endStreamRel = segment.indexOf("endstream", streamKw + 6)
                if (endStreamRel >= 0) {
                    var dataEnd = bodyStart + endStreamRel
                    if (dataEnd > dataStart && raw[dataEnd - 1] == '\n') dataEnd--
                    if (dataEnd > dataStart && raw[dataEnd - 1] == '\r') dataEnd--
                    val slice = if (dataEnd >= dataStart) bytes.copyOfRange(dataStart, dataEnd) else ByteArray(0)
                    val decoded = decodeStream(dictPart, slice)
                    objs[id] = PdfObj(dictPart, decoded)
                } else {
                    objs[id] = PdfObj(dictPart, null)
                }
            } else {
                objs[id] = PdfObj(segment.trim(), null)
            }
        }

        // Unpack PDF 1.5+ /ObjStm compressed objects.
        val objStms = objs.values.filter { it.stream != null && it.dict.contains("/ObjStm") }
        for (stm in objStms) {
            val first = intAttr(stm.dict, "/First") ?: continue
            val n = intAttr(stm.dict, "/N") ?: continue
            val data = stm.stream ?: continue
            if (first > data.size) continue
            val header = String(data, 0, first, Charsets.ISO_8859_1).trim().split(Regex("""\s+"""))
            val body = String(data, first, data.size - first, Charsets.ISO_8859_1)
            for (i in 0 until n) {
                val oid = header.getOrNull(i * 2)?.toIntOrNull() ?: break
                val offset = header.getOrNull(i * 2 + 1)?.toIntOrNull() ?: break
                val nextOffset = header.getOrNull((i + 1) * 2 + 1)?.toIntOrNull() ?: body.length
                if (offset in 0..nextOffset && nextOffset <= body.length) {
                    objs.putIfAbsent(oid, PdfObj(body.substring(offset, nextOffset).trim(), null))
                }
            }
        }
        return objs
    }

    private fun findStreamKeyword(segment: String): Int {
        var i = 0
        var depth = 0
        var inStr = false
        while (i < segment.length) {
            val c = segment[i]
            when {
                inStr && c == '\\' -> { i += 2; continue }
                c == '(' -> inStr = true
                c == ')' -> inStr = false
                !inStr && i + 1 < segment.length && c == '<' && segment[i + 1] == '<' -> { depth++; i += 2; continue }
                !inStr && i + 1 < segment.length && c == '>' && segment[i + 1] == '>' -> { depth--; i += 2; continue }
                !inStr && depth == 0 && segment.startsWith("stream", i) -> {
                    val beforeOk = i == 0 || segment[i - 1].isWhitespace() || segment[i - 1] == '>'
                    val afterIdx = i + 6
                    val afterOk = afterIdx < segment.length && (segment[afterIdx] == '\r' || segment[afterIdx] == '\n')
                    if (beforeOk && afterOk) return i
                }
            }
            i++
        }
        return -1
    }

    private fun decodeStream(dict: String, raw: ByteArray): ByteArray {
        if (!dict.contains("/FlateDecode")) return raw
        val inflater = Inflater()
        return try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    total += n
                    if (total > MAX_DECOMPRESSED) break
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        } catch (_: Exception) {
            raw
        } finally {
            inflater.end()
        }
    }

    private fun hasEncryptDict(raw: String, objs: Map<Int, PdfObj>): Boolean {
        val tail = raw.takeLast(minOf(raw.length, 4096))
        if (Regex("""/Encrypt\s+\d+\s+\d+\s+R""").containsMatchIn(tail)) return true
        return objs.values.any { it.dict.contains("/Filter") && it.dict.contains("/Standard") && it.dict.contains("/O") && it.dict.contains("/U") }
    }

    private fun findPages(objs: Map<Int, PdfObj>): List<Pair<String, String>> {
        val catalog = objs.values.firstOrNull { Regex("""/Type\s*/Catalog\b""").containsMatchIn(it.dict) }
        val rootPagesId = catalog?.dict?.let { refAttr(it, "/Pages") }
            ?: objs.entries.firstOrNull { (_, v) -> Regex("""/Type\s*/Pages\b""").containsMatchIn(v.dict) && v.dict.contains("/Kids") }?.key
            ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        val visited = HashSet<Int>()
        fun walk(id: Int, inheritedRes: String) {
            if (!visited.add(id)) return
            val obj = objs[id] ?: return
            val res = subDict(obj.dict, "/Resources") ?: refAttr(obj.dict, "/Resources")?.let { objs[it]?.dict } ?: inheritedRes
            val kids = kidsRefs(obj.dict)
            if (kids.isNotEmpty()) {
                kids.forEach { walk(it, res) }
            } else if (Regex("""/Type\s*/Page\b""").containsMatchIn(obj.dict) || obj.dict.contains("/Contents")) {
                out += obj.dict to res
            }
        }
        walk(rootPagesId, "")
        return out
    }

    private fun extractPageSpans(pageDict: String, inheritedRes: String, objs: Map<Int, PdfObj>): List<TextSpan> {
        val resDict = subDict(pageDict, "/Resources")
            ?: refAttr(pageDict, "/Resources")?.let { objs[it]?.dict }
            ?: inheritedRes
        val fonts = parseFonts(resDict, objs)
        val contents = contentStreams(pageDict, objs)
        if (contents.isEmpty()) return emptyList()
        return extractFromStream(contents, fonts, objs, resDict)
    }

    private fun contentStreams(dict: String, objs: Map<Int, PdfObj>): ByteArray {
        val arrMatch = Regex("""/Contents\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(dict)
        val refs = if (arrMatch != null) {
            Regex("""(\d+)\s+\d+\s+R""").findAll(arrMatch.groupValues[1]).map { it.groupValues[1].toInt() }.toList()
        } else {
            listOfNotNull(refAttr(dict, "/Contents"))
        }
        if (refs.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream()
        for (id in refs) {
            val s = objs[id]?.stream ?: continue
            out.write(s)
            out.write('\n'.code)
        }
        return out.toByteArray()
    }

    // --- 2. Fonts & ToUnicode CMaps ---

    private fun parseFonts(resDict: String, objs: Map<Int, PdfObj>): Map<String, FontMap> {
        val fontSection = subDict(resDict, "/Font")
            ?: refAttr(resDict, "/Font")?.let { objs[it]?.dict }
            ?: return emptyMap()
        val result = HashMap<String, FontMap>()
        for (m in Regex("""/([A-Za-z0-9._+\-]+)\s+(\d+)\s+\d+\s+R""").findAll(fontSection)) {
            val name = m.groupValues[1]
            val id = m.groupValues[2].toIntOrNull() ?: continue
            val fontObj = objs[id] ?: continue
            result[name] = buildFontMap(fontObj.dict, objs)
        }
        return result
    }

    private fun buildFontMap(fontDict: String, objs: Map<Int, PdfObj>): FontMap {
        val toUniId = refAttr(fontDict, "/ToUnicode")
        val cmap = toUniId?.let { objs[it]?.stream }?.let { parseCMap(String(it, Charsets.ISO_8859_1)) }
        val codeBytes = cmap?.second ?: if (fontDict.contains("/Identity-H") || fontDict.contains("/Identity-V")) 2 else 1
        val encoding = parseEncoding(fontDict, objs)
        return FontMap(cmap?.first ?: emptyMap(), codeBytes, encoding)
    }

    private fun parseCMap(cmapText: String): Pair<Map<Int, String>, Int> {
        val map = HashMap<Int, String>()
        var maxBytes = 1

        fun hexToInt(h: String): Int = h.toIntOrNull(16) ?: 0
        fun hexToUnicode(h: String): String {
            if (h.length <= 4) {
                val cp = h.toIntOrNull(16) ?: return ""
                return if (cp == 0) "" else String(Character.toChars(cp))
            }
            val bytes = ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            return String(bytes, Charsets.UTF_16BE)
        }

        val bfCharBlock = Regex("""beginbfchar\s+(.*?)\s+endbfchar""", RegexOption.DOT_MATCHES_ALL)
        val bfCharEntry = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        for (block in bfCharBlock.findAll(cmapText)) {
            for (e in bfCharEntry.findAll(block.groupValues[1])) {
                val src = e.groupValues[1]
                maxBytes = maxOf(maxBytes, (src.length + 1) / 2)
                map[hexToInt(src)] = hexToUnicode(e.groupValues[2])
            }
        }

        val bfRangeBlock = Regex("""beginbfrange\s+(.*?)\s+endbfrange""", RegexOption.DOT_MATCHES_ALL)
        val bfRangeEntry = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*(?:<([0-9A-Fa-f]+)>|\[(.*?)])""", RegexOption.DOT_MATCHES_ALL)
        for (block in bfRangeBlock.findAll(cmapText)) {
            for (e in bfRangeEntry.findAll(block.groupValues[1])) {
                val startHex = e.groupValues[1]
                maxBytes = maxOf(maxBytes, (startHex.length + 1) / 2)
                val start = hexToInt(startHex)
                val end = hexToInt(e.groupValues[2])
                if (end - start > 4096) continue
                val dstHex = e.groupValues[3]
                if (dstHex.isNotEmpty()) {
                    var cp = hexToInt(dstHex)
                    for (code in start..end) {
                        map[code] = String(Character.toChars(cp++))
                    }
                } else {
                    val list = Regex("""<([0-9A-Fa-f]+)>""").findAll(e.groupValues[4]).map { hexToUnicode(it.groupValues[1]) }.toList()
                    for (i in 0..(end - start)) {
                        list.getOrNull(i)?.let { map[start + i] = it }
                    }
                }
            }
        }
        return map to maxBytes
    }

    private fun parseEncoding(fontDict: String, objs: Map<Int, PdfObj>): Map<Int, String> {
        val encDict = subDict(fontDict, "/Encoding")
            ?: refAttr(fontDict, "/Encoding")?.let { objs[it]?.dict }
            ?: return emptyMap()
        val diffMatch = Regex("""/Differences\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(encDict) ?: return emptyMap()
        val out = HashMap<Int, String>()
        var code = 0
        for (tok in Regex("""\d+|/[A-Za-z0-9._+\-]+""").findAll(diffMatch.groupValues[1])) {
            val v = tok.value
            if (v.startsWith("/")) {
                glyphNameToUnicode(v.substring(1))?.let { out[code] = it }
                code++
            } else {
                code = v.toIntOrNull() ?: code
            }
        }
        return out
    }

    // --- 3. Content Stream Text State Machine ---

    private sealed interface Token {
        data class Num(val v: Float) : Token
        data class Name(val v: String) : Token
        data class Str(val bytes: ByteArray, val hex: Boolean) : Token
        data class Arr(val items: List<Token>) : Token
        data class Op(val v: String) : Token
    }

    private fun extractFromStream(
        streamBytes: ByteArray,
        fonts: Map<String, FontMap>,
        objs: Map<Int, PdfObj>,
        resDict: String = "",
    ): List<TextSpan> {
        val spans = mutableListOf<TextSpan>()
        val tokens = tokenize(String(streamBytes, Charsets.ISO_8859_1))

        val ctmStack = ArrayDeque<FloatArray>()
        var ctm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var tm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var tlm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var leading = 0f
        var fontName = ""
        var fontSize = 10f
        var inText = false

        val args = mutableListOf<Token>()
        val xObjects = lazy {
            val xo = subDict(resDict, "/XObject") ?: refAttr(resDict, "/XObject")?.let { objs[it]?.dict } ?: ""
            Regex("""/([A-Za-z0-9._+\-]+)\s+(\d+)\s+\d+\s+R""").findAll(xo)
                .associate { it.groupValues[1] to it.groupValues[2].toInt() }
        }

        fun num(idx: Int) = (args.getOrNull(idx) as? Token.Num)?.v ?: 0f

        fun emitBytes(rawBytes: ByteArray, kerningGap: Boolean = false) {
            val f = fonts[fontName]
            val text = decodeText(rawBytes, f)
            if (text.isEmpty()) return
            // Transform text origin (0,0) through Tm then CTM.
            val x = ctm[0] * tm[4] + ctm[2] * tm[5] + ctm[4]
            val y = ctm[1] * tm[4] + ctm[3] * tm[5] + ctm[5]
            val effSize = abs(fontSize * tm[0]).takeIf { it > 0.5f } ?: fontSize
            val clean = if (kerningGap && !text.startsWith(" ")) " $text" else text
            spans += TextSpan(x, y, clean, effSize)
            // Advance tm[4] roughly so subsequent TJ pieces keep horizontal ordering.
            tm[4] += text.length * effSize * 0.36f
        }

        fun emitTextToken(tok: Token) {
            when (tok) {
                is Token.Str -> emitBytes(tok.bytes)
                is Token.Arr -> {
                    val sb = StringBuilder()
                    val f = fonts[fontName]
                    var firstX: Float? = null
                    var firstY = 0f
                    var effSize = abs(fontSize * tm[0]).takeIf { it > 0.5f } ?: fontSize
                    for (item in tok.items) {
                        when (item) {
                            is Token.Str -> {
                                if (firstX == null) {
                                    firstX = ctm[0] * tm[4] + ctm[2] * tm[5] + ctm[4]
                                    firstY = ctm[1] * tm[4] + ctm[3] * tm[5] + ctm[5]
                                }
                                sb.append(decodeText(item.bytes, f))
                            }
                            is Token.Num -> {
                                if (item.v <= -180f && sb.isNotEmpty() && !sb.endsWith(' ')) sb.append(' ')
                            }
                            else -> {}
                        }
                    }
                    val text = sb.toString()
                    if (text.isNotBlank() && firstX != null) {
                        spans += TextSpan(firstX, firstY, text, effSize)
                        tm[4] += text.length * effSize * 0.36f
                    }
                }
                else -> {}
            }
        }

        for (t in tokens) {
            if (t !is Token.Op) {
                args += t
                continue
            }
            when (t.v) {
                "q" -> ctmStack.addLast(ctm.copyOf())
                "Q" -> if (ctmStack.isNotEmpty()) ctm = ctmStack.removeLast()
                "cm" -> if (args.size >= 6) {
                    val m = floatArrayOf(num(0), num(1), num(2), num(3), num(4), num(5))
                    ctm = mulMatrix(m, ctm)
                }
                "BT" -> {
                    inText = true
                    tm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
                    tlm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
                }
                "ET" -> inText = false
                "Tf" -> if (args.size >= 2) {
                    fontName = (args[0] as? Token.Name)?.v.orEmpty()
                    fontSize = num(1)
                }
                "TL" -> if (args.isNotEmpty()) leading = num(0)
                "Td", "TD" -> if (inText && args.size >= 2) {
                    val tx = num(0)
                    val ty = num(1)
                    if (t.v == "TD") leading = -ty
                    tlm = mulMatrix(floatArrayOf(1f, 0f, 0f, 1f, tx, ty), tlm)
                    tm = tlm.copyOf()
                }
                "Tm" -> if (inText && args.size >= 6) {
                    tm = floatArrayOf(num(0), num(1), num(2), num(3), num(4), num(5))
                    tlm = tm.copyOf()
                }
                "T*" -> if (inText) {
                    tlm = mulMatrix(floatArrayOf(1f, 0f, 0f, 1f, 0f, -leading), tlm)
                    tm = tlm.copyOf()
                }
                "Tj", "TJ" -> if (inText && args.isNotEmpty()) emitTextToken(args.last())
                "'" -> if (inText && args.isNotEmpty()) {
                    tlm = mulMatrix(floatArrayOf(1f, 0f, 0f, 1f, 0f, -leading), tlm)
                    tm = tlm.copyOf()
                    emitTextToken(args.last())
                }
                "\"" -> if (inText && args.size >= 3) {
                    tlm = mulMatrix(floatArrayOf(1f, 0f, 0f, 1f, 0f, -leading), tlm)
                    tm = tlm.copyOf()
                    emitTextToken(args.last())
                }
                "Do" -> {
                    val xName = (args.lastOrNull() as? Token.Name)?.v
                    val xId = xName?.let { xObjects.value[it] }
                    val xObj = xId?.let { objs[it] }
                    if (xObj != null && xObj.stream != null && xObj.dict.contains("/Form")) {
                        val subRes = subDict(xObj.dict, "/Resources") ?: resDict
                        val subFonts = if (subRes == resDict) fonts else fonts + parseFonts(subRes, objs)
                        spans += extractFromStream(xObj.stream, subFonts, objs, subRes)
                    }
                }
            }
            args.clear()
        }
        return spans
    }

    private fun decodeText(bytes: ByteArray, font: FontMap?): String {
        if (bytes.isEmpty()) return ""
        val sb = StringBuilder(bytes.size)
        if (font != null && font.unicode.isNotEmpty()) {
            val step = font.codeBytes
            var i = 0
            while (i < bytes.size) {
                val code = if (step == 2 && i + 1 < bytes.size) {
                    ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
                } else {
                    bytes[i].toInt() and 0xFF
                }
                i += if (step == 2 && i + 1 < bytes.size) 2 else 1
                val mapped = font.unicode[code]
                if (mapped != null) sb.append(mapped)
                else if (code in 32..126) sb.append(code.toChar())
            }
            return sb.toString()
        }
        for (b in bytes) {
            val code = b.toInt() and 0xFF
            val enc = font?.encoding?.get(code)
            if (enc != null) sb.append(enc)
            else if (code in 32..126 || code >= 160) sb.append(winAnsiChar(code))
        }
        return sb.toString()
    }

    private fun tokenize(s: String): List<Token> {
        val out = mutableListOf<Token>()
        val len = s.length
        var i = 0
        fun skipWsAndComments() {
            while (i < len) {
                val c = s[i]
                when {
                    c.isWhitespace() -> i++
                    c == '%' -> {
                        while (i < len && s[i] != '\n' && s[i] != '\r') i++
                    }
                    else -> break
                }
            }
        }
        fun readToken(): Token? {
            skipWsAndComments()
            if (i >= len) return null
            val c = s[i]
            return when {
                c == '(' -> {
                    i++
                    val buf = ByteArrayOutputStream()
                    var depth = 1
                    while (i < len && depth > 0) {
                        val ch = s[i++]
                        when {
                            ch == '\\' && i < len -> {
                                val esc = s[i++]
                                when (esc) {
                                    'n' -> buf.write('\n'.code)
                                    'r' -> buf.write('\r'.code)
                                    't' -> buf.write('\t'.code)
                                    'b' -> buf.write('\b'.code)
                                    'f' -> buf.write(12)
                                    '(', ')', '\\' -> buf.write(esc.code)
                                    '\r' -> if (i < len && s[i] == '\n') i++
                                    '\n' -> {}
                                    in '0'..'7' -> {
                                        var oct = esc - '0'
                                        repeat(2) {
                                            if (i < len && s[i] in '0'..'7') oct = oct * 8 + (s[i++] - '0')
                                        }
                                        buf.write(oct and 0xFF)
                                    }
                                    else -> buf.write(esc.code)
                                }
                            }
                            ch == '(' -> { depth++; buf.write('('.code) }
                            ch == ')' -> { depth--; if (depth > 0) buf.write(')'.code) }
                            else -> buf.write(ch.code and 0xFF)
                        }
                    }
                    Token.Str(buf.toByteArray(), hex = false)
                }
                c == '<' && i + 1 < len && s[i + 1] == '<' -> {
                    i += 2
                    var depth = 1
                    while (i < len && depth > 0) {
                        if (i + 1 < len && s[i] == '<' && s[i + 1] == '<') { depth++; i += 2 }
                        else if (i + 1 < len && s[i] == '>' && s[i + 1] == '>') { depth--; i += 2 }
                        else i++
                    }
                    readToken()
                }
                c == '<' -> {
                    i++
                    val hex = StringBuilder()
                    while (i < len && s[i] != '>') {
                        if (!s[i].isWhitespace()) hex.append(s[i])
                        i++
                    }
                    if (i < len) i++
                    if (hex.length % 2 == 1) hex.append('0')
                    val bytes = ByteArray(hex.length / 2) { k -> hex.substring(k * 2, k * 2 + 2).toIntOrNull(16)?.toByte() ?: 0 }
                    Token.Str(bytes, hex = true)
                }
                c == '[' -> {
                    i++
                    val items = mutableListOf<Token>()
                    while (i < len) {
                        skipWsAndComments()
                        if (i >= len || s[i] == ']') { if (i < len) i++; break }
                        readToken()?.let(items::add)
                    }
                    Token.Arr(items)
                }
                c == '/' -> {
                    i++
                    val start = i
                    while (i < len && !s[i].isWhitespace() && s[i] !in "()<>[]{}/%") i++
                    Token.Name(s.substring(start, i))
                }
                else -> {
                    val start = i
                    while (i < len && !s[i].isWhitespace() && s[i] !in "()<>[]{}/%") i++
                    val word = s.substring(start, i)
                    val num = word.toFloatOrNull()
                    if (num != null) Token.Num(num) else Token.Op(word)
                }
            }
        }
        while (i < len) {
            readToken()?.let(out::add)
        }
        return out
    }

    // --- 4. Visual Row & Column Reconstruction ---

    private fun layoutPage(spans: List<TextSpan>): List<List<CellSpan>> {
        // PDF y increases upwards: top-to-bottom means y descending, then left-to-right (x ascending).
        val sorted = spans.filter { it.text.isNotBlank() }.sortedWith(compareByDescending<TextSpan> { it.y }.thenBy { it.x })
        if (sorted.isEmpty()) return emptyList()

        val rawLines = mutableListOf<MutableList<TextSpan>>()
        for (sp in sorted) {
            val line = rawLines.lastOrNull()
            if (line != null && abs(line.first().y - sp.y) <= 2.5f) line += sp
            else rawLines += mutableListOf(sp)
        }

        // Convert each visual line into spaced cells (merging spans within the same cell).
        data class VisualLine(val y: Float, val cells: List<CellSpan>)
        val visualLines = rawLines.map { line ->
            val byX = line.sortedBy { it.x }
            val merged = mutableListOf<CellSpan>()
            var curX = byX.first().x
            var curEnd = curX + byX.first().text.length * byX.first().fontSize * 0.36f
            val buf = StringBuilder(byX.first().text)
            for (k in 1 until byX.size) {
                val sp = byX[k]
                val gap = sp.x - curEnd
                if (gap < 6f) {
                    if (gap > sp.fontSize * 0.18f && !buf.endsWith(' ') && !sp.text.startsWith(' ')) buf.append(' ')
                    buf.append(sp.text)
                    curEnd = maxOf(curEnd, sp.x + sp.text.length * sp.fontSize * 0.36f)
                } else {
                    merged += CellSpan(curX, (curEnd - curX).coerceAtLeast(1f), buf.toString().trim())
                    buf.clear()
                    buf.append(sp.text)
                    curX = sp.x
                    curEnd = curX + sp.text.length * sp.fontSize * 0.36f
                }
            }
            merged += CellSpan(curX, (curEnd - curX).coerceAtLeast(1f), buf.toString().trim())
            VisualLine(byX.first().y, merged)
        }

        // Merge wrapped table cells where other columns sit vertically centered between two lines of text
        // (e.g. BoB's 2-line Description wrapping around a centered Date/Amount/Balance row).
        val mergedLines = mutableListOf<MutableList<CellSpan>>()
        val lineYs = mutableListOf<Float>()
        val isAnchor = BooleanArray(visualLines.size) { idx ->
            val cells = visualLines[idx].cells
            cells.size >= 3 && cells.any { Dates.parse(it.text) != null }
        }
        val consumed = BooleanArray(visualLines.size)

        for (i in visualLines.indices) {
            if (!isAnchor[i]) continue
            val anchor = visualLines[i]
            val row = anchor.cells.toMutableList()

            // A lone narrow line immediately above (within 11pt) whose x doesn't collide with an anchor cell
            // is the first line of a vertically-centered multi-line cell (e.g. Description).
            if (i > 0 && !isAnchor[i - 1] && !consumed[i - 1] && visualLines[i - 1].cells.size == 1) {
                val above = visualLines[i - 1]
                val dy = above.y - anchor.y
                if (dy in 1f..11f && row.none { abs(it.x - above.cells[0].x) < 12f }) {
                    row += above.cells[0]
                    consumed[i - 1] = true
                }
            }
            // A lone narrow line immediately below (within 12pt) is the wrapped continuation of a cell.
            if (i + 1 < visualLines.size && !isAnchor[i + 1] && !consumed[i + 1] && visualLines[i + 1].cells.size == 1) {
                val below = visualLines[i + 1]
                val dy = anchor.y - below.y
                val distNext = if (i + 2 < visualLines.size) below.y - visualLines[i + 2].y else Float.MAX_VALUE
                if (dy in 1f..12f && dy <= distNext) {
                    val c = below.cells[0]
                    val sameColIdx = row.indexOfFirst { abs(it.x - c.x) < 12f }
                    if (sameColIdx >= 0) {
                        val prev = row[sameColIdx]
                        row[sameColIdx] = CellSpan(prev.x, maxOf(prev.width, c.width), joinWrapped(prev.text, c.text))
                    } else {
                        row += c
                    }
                    consumed[i + 1] = true
                }
            }
            row.sortBy { it.x }
            consumed[i] = true
            mergedLines += row
            lineYs += anchor.y
        }

        // Put non-anchor lines back in top-to-bottom order with the merged anchor rows.
        val combined = mutableListOf<Pair<Float, List<CellSpan>>>()
        mergedLines.forEachIndexed { idx, row -> combined += lineYs[idx] to row }
        for (i in visualLines.indices) {
            if (!consumed[i]) combined += visualLines[i].y to visualLines[i].cells
        }
        combined.sortByDescending { it.first }
        return combined.map { it.second }
    }

    /** Maps rows from the table header onward onto fixed column indices by horizontal position. */
    private fun alignRows(lines: List<List<CellSpan>>): java.util.SortedMap<Int, Map<Int, Any>> {
        val rows = sortedMapOf<Int, Map<Int, Any>>()
        val headerIdx = lines.indexOfFirst { line ->
            val joined = line.joinToString(" ") { it.text }.lowercase()
            line.size >= 4 && ("date" in joined) &&
                ("debit" in joined || "withdrawal" in joined || "amount" in joined) &&
                ("balance" in joined || "credit" in joined || "deposit" in joined)
        }
        val headerCols = if (headerIdx >= 0) lines[headerIdx] else null

        lines.forEachIndexed { idx, line ->
            val nonBlank = line.filter { it.text.isNotBlank() }
            if (nonBlank.isEmpty()) return@forEachIndexed
            if (headerCols == null || idx < headerIdx) {
                rows[idx] = nonBlank.withIndex().associate { it.index to (it.value.text.trim() as Any) }
                return@forEachIndexed
            }
            // Assign each cell to the closest header column; if that slot is taken, append or shift right.
            val mapped = sortedMapOf<Int, String>()
            for (cell in nonBlank) {
                val target = headerCols.indices.minBy { c ->
                    val hc = headerCols[c]
                    // Left-aligned wide text (Description/Narration) anchors near hc.x; numeric/centered cells anchor near center.
                    minOf(abs(cell.center - hc.center), abs(cell.x - hc.x))
                }
                val text = cell.text.trim()
                val existing = mapped[target]
                if (existing == null) {
                    mapped[target] = text
                } else if (target + 1 < headerCols.size && (target + 1 !in mapped) && cell.x > headerCols[target].x + headerCols[target].width) {
                    mapped[target + 1] = text
                } else {
                    mapped[target] = joinWrapped(existing, text)
                }
            }
            if (mapped.isNotEmpty()) rows[idx] = mapped.mapValues { it.value as Any }
        }
        return rows
    }

    /** Joins wrapped table text, keeping split VPAs ("...@okhdf" + "c") intact without an artificial space. */
    internal fun joinWrapped(first: String, second: String): String {
        val a = first.trimEnd()
        val b = second.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val lastToken = a.substringAfterLast(' ')
        val brokenMidToken = ('/' in lastToken || '@' in lastToken) &&
            (' ' !in b) &&
            (b.startsWith('-') || b.startsWith('@') || b.length <= 4 || lastToken.endsWith('@') || lastToken.endsWith('-'))
        return if (brokenMidToken) a + b else "$a $b"
    }

    // --- Helpers ---

    private fun mulMatrix(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[0] * b[0] + a[1] * b[2],
        a[0] * b[1] + a[1] * b[3],
        a[2] * b[0] + a[3] * b[2],
        a[2] * b[1] + a[3] * b[3],
        a[4] * b[0] + a[5] * b[2] + b[4],
        a[4] * b[1] + a[5] * b[3] + b[5],
    )

    private fun intAttr(dict: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(\d+)""").find(dict)?.groupValues?.get(1)?.toIntOrNull()

    private fun refAttr(dict: String, key: String): Int? =
        Regex("""${Regex.escape(key)}\s+(\d+)\s+\d+\s+R""").find(dict)?.groupValues?.get(1)?.toIntOrNull()

    private fun kidsRefs(dict: String): List<Int> {
        val m = Regex("""/Kids\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(dict) ?: return emptyList()
        return Regex("""(\d+)\s+\d+\s+R""").findAll(m.groupValues[1]).map { it.groupValues[1].toInt() }.toList()
    }

    private fun subDict(dict: String, key: String): String? {
        val idx = dict.indexOf(key)
        if (idx < 0) return null
        var i = idx + key.length
        while (i < dict.length && dict[i].isWhitespace()) i++
        if (i + 1 >= dict.length || dict[i] != '<' || dict[i + 1] != '<') return null
        var depth = 0
        val start = i
        while (i < dict.length) {
            if (i + 1 < dict.length && dict[i] == '<' && dict[i + 1] == '<') { depth++; i += 2 }
            else if (i + 1 < dict.length && dict[i] == '>' && dict[i + 1] == '>') {
                depth--; i += 2
                if (depth == 0) return dict.substring(start, i)
            } else i++
        }
        return null
    }

    private fun winAnsiChar(code: Int): Char = when (code) {
        0x80 -> '€'; 0x91 -> '‘'; 0x92 -> '’'; 0x93 -> '“'; 0x94 -> '”'; 0x95 -> '•'; 0x96 -> '–'; 0x97 -> '—'
        else -> Charset.forName("windows-1252").decode(java.nio.ByteBuffer.wrap(byteArrayOf(code.toByte()))).get(0)
    }

    private fun glyphNameToUnicode(name: String): String? = when (name) {
        "space" -> " "; "slash" -> "/"; "hyphen", "minus" -> "-"; "period" -> "."; "comma" -> ","
        "colon" -> ":"; "semicolon" -> ";"; "at" -> "@"; "underscore" -> "_"; "ampersand" -> "&"
        "asterisk" -> "*"; "plus" -> "+"; "parenleft" -> "("; "parenright" -> ")"
        "IndianRupee", "uni20B9" -> "₹"
        else -> null
    }
}
