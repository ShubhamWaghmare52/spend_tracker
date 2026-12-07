package com.shubham.spendtracker.statement

import android.content.Context
import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.IOException
import kotlin.math.abs

class PdfPasswordRequired(val wrongPassword: Boolean) : NotAStatement(
    if (wrongPassword) "Incorrect PDF password. Please try again."
    else "This PDF is password-protected. Enter its password to import it.",
)

/**
 * Extracts tables from digital bank statement PDFs (both unlocked and password-protected) using
 * PdfBox-Android plus a pdfplumber-style two-mode layout engine:
 * 1. Lattice mode uses ruled table lines/rectangles captured from vector graphics when present.
 * 2. Stream mode falls back to exact glyph coordinates and merges wrapped multi-line rows.
 */
object PdfReader {
    @Volatile
    private var appContext: Context? = null

    fun register(context: Context) {
        appContext = context.applicationContext
    }

    private fun ensureReady() {
        val ctx = appContext ?: return
        if (!PDFBoxResourceLoader.isReady()) {
            PDFBoxResourceLoader.init(ctx)
        }
    }

    fun read(bytes: ByteArray, password: String? = null): XlsSheet {
        if (bytes.size < 5 || String(bytes, 0, 5, Charsets.ISO_8859_1) != "%PDF-") {
            throw NotAStatement("Not a PDF file")
        }
        ensureReady()

        val doc = try {
            PDDocument.load(bytes, password ?: "")
        } catch (_: InvalidPasswordException) {
            throw PdfPasswordRequired(wrongPassword = !password.isNullOrEmpty())
        } catch (_: IOException) {
            throw NotAStatement("Couldn't read this PDF file")
        }

        return doc.use { pdf ->
            if (pdf.numberOfPages <= 0) {
                throw NotAStatement("This PDF has no pages")
            }
            val allRows = mutableListOf<List<CellSpan>>()
            var totalGlyphs = 0

            for (pageIndex in 0 until pdf.numberOfPages) {
                val page = pdf.getPage(pageIndex)
                val glyphs = collectGlyphs(pdf, pageIndex)
                if (glyphs.isEmpty()) continue
                totalGlyphs += glyphs.size
                val grid = collectGrid(page)
                allRows += layoutPage(glyphs, grid)
            }

            if (totalGlyphs == 0 || allRows.isEmpty()) {
                throw NotAStatement("This PDF has no selectable text (it may be a scanned image).")
            }

            val sheetRows = alignRows(allRows)
            if (sheetRows.isEmpty()) throw NotAStatement("Couldn't find any text in this PDF")
            XlsSheet(sheetRows)
        }
    }

    // --- 1. Glyph & Vector Grid Extraction ---

    private data class Glyph(
        val x: Float,
        val baselineY: Float,
        val width: Float,
        val height: Float,
        val fontSize: Float,
        val spaceWidth: Float,
        val text: String,
    ) {
        val midY: Float get() = baselineY - height * 0.35f
        val midX: Float get() = x + width * 0.5f
    }

    private data class CellSpan(val x: Float, val width: Float, val text: String) {
        val center: Float get() = x + width * 0.5f
    }

    private data class HSeg(val y: Float, val x0: Float, val x1: Float)
    private data class VSeg(val x: Float, val y0: Float, val y1: Float)
    private data class GridEdges(val hLines: List<HSeg>, val vLines: List<VSeg>)

    private fun collectGlyphs(doc: PDDocument, pageIndex: Int): List<Glyph> {
        val out = mutableListOf<Glyph>()
        val stripper = object : PDFTextStripper() {
            init {
                sortByPosition = true
                startPage = pageIndex + 1
                endPage = pageIndex + 1
            }

            override fun writeString(text: String, textPositions: List<TextPosition>) {
                for (tp in textPositions) {
                    val u = tp.unicode
                    if (u.isNullOrEmpty() || u.all { it.isISOControl() }) continue
                    out += Glyph(
                        x = tp.xDirAdj,
                        baselineY = tp.yDirAdj,
                        width = tp.widthDirAdj.coerceAtLeast(0.5f),
                        height = tp.heightDir.coerceAtLeast(1f),
                        fontSize = tp.fontSizeInPt.takeIf { it > 1f } ?: tp.fontSize.takeIf { it > 1f } ?: 9f,
                        spaceWidth = tp.widthOfSpace.takeIf { it > 0.5f } ?: 2.5f,
                        text = u,
                    )
                }
            }
        }
        stripper.getText(doc)
        return out
    }

    private fun collectGrid(page: PDPage): GridEdges {
        val cropBox = page.cropBox ?: PDRectangle.A4
        val rotation = ((page.rotation % 360) + 360) % 360
        val collector = GridCollector(page, cropBox, rotation)
        runCatching { collector.processPage(page) }
        return GridEdges(mergeHorizontal(collector.hLines), mergeVertical(collector.vLines))
    }

    private class GridCollector(
        page: PDPage,
        private val cropBox: PDRectangle,
        private val rotation: Int,
    ) : PDFGraphicsStreamEngine(page) {
        val hLines = mutableListOf<HSeg>()
        val vLines = mutableListOf<VSeg>()

        private data class PendingEdge(val x0: Float, val y0: Float, val x1: Float, val y1: Float)
        private val pendingEdges = mutableListOf<PendingEdge>()
        private var startPoint: PointF? = null
        private var curPoint: PointF? = null

        private fun toTopDown(px: Float, py: Float): PointF {
            val w = cropBox.width
            val h = cropBox.height
            val dx = px - cropBox.lowerLeftX
            val dy = py - cropBox.lowerLeftY
            return when (rotation) {
                90 -> PointF(dy, dx)
                180 -> PointF(w - dx, dy)
                270 -> PointF(h - dy, w - dx)
                else -> PointF(dx, h - dy)
            }
        }

        private fun addSegment(p0: PointF, p1: PointF) {
            val a = toTopDown(p0.x, p0.y)
            val b = toTopDown(p1.x, p1.y)
            val dx = abs(a.x - b.x)
            val dy = abs(a.y - b.y)
            if (dy <= 1.5f && dx >= 10f) {
                hLines += HSeg((a.y + b.y) / 2f, minOf(a.x, b.x), maxOf(a.x, b.x))
            } else if (dx <= 1.5f && dy >= 6f) {
                vLines += VSeg((a.x + b.x) / 2f, minOf(a.y, b.y), maxOf(a.y, b.y))
            }
        }

        private fun flushEdges(includeBoxEdges: Boolean) {
            if (!includeBoxEdges) {
                pendingEdges.clear()
                return
            }
            for (e in pendingEdges) {
                addSegment(PointF(e.x0, e.y0), PointF(e.x1, e.y1))
            }
            pendingEdges.clear()
        }

        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
            val td = listOf(toTopDown(p0.x, p0.y), toTopDown(p1.x, p1.y), toTopDown(p2.x, p2.y), toTopDown(p3.x, p3.y))
            val minX = td.minOf { it.x }
            val maxX = td.maxOf { it.x }
            val minY = td.minOf { it.y }
            val maxY = td.maxOf { it.y }
            val w = maxX - minX
            val h = maxY - minY
            // Ignore full-page background boxes.
            if (w > cropBox.width * 0.92f && h > cropBox.height * 0.85f) {
                curPoint = p0
                startPoint = p0
                return
            }
            if (h <= 2.5f && w >= 10f) {
                // Thin horizontal filled rule.
                hLines += HSeg((minY + maxY) / 2f, minX, maxX)
            } else if (w <= 2.5f && h >= 6f) {
                // Thin vertical filled rule.
                vLines += VSeg((minX + maxX) / 2f, minY, maxY)
            } else if (w >= 8f && h >= 6f) {
                pendingEdges += PendingEdge(p0.x, p0.y, p1.x, p1.y)
                pendingEdges += PendingEdge(p1.x, p1.y, p2.x, p2.y)
                pendingEdges += PendingEdge(p2.x, p2.y, p3.x, p3.y)
                pendingEdges += PendingEdge(p3.x, p3.y, p0.x, p0.y)
            }
            curPoint = p0
            startPoint = p0
        }

        override fun moveTo(x: Float, y: Float) {
            val pt = PointF(x, y)
            startPoint = pt
            curPoint = pt
        }

        override fun lineTo(x: Float, y: Float) {
            val prev = curPoint
            val next = PointF(x, y)
            if (prev != null) pendingEdges += PendingEdge(prev.x, prev.y, next.x, next.y)
            curPoint = next
        }

        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            curPoint = PointF(x3, y3)
        }

        override fun getCurrentPoint(): PointF? = curPoint

        override fun closePath() {
            val cur = curPoint
            val start = startPoint
            if (cur != null && start != null && (abs(cur.x - start.x) > 0.5f || abs(cur.y - start.y) > 0.5f)) {
                pendingEdges += PendingEdge(cur.x, cur.y, start.x, start.y)
            }
            curPoint = start
        }

        override fun endPath() {
            pendingEdges.clear()
            curPoint = null
            startPoint = null
        }

        override fun strokePath() {
            flushEdges(includeBoxEdges = true)
            curPoint = null
            startPoint = null
        }

        override fun fillPath(windingRule: Path.FillType?) {
            // Keep alternating row-shading or cell-background boxes as lattice bounds if multiple edges align.
            flushEdges(includeBoxEdges = true)
            curPoint = null
            startPoint = null
        }

        override fun fillAndStrokePath(windingRule: Path.FillType?) {
            flushEdges(includeBoxEdges = true)
            curPoint = null
            startPoint = null
        }

        override fun drawImage(pdImage: PDImage?) {}
        override fun clip(windingRule: Path.FillType?) {}
        override fun shadingFill(shadingName: COSName?) {}
    }

    private fun mergeHorizontal(segs: List<HSeg>): List<HSeg> {
        if (segs.isEmpty()) return emptyList()
        val sorted = segs.sortedWith(compareBy<HSeg> { it.y }.thenBy { it.x0 })
        val merged = mutableListOf<HSeg>()
        for (s in sorted) {
            val matchIdx = merged.indexOfLast { abs(it.y - s.y) <= 2f && s.x0 <= it.x1 + 3f && s.x1 >= it.x0 - 3f }
            if (matchIdx >= 0) {
                val p = merged[matchIdx]
                merged[matchIdx] = HSeg((p.y + s.y) / 2f, minOf(p.x0, s.x0), maxOf(p.x1, s.x1))
            } else {
                merged += s
            }
        }
        return merged
    }

    private fun mergeVertical(segs: List<VSeg>): List<VSeg> {
        if (segs.isEmpty()) return emptyList()
        val sorted = segs.sortedWith(compareBy<VSeg> { it.x }.thenBy { it.y0 })
        val merged = mutableListOf<VSeg>()
        for (s in sorted) {
            val matchIdx = merged.indexOfLast { abs(it.x - s.x) <= 2f && s.y0 <= it.y1 + 3f && s.y1 >= it.y0 - 3f }
            if (matchIdx >= 0) {
                val p = merged[matchIdx]
                merged[matchIdx] = VSeg((p.x + s.x) / 2f, minOf(p.y0, s.y0), maxOf(p.y1, s.y1))
            } else {
                merged += s
            }
        }
        return merged
    }

    // --- 2. Hybrid Lattice (Ruled Grid) + Stream (Coordinate) Layout ---

    private fun layoutPage(glyphs: List<Glyph>, grid: GridEdges): List<List<CellSpan>> {
        val rowRows = mutableListOf<Pair<Float, List<CellSpan>>>()
        val consumedGlyph = BooleanArray(glyphs.size)

        // Step A: Extract multi-column ruled table bands when bordered cells exist.
        val yCoords = snapValues(grid.hLines.map { it.y }, 2.5f)
        val bandCols = arrayOfNulls<List<Float>>(yCoords.size)
        for (pass in 0..1) {
            for (i in 0 until yCoords.lastIndex) {
                if (bandCols[i] != null) continue
                val yTop = yCoords[i]
                val yBot = yCoords[i + 1]
                if (yBot - yTop < 8f || yBot - yTop > 220f) continue

                val colXs = if (pass == 0) {
                    // Vertical dividers that span this row band (require >= 4 columns so header/summary cards stay line-by-line).
                    val vInBand = grid.vLines.filter { it.y0 <= yTop + 3f && it.y1 >= yBot - 3f }.map { it.x }
                    snapValues(vInBand, 2.5f).takeIf { it.size >= 5 }
                } else {
                    // Unshaded rows sandwiched between ruled rows in an alternating-row-shading table inherit their column dividers.
                    listOfNotNull(bandCols.getOrNull(i - 1), bandCols.getOrNull(i + 1)).firstOrNull()
                } ?: continue

                val spanW = colXs.last() - colXs.first()
                if (spanW < 100f) continue
                val topCov = grid.hLines.filter { abs(it.y - yTop) <= 2.5f && it.x1 >= colXs.first() && it.x0 <= colXs.last() }
                    .sumOf { (minOf(it.x1, colXs.last()) - maxOf(it.x0, colXs.first())).toDouble() }
                val botCov = grid.hLines.filter { abs(it.y - yBot) <= 2.5f && it.x1 >= colXs.first() && it.x0 <= colXs.last() }
                    .sumOf { (minOf(it.x1, colXs.last()) - maxOf(it.x0, colXs.first())).toDouble() }
                if (pass == 0 && topCov < spanW * 0.5 && botCov < spanW * 0.5) continue
                if (pass == 1 && (topCov < spanW * 0.5 || botCov < spanW * 0.5)) continue

                val bandGlyphIndices = mutableListOf<Int>()
                for (gIdx in glyphs.indices) {
                    if (consumedGlyph[gIdx]) continue
                    val g = glyphs[gIdx]
                    if (g.midY in (yTop - 1.5f)..(yBot + 1.5f) && g.midX in (colXs.first() - 2f)..(colXs.last() + 2f)) {
                        bandGlyphIndices += gIdx
                    }
                }
                if (bandGlyphIndices.isEmpty()) continue

                val cells = mutableListOf<CellSpan>()
                for (c in 0 until colXs.lastIndex) {
                    val cLeft = colXs[c]
                    val cRight = colXs[c + 1]
                    if (cRight - cLeft < 4f) continue
                    val cellGlyphs = bandGlyphIndices.map { glyphs[it] }.filter { it.midX in (cLeft - 1.5f)..(cRight + 1.5f) }
                    if (cellGlyphs.isEmpty()) continue
                    val joined = joinCellGlyphs(cellGlyphs)
                    if (joined.isNotEmpty()) {
                        cells += CellSpan(cLeft, cRight - cLeft, joined)
                    }
                }
                if (cells.isNotEmpty()) {
                    bandGlyphIndices.forEach { consumedGlyph[it] = true }
                    bandCols[i] = colXs
                    rowRows += ((yTop + yBot) / 2f) to cells
                }
            }
        }

        // Step B: Lay out any unconsumed text (metadata headers, borderless statements, etc.).
        val remaining = glyphs.indices.filter { !consumedGlyph[it] }.map { glyphs[it] }
        if (remaining.isNotEmpty()) {
            val textRows = layoutUnboxedGlyphs(remaining, grid.hLines)
            rowRows += textRows
        }

        rowRows.sortBy { it.first }
        return rowRows.map { it.second }
    }

    /** Joins glyphs inside one known table cell box cleanly from top-to-bottom. */
    private fun joinCellGlyphs(cellGlyphs: List<Glyph>): String {
        val byLine = groupByBaseline(cellGlyphs)
        var acc = ""
        for (lineGlyphs in byLine) {
            val lineText = buildLineString(lineGlyphs)
            if (lineText.isNotEmpty()) {
                acc = if (acc.isEmpty()) lineText else joinWrapped(acc, lineText)
            }
        }
        return acc.trim()
    }

    /** Groups borderless/unboxed glyphs into lines and merges wrapped multi-line table descriptions. */
    private fun layoutUnboxedGlyphs(glyphs: List<Glyph>, hLines: List<HSeg>): List<Pair<Float, List<CellSpan>>> {
        val rawBaselines = groupByBaseline(glyphs)
        val visualLines = rawBaselines.map { lineGlyphs ->
            val y = lineGlyphs.map { it.baselineY }.average().toFloat()
            y to splitIntoCells(lineGlyphs)
        }.filter { it.second.isNotEmpty() }

        if (visualLines.isEmpty()) return emptyList()

        // Identify dated transaction anchor rows.
        val isAnchor = BooleanArray(visualLines.size) { idx ->
            val cells = visualLines[idx].second
            cells.size >= 3 && cells.any { Dates.parse(it.text) != null }
        }
        val consumed = BooleanArray(visualLines.size)
        val out = mutableListOf<Pair<Float, List<CellSpan>>>()

        for (i in visualLines.indices) {
            if (!isAnchor[i]) continue
            val (anchorY, anchorCells) = visualLines[i]
            val row = anchorCells.toMutableList()
            consumed[i] = true

            // Merge a lone narrow line immediately above (vertically-centered 2-line BoB descriptions) unless separated by an hLine.
            if (i > 0 && !isAnchor[i - 1] && !consumed[i - 1] && visualLines[i - 1].second.size == 1) {
                val (aboveY, aboveCells) = visualLines[i - 1]
                val dy = anchorY - aboveY
                if (dy in 1f..12f && !hasHorizontalRuleBetween(hLines, aboveY, anchorY) && row.none { abs(it.x - aboveCells[0].x) < 12f }) {
                    row += aboveCells[0]
                    consumed[i - 1] = true
                }
            }

            // Merge any consecutive wrapped continuation lines below this anchor until the next anchor, separator rule, or header/footer.
            var prevY = anchorY
            var k = i + 1
            while (k < visualLines.size && !isAnchor[k] && !consumed[k]) {
                val (candY, candCells) = visualLines[k]
                val dy = candY - prevY
                if (dy > 16f || hasHorizontalRuleBetween(hLines, prevY, candY)) break
                if (candCells.size > 2) break
                val textJoined = candCells.joinToString(" ") { it.text }
                if (looksLikeBreakLine(textJoined)) break
                // Only merge lines that align inside an existing column (pick closest overlap, not first padded hit).
                val targets = candCells.map { findMergeTarget(row, it) }
                if (targets.all { it >= 0 }) {
                    for (j in candCells.indices) {
                        val c = candCells[j]
                        val idx = targets[j]
                        val prev = row[idx]
                        val newX = minOf(prev.x, c.x)
                        val newRight = maxOf(prev.x + prev.width, c.x + c.width)
                        row[idx] = CellSpan(newX, newRight - newX, joinWrapped(prev.text, c.text))
                    }
                    consumed[k] = true
                    prevY = candY
                    k++
                } else if (candCells.size == 1 && row.none { abs(it.x - candCells[0].x) < 12f } && dy <= 12f) {
                    row += candCells[0]
                    consumed[k] = true
                    prevY = candY
                    k++
                } else {
                    break
                }
            }

            row.sortBy { it.x }
            out += anchorY to row
        }

        for (i in visualLines.indices) {
            if (!consumed[i]) out += visualLines[i]
        }
        return out
    }

    private fun findMergeTarget(row: List<CellSpan>, c: CellSpan): Int {
        val cRight = c.x + c.width
        val direct = row.indices.filter { idx ->
            val it = row[idx]
            abs(it.x - c.x) < 12f || maxOf(it.x, c.x) <= minOf(it.x + it.width, cRight) + 2f
        }
        if (direct.isNotEmpty()) {
            return direct.minBy { idx ->
                val it = row[idx]
                val overlap = maxOf(0f, minOf(it.x + it.width, cRight) - maxOf(it.x, c.x))
                -overlap + abs(it.x - c.x) * 0.1f
            }
        }
        return row.indices
            .filter { idx -> c.x in (row[idx].x - 10f)..(row[idx].x + row[idx].width + 12f) }
            .minByOrNull { idx -> abs(row[idx].x - c.x) }
            ?: -1
    }

    private fun hasHorizontalRuleBetween(hLines: List<HSeg>, yTop: Float, yBot: Float): Boolean {
        return hLines.any { it.y > yTop + 1.5f && it.y < yBot - 1.5f && (it.x1 - it.x0) >= 80f }
    }

    private fun looksLikeBreakLine(text: String): Boolean {
        val l = text.lowercase()
        return "page " in l || "opening balance" in l || "closing balance" in l || "statement summary" in l || "total" in l
    }

    private fun groupByBaseline(glyphs: List<Glyph>): List<List<Glyph>> {
        val sorted = glyphs.sortedWith(compareBy<Glyph> { it.baselineY }.thenBy { it.x })
        val lines = mutableListOf<MutableList<Glyph>>()
        for (g in sorted) {
            val cur = lines.lastOrNull()
            if (cur != null && abs(cur.first().baselineY - g.baselineY) <= 2.5f) {
                cur += g
            } else {
                lines += mutableListOf(g)
            }
        }
        lines.forEach { line -> line.sortBy { it.x } }
        return lines
    }

    private fun buildLineString(sortedGlyphs: List<Glyph>): String {
        if (sortedGlyphs.isEmpty()) return ""
        val sb = StringBuilder()
        var prevEnd = sortedGlyphs.first().x + sortedGlyphs.first().width
        sb.append(sortedGlyphs.first().text)
        for (i in 1 until sortedGlyphs.size) {
            val g = sortedGlyphs[i]
            val gap = g.x - prevEnd
            if (gap > maxOf(g.spaceWidth * 0.35f, g.fontSize * 0.16f) && !sb.endsWith(' ') && !g.text.startsWith(' ')) {
                sb.append(' ')
            }
            sb.append(g.text)
            prevEnd = maxOf(prevEnd, g.x + g.width)
        }
        return sb.toString().trim()
    }

    private fun splitIntoCells(sortedGlyphs: List<Glyph>): List<CellSpan> {
        if (sortedGlyphs.isEmpty()) return emptyList()
        val cells = mutableListOf<CellSpan>()
        var cellStart = sortedGlyphs.first().x
        var cellEnd = cellStart + sortedGlyphs.first().width
        val sb = StringBuilder(sortedGlyphs.first().text)

        for (i in 1 until sortedGlyphs.size) {
            val g = sortedGlyphs[i]
            val gap = g.x - cellEnd
            val cellBreak = maxOf(g.spaceWidth * 1.6f, g.fontSize * 0.65f, 6f)
            if (gap > cellBreak) {
                val txt = sb.toString().trim()
                if (txt.isNotEmpty()) cells += CellSpan(cellStart, (cellEnd - cellStart).coerceAtLeast(1f), txt)
                sb.clear()
                sb.append(g.text)
                cellStart = g.x
                cellEnd = g.x + g.width
            } else {
                if (gap > maxOf(g.spaceWidth * 0.35f, g.fontSize * 0.16f) && !sb.endsWith(' ') && !g.text.startsWith(' ')) {
                    sb.append(' ')
                }
                sb.append(g.text)
                cellEnd = maxOf(cellEnd, g.x + g.width)
            }
        }
        val lastTxt = sb.toString().trim()
        if (lastTxt.isNotEmpty()) cells += CellSpan(cellStart, (cellEnd - cellStart).coerceAtLeast(1f), lastTxt)
        return cells
    }

    private fun snapValues(values: List<Float>, tol: Float): List<Float> {
        if (values.isEmpty()) return emptyList()
        val sorted = values.sorted()
        val groups = mutableListOf<MutableList<Float>>()
        for (v in sorted) {
            val last = groups.lastOrNull()
            if (last != null && abs(last.average().toFloat() - v) <= tol) last += v
            else groups += mutableListOf(v)
        }
        return groups.map { it.average().toFloat() }
    }

    // --- 3. Column Alignment ---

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
            val mapped = sortedMapOf<Int, String>()
            for (cell in nonBlank) {
                val cellRight = cell.x + cell.width
                val overlapTarget = headerCols.indices
                    .map { c ->
                        val hc = headerCols[c]
                        val ov = maxOf(0f, minOf(cellRight, hc.x + hc.width) - maxOf(cell.x, hc.x))
                        c to ov
                    }
                    .filter { it.second > 0f }
                    .maxWithOrNull(compareBy<Pair<Int, Float>> { it.second }.thenBy { -abs(cell.center - headerCols[it.first].center) })
                    ?.first
                val target = overlapTarget ?: headerCols.indices.minBy { c ->
                    val hc = headerCols[c]
                    minOf(abs(cell.center - hc.center), abs(cell.x - hc.x), abs(cellRight - (hc.x + hc.width)))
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

    /** Joins wrapped table text, keeping split VPAs ("...@okhdf" + "c", "name" + "2002@o") intact without an artificial space. */
    internal fun joinWrapped(first: String, second: String): String {
        val a = first.trimEnd()
        val b = second.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val lastToken = a.substringAfterLast(' ')
        val brokenVpaOrPath = '/' in lastToken && !lastToken.endsWith('/') && ' ' !in b && (
            b.startsWith('/') ||
                ('@' !in lastToken && '@' in b) ||
                ('@' in lastToken && '/' in b && b.substringBefore('/').let { it.length in 1..4 && it.all(Char::isLetterOrDigit) }) ||
                (lastToken.startsWith("UPI/", ignoreCase = true) && '@' !in lastToken && b.all { it.isLowerCase() || it.isDigit() || it in "._-@" })
            )
        val brokenMidToken = brokenVpaOrPath || (
            ('@' in lastToken || '/' in lastToken) &&
                ' ' !in b &&
                (b.startsWith('-') || b.startsWith('@') || b.length <= 4 || lastToken.endsWith('@') || lastToken.endsWith('-'))
            )
        return if (brokenMidToken) a + b else "$a $b"
    }
}
