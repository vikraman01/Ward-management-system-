package com.wardmanagement.app

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

typealias WardSheets = Map<String, List<Map<String, String>>>

class WardLocalStore(context: Context) {
    private val file = java.io.File(context.filesDir, "ward_data.json")
    private val atomicFile = AtomicFile(file)

    fun load(): WardSheets {
        val hasBase = file.exists()
        val hasBackup = java.io.File(file.path + ".bak").exists()
        if (!hasBase && !hasBackup) return emptyMap()
        return try {
            val root = atomicFile.openRead().bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
            buildMap {
                val keys = root.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val array = root.optJSONArray(name)
                        ?: throw IllegalStateException("Worksheet '$name' is not a valid row array.")
                    put(name, (0 until array.length()).mapNotNull { index ->
                        val row = array.optJSONObject(index)
                            ?: throw IllegalStateException("Worksheet '$name' contains an invalid row at index $index.")
                        buildMap {
                            val columns = row.keys()
                            while (columns.hasNext()) {
                                val key = columns.next()
                                put(key, row.optString(key, ""))
                            }
                        }
                    })
                }
            }
        } catch (e: Exception) {
            throw IllegalStateException(
                "The saved ward workbook could not be read. Your original local file has been left untouched. Import a valid Excel backup to recover.",
                e
            )
        }
    }

    fun save(sheets: WardSheets) {
        val root = JSONObject()
        sheets.forEach { (name, rows) ->
            val array = JSONArray()
            rows.forEach { row ->
                val item = JSONObject()
                row.forEach { (key, value) -> item.put(key, value) }
                array.put(item)
            }
            root.put(name, array)
        }
        val stream = atomicFile.startWrite()
        try {
            stream.write(root.toString().toByteArray(Charsets.UTF_8))
            atomicFile.finishWrite(stream)
        } catch (e: Exception) {
            atomicFile.failWrite(stream)
            throw e
        }
    }
}

/**
 * Lightweight XLSX reader/writer using Android's ZIP and XML APIs.
 * Imports cell values (including shared and inline strings) and exports
 * plain values as inline strings. Formatting, formulas and charts are not preserved.
 */
object WardXlsx {
    private const val MAX_XLSX_ENTRIES = 3000
    private const val MAX_XLSX_ENTRY_BYTES = 32 * 1024 * 1024
    private const val MAX_XLSX_TOTAL_BYTES = 96L * 1024L * 1024L
    private const val MAX_XLSX_TOTAL_EXPANDED_BYTES = 128L * 1024L * 1024L
    private const val MAX_XLSX_ROWS_PER_SHEET = 100_000
    private const val MAX_XLSX_CELLS_PER_SHEET = 250_000
    private const val MAX_XLSX_COLUMNS = 16_384

    private fun isRequiredXmlEntry(name: String): Boolean =
        name == "xl/workbook.xml" ||
            name == "xl/_rels/workbook.xml.rels" ||
            name == "xl/sharedStrings.xml" ||
            (name.startsWith("xl/") && name.endsWith(".xml"))

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "An Excel XML entry is unexpectedly large." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun drainBounded(input: InputStream, maxBytes: Long): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= maxBytes) { "Excel workbook expands beyond the safe import limit." }
        }
        return total
    }

    fun read(input: InputStream): WardSheets {
        val entries = mutableMapOf<String, ByteArray>()
        var totalXmlBytes = 0L
        var totalExpandedBytes = 0L
        var entryCount = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                require(entryCount <= MAX_XLSX_ENTRIES) { "Excel workbook contains too many ZIP entries." }
                if (!entry.isDirectory && isRequiredXmlEntry(entry.name)) {
                    val data = readBounded(zip, MAX_XLSX_ENTRY_BYTES)
                    totalXmlBytes += data.size
                    totalExpandedBytes += data.size
                    require(totalXmlBytes <= MAX_XLSX_TOTAL_BYTES) { "Excel workbook XML is too large to safely import." }
                    entries[entry.name] = data
                } else if (!entry.isDirectory) {
                    totalExpandedBytes += drainBounded(zip, MAX_XLSX_TOTAL_EXPANDED_BYTES - totalExpandedBytes)
                }
                require(totalExpandedBytes <= MAX_XLSX_TOTAL_EXPANDED_BYTES) {
                    "Excel workbook expands beyond the safe import limit."
                }
                zip.closeEntry()
            }
        }
        val workbook = entries["xl/workbook.xml"] ?: error("This file is not a valid XLSX workbook")
        val rels = entries["xl/_rels/workbook.xml.rels"] ?: error("Workbook relationships are missing")
        val relationships = parseRelationships(rels)
        val shared = entries["xl/sharedStrings.xml"]?.let(::parseSharedStrings) ?: emptyList()
        val result = linkedMapOf<String, List<Map<String, String>>>()
        parseSheets(workbook).forEach { (name, relationshipId) ->
            val target = relationships[relationshipId] ?: return@forEach
            val path = normalizeSheetPath(target)
            val xml = entries[path] ?: return@forEach
            result[name] = parseWorksheet(xml, shared)
        }
        require(result.isNotEmpty()) { "No readable worksheets were found in this Excel file" }
        return result
    }

    private fun safeSheetNames(originalNames: List<String>): List<Pair<String, String>> {
        val used = mutableSetOf<String>()
        return originalNames.mapIndexed { index, original ->
            val cleaned = original.replace(Regex("[\\\\/?*:\\[\\]]"), "_")
                .trim().trim { it == 0x27.toChar() }.take(31).ifBlank { "Sheet${index + 1}" }
            var candidate = cleaned
            var suffix = 2
            while (!used.add(candidate.lowercase(Locale.ROOT))) {
                val ending = " ($suffix)"
                candidate = cleaned.take(31 - ending.length) + ending
                suffix++
            }
            original to candidate
        }
    }

    fun write(output: OutputStream, sheets: WardSheets) {
        require(sheets.isNotEmpty()) { "There is no ward data to export" }
        val names = safeSheetNames(sheets.keys.toList())
        ZipOutputStream(output).use { zip ->
            put(zip, "[Content_Types].xml", contentTypes(names.size))
            put(zip, "_rels/.rels", rootRelationships())
            put(zip, "xl/workbook.xml", workbookXml(names.map { it.second }))
            put(zip, "xl/_rels/workbook.xml.rels", workbookRelationships(names.size))
            names.forEachIndexed { index, name ->
                put(zip, "xl/worksheets/sheet${index + 1}.xml", worksheetXml(sheets[name.first].orEmpty()))
            }
        }
    }

    private fun parser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        setInput(bytes.inputStream(), "UTF-8")
    }

    private fun parseRelationships(bytes: ByteArray): Map<String, String> {
        val p = parser(bytes)
        val result = mutableMapOf<String, String>()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name.substringAfter(':') == "Relationship") {
                val id = p.getAttributeValue(null, "Id")
                val target = p.getAttributeValue(null, "Target")
                if (id != null && target != null) result[id] = target
            }
            event = p.next()
        }
        return result
    }

    private fun parseSheets(bytes: ByteArray): List<Pair<String, String>> {
        val p = parser(bytes)
        val result = mutableListOf<Pair<String, String>>()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name.substringAfter(':') == "sheet") {
                val name = p.getAttributeValue(null, "name")
                val id = (0 until p.attributeCount).firstNotNullOfOrNull { i ->
                    if (p.getAttributeName(i).substringAfter(':') == "id") p.getAttributeValue(i) else null
                }
                if (!name.isNullOrBlank() && id != null) result += name to id
            }
            event = p.next()
        }
        return result
    }

    private fun parseSharedStrings(bytes: ByteArray): List<String> {
        val p = parser(bytes)
        val result = mutableListOf<String>()
        var inItem = false
        val current = StringBuilder()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (p.name.substringAfter(':')) {
                    "si" -> { inItem = true; current.setLength(0) }
                    "t" -> if (inItem) current.append(p.nextText())
                }
                XmlPullParser.END_TAG -> if (p.name.substringAfter(':') == "si") {
                    result += current.toString()
                    inItem = false
                }
            }
            event = p.next()
        }
        return result
    }

    private fun parseWorksheet(bytes: ByteArray, shared: List<String>): List<Map<String, String>> {
        val p = parser(bytes)
        val matrix = mutableListOf<MutableMap<Int, String>>()
        var row: MutableMap<Int, String>? = null
        var cellIndex = 0
        var cellType = ""
        var value = ""
        var inValue = false
        var inlineValue = StringBuilder()
        var cellCount = 0
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (p.name.substringAfter(':')) {
                    "row" -> {
                        require(matrix.size < MAX_XLSX_ROWS_PER_SHEET) {
                            "A worksheet contains too many rows to safely import."
                        }
                        row = mutableMapOf()
                        matrix += row!!
                    }
                    "c" -> {
                        cellCount++
                        require(cellCount <= MAX_XLSX_CELLS_PER_SHEET) {
                            "A worksheet contains too many cells to safely import."
                        }
                        val ref = p.getAttributeValue(null, "r") ?: ""
                        require(ref.takeWhile { it.isLetter() }.length in 1..3) {
                            "A worksheet contains an invalid cell reference."
                        }
                        cellIndex = columnIndex(ref)
                        require(cellIndex in 0 until MAX_XLSX_COLUMNS) {
                            "A worksheet contains a cell outside the supported Excel column range."
                        }
                        cellType = p.getAttributeValue(null, "t") ?: ""
                        value = ""
                        inlineValue = StringBuilder()
                    }
                    "v" -> inValue = true
                    "t" -> if (cellType == "inlineStr") inlineValue.append(p.nextText())
                }
                XmlPullParser.TEXT -> if (inValue) value += p.text
                XmlPullParser.END_TAG -> when (p.name.substringAfter(':')) {
                    "v" -> inValue = false
                    "c" -> {
                        val resolved = when (cellType) {
                            "s" -> shared.getOrNull(value.toIntOrNull() ?: -1).orEmpty()
                            "inlineStr" -> inlineValue.toString()
                            else -> value
                        }
                        row?.set(cellIndex, resolved)
                    }
                    "row" -> row = null
                }
            }
            event = p.next()
        }
        if (matrix.isEmpty()) return emptyList()
        val firstRow = matrix.first()
        val lastColumn = firstRow.keys.maxOrNull() ?: return emptyList()
        val headers = (0..lastColumn).map { firstRow[it].orEmpty().trim() }
        if (headers.all { it.isBlank() }) return emptyList()
        return matrix.drop(1).mapNotNull { cells ->
            val item = linkedMapOf<String, String>()
            headers.forEachIndexed { index, header ->
                if (header.isNotBlank()) item[header] = cells[index].orEmpty()
            }
            if (item.values.all { it.isBlank() }) null else item
        }
    }

    private fun columnIndex(reference: String): Int {
        val letters = reference.takeWhile { it.isLetter() }.uppercase()
        var value = 0
        letters.forEach { value = value * 26 + (it - 'A' + 1) }
        return (value - 1).coerceAtLeast(0)
    }

    private fun normalizeSheetPath(target: String): String {
        val normalized = target.replace('\\', '/')
        val rooted = normalized.startsWith("/")
        val rootedPath = when {
            rooted -> normalized.removePrefix("/")
            normalized.startsWith("xl/") -> normalized
            else -> "xl/$normalized"
        }
        val rawParts = rootedPath.split("/")
        val parts = mutableListOf<String>()
        rawParts.forEach { part ->
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += part
            }
        }
        require(parts.firstOrNull() == "xl") { "Workbook worksheet path is invalid." }
        return parts.joinToString("/")
    }

    private fun xmlEscape(value: String): String {
        val clean = StringBuilder()
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            val valid = codePoint == 0x9 || codePoint == 0xA || codePoint == 0xD ||
                codePoint in 0x20..0xD7FF || codePoint in 0xE000..0xFFFD ||
                codePoint in 0x10000..0x10FFFF
            if (valid) clean.append(String(Character.toChars(codePoint)))
            offset += Character.charCount(codePoint)
        }
        return clean.toString()
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;")
    }

    private fun cellReference(column: Int, row: Int): String {
        var n = column + 1
        var letters = ""
        while (n > 0) {
            val rem = (n - 1) % 26
            letters = ('A' + rem) + letters
            n = (n - 1) / 26
        }
        return letters + row
    }

    private fun worksheetXml(rows: List<Map<String, String>>): String {
        val headers = rows.flatMap { it.keys }.distinct()
        val allRows = if (headers.isEmpty()) emptyList() else listOf(headers.associateWith { it }) + rows
        val body = allRows.mapIndexed { rowIndex, row ->
            val values = if (rowIndex == 0) headers.map { it to it } else headers.map { it to row[it].orEmpty() }
            val cells = values.mapIndexed { col, pair ->
                val ref = cellReference(col, rowIndex + 1)
                "<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${xmlEscape(pair.second)}</t></is></c>"
            }.joinToString("")
            "<row r=\"${rowIndex + 1}\">$cells</row>"
        }.joinToString("")
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$body</sheetData></worksheet>"""
    }

    private fun workbookXml(names: List<String>): String {
        val sheets = names.mapIndexed { index, name ->
            "<sheet name=\"${xmlEscape(name.take(31))}\" sheetId=\"${index + 1}\" r:id=\"rId${index + 1}\"/>"
        }.joinToString("")
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>$sheets</sheets></workbook>"""
    }

    private fun workbookRelationships(count: Int): String {
        val items = (1..count).joinToString("") { i ->
            "<Relationship Id=\"rId$i\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet$i.xml\"/>"
        }
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$items</Relationships>"""
    }

    private fun rootRelationships() = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""

    private fun contentTypes(count: Int): String {
        val sheets = (1..count).joinToString("") { i ->
            """<Override PartName="/xl/worksheets/sheet$i.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"""
        }
        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>$sheets</Types>"""
    }

    private fun put(zip: ZipOutputStream, path: String, content: String) {
        zip.putNextEntry(ZipEntry(path))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
