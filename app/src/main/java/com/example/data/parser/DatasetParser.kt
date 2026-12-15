package com.example.data.parser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import com.example.data.model.ColumnMapping
import com.example.data.model.ParsedTablePreview
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap
import java.util.zip.ZipInputStream
import kotlin.math.roundToLong

object DatasetParser {

    fun preserveAndParsePreview(context: Context, uri: Uri): ParsedTablePreview {
        val fileName = resolveFileName(context, uri)
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val uploadsDir = File(context.filesDir, "uploads").apply { mkdirs() }
        val safeName = "${System.currentTimeMillis()}_${fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")}"
        val preservedFile = File(uploadsDir, safeName)

        context.contentResolver.openInputStream(uri)?.use { input ->
            preservedFile.outputStream().use { out ->
                input.copyTo(out)
            }
        } ?: throw IllegalStateException("Unable to read selected file: $fileName")

        val bytes = preservedFile.readBytes()
        val table: List<List<String>> = when (ext) {
            "csv", "txt", "tsv" -> parseCsv(bytes)
            "xlsx" -> parseXlsx(bytes)
            "xls" -> parseXls(bytes)
            else -> {
                // Attempt auto-detection by magic bytes
                if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                    parseXlsx(bytes)
                } else if (bytes.size >= 8 && bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte()) {
                    parseXls(bytes)
                } else {
                    parseCsv(bytes)
                }
            }
        }

        if (table.isEmpty()) {
            throw IllegalArgumentException("File '$fileName' contains no readable rows.")
        }

        val firstRow = table.first()
        val hasHeader = firstRow.any { cell ->
            val lower = cell.trim().lowercase()
            lower.contains("date") || lower.contains("time") || lower.contains("open") ||
                lower.contains("high") || lower.contains("low") || lower.contains("close") ||
                lower.contains("vol") || lower.contains("price") || lower.contains("unix")
        }

        val headers = if (hasHeader) {
            firstRow.mapIndexed { idx, h -> h.trim().ifBlank { "Col ${idx + 1}" } }
        } else {
            firstRow.indices.map { "Col ${it + 1}" }
        }

        val dataRows = if (hasHeader) table.drop(1) else table
        val mapping = inferColumnMapping(headers, dataRows.firstOrNull())

        return ParsedTablePreview(
            fileName = fileName,
            fileExtension = ext.ifBlank { "csv" },
            headers = headers,
            rows = dataRows,
            inferredMapping = mapping,
            preservedLocalPath = preservedFile.absolutePath
        )
    }

    fun parseCsv(bytes: ByteArray): List<List<String>> {
        var text = bytes.toString(Charsets.UTF_8)
        if (text.startsWith("\uFEFF")) {
            text = text.removePrefix("\uFEFF")
        }
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()

        val sample = lines.take(5).joinToString("\n")
        val delimiter = when {
            sample.count { it == ',' } >= sample.count { it == ';' } &&
                sample.count { it == ',' } >= sample.count { it == '\t' } -> ','
            sample.count { it == ';' } >= sample.count { it == '\t' } -> ';'
            else -> '\t'
        }

        return lines.map { parseDelimitedLine(it, delimiter) }
    }

    private fun parseDelimitedLine(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    result.add(sb.toString().trim())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        result.add(sb.toString().trim())
        return result
    }

    fun parseXlsx(bytes: ByteArray): List<List<String>> {
        var sharedStringsBytes: ByteArray? = null
        val sheetEntries = linkedMapOf<String, ByteArray>()

        ZipInputStream(BufferedInputStream(ByteArrayInputStream(bytes))).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.lowercase()
                if (!entry.isDirectory) {
                    val data = zip.readBytes()
                    when {
                        name == "xl/sharedstrings.xml" -> sharedStringsBytes = data
                        name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                            sheetEntries[name] = data
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }

        val sharedStrings = sharedStringsBytes?.let { parseSharedStringsXml(it) } ?: emptyList()
        val firstSheetKey = sheetEntries.keys.sorted().firstOrNull()
            ?: throw IllegalArgumentException("XLSX archive has no worksheet XML.")
        val sheetBytes = sheetEntries[firstSheetKey]!!

        return parseWorksheetXml(sheetBytes, sharedStrings)
    }

    private fun parseSharedStringsXml(bytes: ByteArray): List<String> {
        val strings = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var inSi = false
        var inT = false
        val current = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "si") {
                        inSi = true
                        current.clear()
                    } else if (inSi && parser.name == "t") {
                        inT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inSi && inT) current.append(parser.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "t") {
                        inT = false
                    } else if (parser.name == "si") {
                        strings.add(current.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
        return strings
    }

    private fun parseWorksheetXml(bytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

        var currentRow = mutableListOf<String>()
        var cellType = ""
        var cellColIndex = 0
        var inValue = false
        var inInlineStr = false
        val valueBuilder = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "row" -> currentRow = mutableListOf()
                        "c" -> {
                            cellType = parser.getAttributeValue(null, "t").orEmpty()
                            val ref = parser.getAttributeValue(null, "r").orEmpty()
                            cellColIndex = columnRefToIndex(ref, currentRow.size)
                            valueBuilder.clear()
                        }
                        "v" -> {
                            inValue = true
                            valueBuilder.clear()
                        }
                        "is" -> {
                            inInlineStr = true
                            valueBuilder.clear()
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inValue || inInlineStr) {
                        valueBuilder.append(parser.text.orEmpty())
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "v" -> inValue = false
                        "is" -> inInlineStr = false
                        "c" -> {
                            val raw = valueBuilder.toString().trim()
                            val resolved = when (cellType) {
                                "s" -> {
                                    val idx = raw.toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else raw
                                }
                                else -> raw
                            }
                            while (currentRow.size < cellColIndex) {
                                currentRow.add("")
                            }
                            currentRow.add(resolved)
                        }
                        "row" -> {
                            if (currentRow.any { it.isNotBlank() }) {
                                rows.add(currentRow)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return rows
    }

    private fun columnRefToIndex(ref: String, fallback: Int): Int {
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return fallback
        var col = 0
        for (ch in letters) {
            col = col * 26 + (ch - 'A' + 1)
        }
        return (col - 1).coerceAtLeast(0)
    }

    /**
     * Supports text/HTML-exported .xls workbooks and standard binary OLE2 BIFF8 .xls workbooks.
     */
    fun parseXls(bytes: ByteArray): List<List<String>> {
        val isOle2 = bytes.size >= 8 &&
            bytes[0] == 0xD0.toByte() && bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() && bytes[3] == 0xE0.toByte()
        if (!isOle2) {
            val text = bytes.toString(Charsets.UTF_8)
            if (text.contains("<tr", ignoreCase = true) && text.contains("<td", ignoreCase = true)) {
                return parseHtmlTableXls(text)
            }
            return parseCsv(bytes)
        }
        val streamBytes = extractOle2WorkbookStream(bytes)
            ?: throw IllegalArgumentException("Could not locate Workbook stream in legacy .xls file. Please re-save as .xlsx or .csv.")
        return parseBiff8Workbook(streamBytes)
    }

    private fun parseHtmlTableXls(html: String): List<List<String>> {
        val rowRegex = Regex("<tr[^>]*>(.*?)</tr>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val cellRegex = Regex("<t[dh][^>]*>(.*?)</t[dh]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val tagRegex = Regex("<[^>]+>")
        return rowRegex.findAll(html).mapNotNull { rowMatch ->
            val cells = cellRegex.findAll(rowMatch.groupValues[1])
                .map { tagRegex.replace(it.groupValues[1], "").trim() }
                .toList()
            cells.takeIf { it.any { c -> c.isNotBlank() } }
        }.toList()
    }

    private fun extractOle2WorkbookStream(fileBytes: ByteArray): ByteArray? {
        if (fileBytes.size < 512) return null
        val buf = ByteBuffer.wrap(fileBytes).order(ByteOrder.LITTLE_ENDIAN)
        val sectorShift = buf.getShort(30).toInt() and 0xFFFF
        val sectorSize = 1 shl sectorShift
        val firstDirSector = buf.getInt(48)
        val difat = mutableListOf<Int>()
        for (i in 0 until 109) {
            val s = buf.getInt(76 + i * 4)
            if (s >= 0) difat.add(s)
        }
        val fat = mutableListOf<Int>()
        for (fatSec in difat) {
            val offset = (fatSec + 1) * sectorSize
            if (offset + sectorSize <= fileBytes.size) {
                for (j in 0 until sectorSize / 4) {
                    fat.add(buf.getInt(offset + j * 4))
                }
            }
        }
        fun readChain(startSector: Int): ByteArray {
            val out = ArrayList<Byte>()
            var sec = startSector
            var guard = 0
            while (sec >= 0 && guard < 100_000) {
                val off = (sec + 1) * sectorSize
                if (off + sectorSize > fileBytes.size) break
                for (k in 0 until sectorSize) out.add(fileBytes[off + k])
                sec = if (sec < fat.size) fat[sec] else -2
                guard++
            }
            return out.toByteArray()
        }

        val dirBytes = readChain(firstDirSector)
        val entryCount = dirBytes.size / 128
        for (i in 0 until entryCount) {
            val entryOff = i * 128
            val nameLen = ByteBuffer.wrap(dirBytes, entryOff + 64, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (nameLen in 2..64) {
                val name = String(dirBytes, entryOff, (nameLen - 2).coerceAtLeast(0), Charsets.UTF_16LE)
                if (name.equals("Workbook", ignoreCase = true) || name.equals("Book", ignoreCase = true)) {
                    val startSec = ByteBuffer.wrap(dirBytes, entryOff + 116, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    val size = ByteBuffer.wrap(dirBytes, entryOff + 120, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    val raw = readChain(startSec)
                    return if (size in 1..raw.size) raw.copyOf(size) else raw
                }
            }
        }
        return null
    }

    private fun parseBiff8Workbook(stream: ByteArray): List<List<String>> {
        val sst = mutableListOf<String>()
        val rowsMap = TreeMap<Int, TreeMap<Int, String>>()
        var pos = 0
        var bofCount = 0
        while (pos + 4 <= stream.size) {
            val recId = (stream[pos].toInt() and 0xFF) or ((stream[pos + 1].toInt() and 0xFF) shl 8)
            val recLen = (stream[pos + 2].toInt() and 0xFF) or ((stream[pos + 3].toInt() and 0xFF) shl 8)
            val dataStart = pos + 4
            if (dataStart + recLen > stream.size) break
            val recData = ByteBuffer.wrap(stream, dataStart, recLen).order(ByteOrder.LITTLE_ENDIAN)

            when (recId) {
                0x0809 -> bofCount++ // BOF
                0x00FC -> { // SST
                    if (recLen >= 8) {
                        val uniqueCount = recData.getInt(4)
                        var p = 8
                        for (sIdx in 0 until uniqueCount) {
                            if (p + 3 > recLen) break
                            val charCount = recData.getShort(p).toInt() and 0xFFFF
                            val flags = recData.get(p + 2).toInt() and 0xFF
                            p += 3
                            val isUtf16 = (flags and 0x01) != 0
                            val hasRich = (flags and 0x08) != 0
                            val hasExt = (flags and 0x04) != 0
                            val richRuns = if (hasRich && p + 2 <= recLen) {
                                val r = recData.getShort(p).toInt() and 0xFFFF
                                p += 2; r
                            } else 0
                            val extLen = if (hasExt && p + 4 <= recLen) {
                                val l = recData.getInt(p)
                                p += 4; l
                            } else 0
                            val byteLen = if (isUtf16) charCount * 2 else charCount
                            if (p + byteLen <= recLen) {
                                val str = String(
                                    stream,
                                    dataStart + p,
                                    byteLen,
                                    if (isUtf16) Charsets.UTF_16LE else Charsets.ISO_8859_1
                                )
                                sst.add(str)
                                p += byteLen + richRuns * 4 + extLen
                            } else break
                        }
                    }
                }
                0x00FD -> { // LABELSST (first sheet only when bofCount <= 2)
                    if (bofCount <= 2 && recLen >= 10) {
                        val row = recData.getShort(0).toInt() and 0xFFFF
                        val col = recData.getShort(2).toInt() and 0xFFFF
                        val sstIdx = recData.getInt(6)
                        val text = sst.getOrElse(sstIdx) { "" }
                        rowsMap.getOrPut(row) { TreeMap() }[col] = text
                    }
                }
                0x0203 -> { // NUMBER
                    if (bofCount <= 2 && recLen >= 14) {
                        val row = recData.getShort(0).toInt() and 0xFFFF
                        val col = recData.getShort(2).toInt() and 0xFFFF
                        val num = recData.getDouble(6)
                        rowsMap.getOrPut(row) { TreeMap() }[col] = formatBiffNumber(num)
                    }
                }
                0x027E -> { // RK
                    if (bofCount <= 2 && recLen >= 10) {
                        val row = recData.getShort(0).toInt() and 0xFFFF
                        val col = recData.getShort(2).toInt() and 0xFFFF
                        val rk = recData.getInt(6)
                        val num = decodeRk(rk)
                        rowsMap.getOrPut(row) { TreeMap() }[col] = formatBiffNumber(num)
                    }
                }
                0x00BD -> { // MULRK
                    if (bofCount <= 2 && recLen >= 10) {
                        val row = recData.getShort(0).toInt() and 0xFFFF
                        val firstCol = recData.getShort(2).toInt() and 0xFFFF
                        val count = (recLen - 6) / 6
                        for (c in 0 until count) {
                            val rk = recData.getInt(4 + c * 6 + 2)
                            rowsMap.getOrPut(row) { TreeMap() }[firstCol + c] = formatBiffNumber(decodeRk(rk))
                        }
                    }
                }
            }
            pos = dataStart + recLen
        }

        if (rowsMap.isEmpty()) {
            throw IllegalArgumentException("No readable cell records found in .xls file.")
        }
        val maxCol = rowsMap.values.maxOfOrNull { it.keys.maxOrNull() ?: 0 } ?: 0
        return rowsMap.values.map { cols ->
            (0..maxCol).map { c -> cols[c].orEmpty() }
        }
    }

    private fun decodeRk(rk: Int): Double {
        val isInt = (rk and 0x02) != 0
        val div100 = (rk and 0x01) != 0
        var v = if (isInt) {
            (rk shr 2).toDouble()
        } else {
            val bits = (rk and -4).toLong() shl 32
            java.lang.Double.longBitsToDouble(bits)
        }
        if (div100) v /= 100.0
        return v
    }

    private fun formatBiffNumber(value: Double): String {
        val rounded = value.roundToLong()
        return if (kotlin.math.abs(value - rounded) < 1e-9 && rounded in -1_000_000_000L..1_000_000_000_000L) {
            rounded.toString()
        } else {
            value.toString()
        }
    }

    fun inferColumnMapping(headers: List<String>, sampleRow: List<String>?): ColumnMapping {
        var dateCol: Int? = null
        var timeCol: Int? = null
        var openCol: Int? = null
        var highCol: Int? = null
        var lowCol: Int? = null
        var closeCol: Int? = null
        var volumeCol: Int? = null

        headers.forEachIndexed { idx, raw ->
            val h = raw.trim().lowercase().replace("_", " ").replace("-", " ")
            when {
                dateCol == null && (h == "date" || h == "datetime" || h == "timestamp" ||
                    h == "open time" || h == "unix" || h == "time utc" || h.contains("date")) -> dateCol = idx
                timeCol == null && (h == "time" || h == "hour" || h == "clock") -> timeCol = idx
                dateCol == null && h.contains("time") -> dateCol = idx
                openCol == null && (h == "open" || h == "o" || h.startsWith("open ")) -> openCol = idx
                highCol == null && (h == "high" || h == "h" || h.startsWith("high ")) -> highCol = idx
                lowCol == null && (h == "low" || h == "l" || h.startsWith("low ")) -> lowCol = idx
                closeCol == null && (h == "close" || h == "c" || h.startsWith("close ") || h == "price") -> closeCol = idx
                volumeCol == null && (h.contains("vol") || h == "v" || h == "qty") -> volumeCol = idx
            }
        }

        // Positional fallback for standard 6-column OHLCV exports without clear headers
        if (dateCol == null && openCol == null && sampleRow != null && sampleRow.size >= 5) {
            dateCol = 0
            openCol = 1
            highCol = 2
            lowCol = 3
            closeCol = 4
            if (sampleRow.size >= 6) volumeCol = 5
        }

        return ColumnMapping(
            dateCol = dateCol,
            timeCol = if (timeCol == dateCol) null else timeCol,
            openCol = openCol,
            highCol = highCol,
            lowCol = lowCol,
            closeCol = closeCol,
            volumeCol = volumeCol
        )
    }

    private fun resolveFileName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "dataset.csv"
    }
}
