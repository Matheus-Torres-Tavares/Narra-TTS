package com.narra.reader.parse

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

private fun decodeText(bytes: ByteArray, declared: Charset? = null): String {
    var offset = 0
    var charset = declared
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        offset = 3
        charset = Charsets.UTF_8
    } else if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        offset = 2
        charset = Charsets.UTF_16LE
    } else if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        offset = 2
        charset = Charsets.UTF_16BE
    }
    if (charset != null) return String(bytes, offset, bytes.size - offset, charset)
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            .toString()
    } catch (e: CharacterCodingException) {
        String(bytes, offset, bytes.size - offset, charset("windows-1252"))
    }
}

object TxtParser {
    fun parse(file: File, fallbackTitle: String): ParsedBook {
        val text = decodeText(file.readBytes()).replace("\r\n", "\n").replace('\r', '\n')
        val paragraphs = toParagraphs(text)
        if (paragraphs.isEmpty()) throw BookParseException("This file has no readable text.")
        val chapters = Chapterizer.build(Chapterizer.plainTextBlocks(paragraphs))
        return ParsedBook(fallbackTitle, "", chapters)
    }

    fun toParagraphs(text: String): List<String> {
        val lines = text.split('\n')
        val blank = lines.count { it.isBlank() }
        val out = ArrayList<String>()
        if (lines.size > 3 && blank * 20 >= lines.size) {
            // Paragraphs are separated by blank lines; lines inside a paragraph are wrapped.
            val cur = StringBuilder()
            for (line in lines) {
                if (line.isBlank()) {
                    val p = HtmlText.clean(cur)
                    if (p.isNotEmpty()) out.add(p)
                    cur.setLength(0)
                } else {
                    PdfText.appendLine(cur, line.trim())
                }
            }
            val p = HtmlText.clean(cur)
            if (p.isNotEmpty()) out.add(p)
        } else {
            for (line in lines) {
                val p = HtmlText.clean(line)
                if (p.isNotEmpty()) out.add(p)
            }
        }
        return out
    }
}

/** Rebuilds paragraphs from page-by-page PDF text. Pure logic; extraction happens elsewhere. */
object PdfText {
    private val pageNumber = Regex("^[-\u2013\u2014 ]*(page |p\\. ?|p[aá]g(ina)?\\.? ?)?[0-9ivxlc]{1,5}[-\u2013\u2014 ]*$", RegexOption.IGNORE_CASE)

    fun appendLine(cur: StringBuilder, line: String) {
        if (cur.isEmpty()) {
            cur.append(line)
            return
        }
        val last = cur[cur.length - 1]
        if ((last == '-' || last == '\u00AD') && cur.length >= 2 && cur[cur.length - 2].isLetter() &&
            line.isNotEmpty() && line[0].isLowerCase()
        ) {
            // Word hyphenated across a line break.
            cur.setLength(cur.length - 1)
            cur.append(line)
        } else {
            cur.append(' ').append(line)
        }
    }

    private fun normalizeEdge(line: String): String = line.filter { !it.isDigit() }.trim().lowercase()

    fun toParagraphs(pages: List<String>): List<String> {
        val pageLines = pages.map { page ->
            page.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        }

        // Running headers and footers repeat across pages: find and drop them.
        val edgeCounts = HashMap<String, Int>()
        for (lines in pageLines) {
            if (lines.isEmpty()) continue
            val edges = HashSet<String>()
            edges.add(normalizeEdge(lines.first()))
            edges.add(normalizeEdge(lines.last()))
            for (e in edges) if (e.length in 3..80) edgeCounts[e] = (edgeCounts[e] ?: 0) + 1
        }
        val nonEmptyPages = pageLines.count { it.isNotEmpty() }
        val repeated = edgeCounts.filter { nonEmptyPages >= 6 && it.value * 4 >= nonEmptyPages }.keys

        val lengths = ArrayList<Int>()
        for (lines in pageLines) for (l in lines) if (l.length > 20) lengths.add(l.length)
        lengths.sort()
        val typical = if (lengths.isEmpty()) 60 else lengths[(lengths.size * 0.8).toInt().coerceAtMost(lengths.size - 1)]

        val out = ArrayList<String>()
        val cur = StringBuilder()
        var prevLineLen = 0
        fun flush() {
            val p = HtmlText.clean(cur)
            if (p.isNotEmpty()) out.add(p)
            cur.setLength(0)
        }
        for (lines in pageLines) {
            for ((idx, line) in lines.withIndex()) {
                val isEdge = idx == 0 || idx == lines.size - 1
                if (isEdge && (pageNumber.matches(line) || normalizeEdge(line) in repeated)) continue
                if (cur.isNotEmpty()) {
                    val last = cur[cur.length - 1]
                    val endsSentence = ".!?:\"\u201D\u00BB\u2019".indexOf(last) >= 0
                    val shortPrev = prevLineLen < typical * 0.75
                    val headingLike = Chapterizer.looksLikeHeading(line)
                    val prevHeading = Chapterizer.looksLikeHeading(cur.toString())
                    if ((endsSentence && shortPrev) || headingLike || prevHeading) flush()
                }
                appendLine(cur, line)
                prevLineLen = line.length
            }
        }
        flush()
        return out
    }
}

object EpubParser {
    fun parse(file: File, fallbackTitle: String): ParsedBook {
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw BookParseException("This EPUB file could not be opened.")
        }
        zip.use { z ->
            if (z.getEntry("META-INF/encryption.xml") != null && z.getEntry("META-INF/rights.xml") != null) {
                throw BookParseException("This EPUB is copy-protected (DRM) and cannot be opened.")
            }
            val container = readEntry(z, "META-INF/container.xml")
                ?: throw BookParseException("This file is not a valid EPUB.")
            val opfPath = Regex("full-path\\s*=\\s*[\"']([^\"']+)[\"']").find(decodeText(container))?.groupValues?.get(1)
                ?: throw BookParseException("This file is not a valid EPUB.")
            val opfBytes = readEntry(z, opfPath) ?: throw BookParseException("This file is not a valid EPUB.")
            val baseDir = opfPath.substringBeforeLast('/', "")

            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            try {
                factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            } catch (e: Exception) {
                // Not supported by every parser; harmless.
            }
            val doc = try {
                factory.newDocumentBuilder().parse(opfBytes.inputStream())
            } catch (e: Exception) {
                throw BookParseException("This EPUB's table of contents could not be read.")
            }
            val all = ArrayList<Element>()
            collect(doc.documentElement, all)
            fun local(e: Element): String = e.tagName.substringAfter(':').lowercase()

            val title = all.firstOrNull { local(it) == "title" }?.textContent?.let { HtmlText.clean(it) }
            val author = all.firstOrNull { local(it) == "creator" }?.textContent?.let { HtmlText.clean(it) }

            val manifest = HashMap<String, Pair<String, String>>()
            for (e in all) {
                if (local(e) == "item") {
                    manifest[e.getAttribute("id")] = Pair(e.getAttribute("href"), e.getAttribute("media-type"))
                }
            }
            val blocks = ArrayList<Block>()
            for (e in all) {
                if (local(e) != "itemref") continue
                val item = manifest[e.getAttribute("idref")] ?: continue
                val type = item.second.lowercase()
                val href = item.first.substringBefore('#')
                val isHtml = type.contains("html") || href.endsWith(".xhtml", true) || href.endsWith(".html", true) || href.endsWith(".htm", true)
                if (!isHtml) continue
                val decoded = try {
                    URLDecoder.decode(href.replace("+", "%2B"), "UTF-8")
                } catch (ex: Exception) {
                    href
                }
                val path = normalize(if (baseDir.isEmpty()) decoded else "$baseDir/$decoded")
                val bytes = readEntry(z, path) ?: readEntry(z, decoded) ?: continue
                val docBlocks = HtmlText.blocks(decodeHtml(bytes))
                if (docBlocks.isEmpty()) continue
                blocks.add(docBlocks[0].copy(breakBefore = true))
                for (k in 1 until docBlocks.size) blocks.add(docBlocks[k])
            }
            if (blocks.isEmpty()) throw BookParseException("No readable text was found in this EPUB.")
            return ParsedBook(
                title = if (title.isNullOrBlank()) fallbackTitle else title,
                author = author ?: "",
                chapters = Chapterizer.build(blocks)
            )
        }
    }

    private fun collect(node: Node?, out: MutableList<Element>) {
        if (node == null) return
        if (node is Element) out.add(node)
        val children = node.childNodes
        for (i in 0 until children.length) collect(children.item(i), out)
    }

    private fun normalize(path: String): String {
        val parts = ArrayList<String>()
        for (seg in path.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun readEntry(zip: ZipFile, name: String): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    private fun decodeHtml(bytes: ByteArray): String {
        val head = String(bytes, 0, minOf(bytes.size, 400), Charsets.ISO_8859_1)
        val declared = Regex("(?:encoding|charset)\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)").find(head)?.groupValues?.get(1)
        val charset = try {
            if (declared != null && !declared.equals("utf-8", true)) Charset.forName(declared) else null
        } catch (e: Exception) {
            null
        }
        return decodeText(bytes, charset)
    }
}

/** Reader for DRM-free Mobipocket / Kindle (MOBI, AZW, AZW3, PRC) files. */
object MobiParser {
    fun parse(file: File, fallbackTitle: String): ParsedBook {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 100) throw BookParseException("This Kindle file is damaged.")
            val head = ByteArray(78)
            raf.readFully(head)
            val magic = String(head, 60, 8, Charsets.ISO_8859_1)
            if (magic != "BOOKMOBI" && magic != "TEXtREAd") {
                throw BookParseException("This is not a MOBI or AZW3 book.")
            }
            val numRecords = u16(head, 76)
            if (numRecords < 2) throw BookParseException("This Kindle file is damaged.")
            val table = ByteArray(numRecords * 8)
            raf.readFully(table)
            val offsets = LongArray(numRecords + 1)
            for (i in 0 until numRecords) offsets[i] = u32(table, i * 8)
            offsets[numRecords] = raf.length()

            fun record(i: Int): ByteArray {
                val len = (offsets[i + 1] - offsets[i]).toInt()
                if (len < 0 || len > 16 * 1024 * 1024) throw BookParseException("This Kindle file is damaged.")
                val b = ByteArray(len)
                raf.seek(offsets[i])
                raf.readFully(b)
                return b
            }

            val r0 = record(0)
            if (r0.size < 16) throw BookParseException("This Kindle file is damaged.")
            val compression = u16(r0, 0)
            val textLength = u32(r0, 4)
            val textRecords = u16(r0, 8)
            val encryption = u16(r0, 12)
            if (encryption != 0) {
                throw BookParseException("This Kindle book is copy-protected (DRM) and cannot be opened.")
            }
            if (compression == 17480) {
                throw BookParseException("This Kindle book uses HUFF/CDIC compression, which is not supported yet. Converting it to EPUB will work.")
            }
            if (compression != 1 && compression != 2) throw BookParseException("Unknown Kindle compression type.")

            var charset: Charset = charset("windows-1252")
            var title = String(head, 0, 32, Charsets.ISO_8859_1).substringBefore('\u0000').replace('_', ' ').trim()
            var author = ""
            var extraFlags = 0
            val isMobi = r0.size >= 24 && String(r0, 16, 4, Charsets.ISO_8859_1) == "MOBI"
            if (isMobi) {
                val headerLength = u32(r0, 20).toInt()
                if (r0.size >= 32 && u32(r0, 28) == 65001L) charset = Charsets.UTF_8
                val fileVersion = if (r0.size >= 0x6C) u32(r0, 0x68) else 0L
                if (headerLength >= 0xE4 && fileVersion >= 5 && r0.size >= 0xF4) extraFlags = u16(r0, 0xF2)
                if (r0.size >= 92) {
                    val nameOffset = u32(r0, 84).toInt()
                    val nameLength = u32(r0, 88).toInt()
                    if (nameOffset > 0 && nameLength in 1..1000 && nameOffset + nameLength <= r0.size) {
                        title = String(r0, nameOffset, nameLength, charset).trim()
                    }
                }
                val hasExth = r0.size >= 132 && (u32(r0, 128) and 0x40L) != 0L
                val exth = 16 + headerLength
                if (hasExth && exth + 12 <= r0.size && String(r0, exth, 4, Charsets.ISO_8859_1) == "EXTH") {
                    val count = u32(r0, exth + 8).toInt()
                    var p = exth + 12
                    var k = 0
                    while (k < count && p + 8 <= r0.size) {
                        val type = u32(r0, p).toInt()
                        val len = u32(r0, p + 4).toInt()
                        if (len < 8 || p + len > r0.size) break
                        val value = String(r0, p + 8, len - 8, charset).trim()
                        if (type == 100 && author.isEmpty()) author = value
                        if (type == 503 && value.isNotEmpty()) title = value
                        p += len
                        k++
                    }
                }
            }

            val raw = ByteArrayOutputStream(maxOf(4096, textLength.toInt().coerceIn(0, 64 * 1024 * 1024)))
            val last = minOf(textRecords, numRecords - 1)
            for (i in 1..last) {
                val rec = record(i)
                val size = rec.size - trailingSize(rec, extraFlags)
                if (size <= 0) continue
                if (compression == 1) raw.write(rec, 0, size) else palmDocDecompress(rec, size, raw)
            }
            var html = String(raw.toByteArray(), charset)
            // KF8 files append stylesheets after the last document; drop them.
            val end = html.lastIndexOf("</html>", ignoreCase = true)
            if (end > 0) html = html.substring(0, end)

            val blocks = if (html.indexOf('<') < 0) {
                Chapterizer.plainTextBlocks(TxtParser.toParagraphs(html.replace("\r\n", "\n")))
            } else {
                // Each <html> or <body> document inside a KF8 book starts a new section.
                HtmlText.blocks(html.replace(Regex("<body[ >]", RegexOption.IGNORE_CASE)) { "<mbp:pagebreak/>" + it.value })
            }
            if (blocks.isEmpty()) throw BookParseException("No readable text was found in this Kindle book.")
            return ParsedBook(
                title = if (title.isBlank()) fallbackTitle else title,
                author = author,
                chapters = Chapterizer.build(blocks)
            )
        }
    }

    private fun u16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun trailingEntry(data: ByteArray, sizeIn: Int): Int {
        var size = sizeIn
        var bitpos = 0
        var result = 0
        if (size <= 0) return 0
        while (true) {
            val v = data[size - 1].toInt() and 0xFF
            result = result or ((v and 0x7F) shl bitpos)
            bitpos += 7
            size--
            if ((v and 0x80) != 0 || bitpos >= 28 || size == 0) return result
        }
    }

    private fun trailingSize(data: ByteArray, flags: Int): Int {
        var num = 0
        var test = flags shr 1
        while (test != 0) {
            if ((test and 1) != 0) num += trailingEntry(data, data.size - num)
            test = test shr 1
        }
        if ((flags and 1) != 0 && data.size - num - 1 >= 0) {
            num += (data[data.size - num - 1].toInt() and 0x3) + 1
        }
        return num.coerceIn(0, data.size)
    }

    private fun palmDocDecompress(src: ByteArray, len: Int, sink: ByteArrayOutputStream) {
        val out = ByteArray(8192 + len * 8)
        var o = 0
        var i = 0
        while (i < len) {
            val c = src[i++].toInt() and 0xFF
            when {
                c == 0 || c in 0x09..0x7F -> out[o++] = c.toByte()
                c in 1..8 -> {
                    var k = 0
                    while (k < c && i < len) {
                        out[o++] = src[i++]
                        k++
                    }
                }
                c in 0x80..0xBF -> {
                    if (i >= len) break
                    val pair = (c shl 8) or (src[i++].toInt() and 0xFF)
                    val dist = (pair shr 3) and 0x7FF
                    val count = (pair and 7) + 3
                    if (dist == 0 || dist > o) continue
                    var k = 0
                    while (k < count) {
                        out[o] = out[o - dist]
                        o++
                        k++
                    }
                }
                else -> {
                    out[o++] = ' '.code.toByte()
                    out[o++] = (c xor 0x80).toByte()
                }
            }
            if (o > out.size - 16) break
        }
        sink.write(out, 0, o)
    }
}
