package com.narra.reader.parse

/** A block of text pulled out of a book file. [heading] is 0 for body text, 1-6 for headings. */
data class Block(val text: String, val heading: Int = 0, val breakBefore: Boolean = false)

data class ParsedChapter(val title: String, val paragraphs: List<String>, val hasHeading: Boolean)

data class ParsedBook(val title: String, val author: String, val chapters: List<ParsedChapter>) {
    val charCount: Int get() = chapters.sumOf { c -> c.paragraphs.sumOf { it.length } }
}

class BookParseException(message: String) : Exception(message)

/** Tolerant HTML to text conversion. No external dependencies so it runs anywhere. */
object HtmlText {
    private val blockTags = setOf(
        "p", "div", "br", "li", "tr", "blockquote", "section", "article", "hr", "table",
        "ul", "ol", "dd", "dt", "pre", "body", "html", "figcaption", "figure", "aside",
        "header", "footer", "nav", "main", "center", "address", "caption"
    )
    private val skipTags = setOf("script", "style", "head", "svg", "math", "rt", "rp")
    private val pageBreakTags = setOf("mbp:pagebreak", "pagebreak")
    private val footnoteMark = Regex("^[\\[(]?[0-9*\u2020\u2021]{1,4}[\\])]?$")

    private val entities: Map<String, String> = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "mdash" to "\u2014", "ndash" to "\u2013", "hellip" to "\u2026", "lsquo" to "\u2018",
        "rsquo" to "\u2019", "ldquo" to "\u201C", "rdquo" to "\u201D", "laquo" to "\u00AB",
        "raquo" to "\u00BB", "iexcl" to "\u00A1", "iquest" to "\u00BF", "copy" to "\u00A9",
        "reg" to "\u00AE", "trade" to "\u2122", "deg" to "\u00B0", "middot" to "\u00B7",
        "bull" to "\u2022", "sect" to "\u00A7", "para" to "\u00B6", "euro" to "\u20AC",
        "pound" to "\u00A3", "cent" to "\u00A2", "yen" to "\u00A5", "frac12" to "\u00BD",
        "frac14" to "\u00BC", "frac34" to "\u00BE", "times" to "\u00D7", "divide" to "\u00F7",
        "shy" to "", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "zwnj" to "", "zwj" to "",
        "sbquo" to "\u201A", "bdquo" to "\u201E", "prime" to "\u2032", "Prime" to "\u2033",
        "aacute" to "\u00E1", "eacute" to "\u00E9", "iacute" to "\u00ED", "oacute" to "\u00F3",
        "uacute" to "\u00FA", "Aacute" to "\u00C1", "Eacute" to "\u00C9", "Iacute" to "\u00CD",
        "Oacute" to "\u00D3", "Uacute" to "\u00DA", "ntilde" to "\u00F1", "Ntilde" to "\u00D1",
        "uuml" to "\u00FC", "Uuml" to "\u00DC", "agrave" to "\u00E0", "egrave" to "\u00E8",
        "igrave" to "\u00EC", "ograve" to "\u00F2", "ugrave" to "\u00F9", "acirc" to "\u00E2",
        "ecirc" to "\u00EA", "icirc" to "\u00EE", "ocirc" to "\u00F4", "ucirc" to "\u00FB",
        "auml" to "\u00E4", "euml" to "\u00EB", "iuml" to "\u00EF", "ouml" to "\u00F6",
        "ccedil" to "\u00E7", "Ccedil" to "\u00C7", "atilde" to "\u00E3", "otilde" to "\u00F5",
        "aring" to "\u00E5", "oslash" to "\u00F8", "aelig" to "\u00E6", "szlig" to "\u00DF",
        "ordf" to "\u00AA", "ordm" to "\u00BA"
    )

    fun decodeEntities(s: String): String {
        if (s.indexOf('&') < 0) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                val semi = s.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 10)) {
                    val name = s.substring(i + 1, semi)
                    val rep: String? = if (name[0] == '#') {
                        val code = try {
                            if (name.length > 1 && (name[1] == 'x' || name[1] == 'X')) {
                                name.substring(2).toInt(16)
                            } else {
                                name.substring(1).toInt()
                            }
                        } catch (e: NumberFormatException) {
                            -1
                        }
                        if (code in 1..0x10FFFF) String(Character.toChars(code)) else null
                    } else {
                        entities[name]
                    }
                    if (rep != null) {
                        sb.append(rep)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    fun clean(raw: CharSequence): String {
        val sb = StringBuilder(raw.length)
        var lastSpace = true
        for (ch in raw) {
            val c = if (ch == '\u00A0' || ch == '\u2007' || ch == '\u202F') ' ' else ch
            if (c == '\u00AD' || c == '\u200B' || c == '\uFEFF') continue
            if (c.isWhitespace()) {
                if (!lastSpace) sb.append(' ')
                lastSpace = true
            } else {
                sb.append(c)
                lastSpace = false
            }
        }
        return sb.toString().trim()
    }

    fun blocks(html: String): List<Block> {
        val out = ArrayList<Block>()
        val cur = StringBuilder()
        var heading = 0
        var pendingBreak = false
        val n = html.length
        var i = 0

        fun flush() {
            val text = clean(decodeEntities(cur.toString()))
            cur.setLength(0)
            if (text.isNotEmpty()) {
                out.add(Block(text, heading, pendingBreak))
                pendingBreak = false
            }
        }

        while (i < n) {
            val c = html[i]
            if (c != '<') {
                cur.append(c)
                i++
                continue
            }
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            if (html.startsWith("<![CDATA[", i)) {
                val end = html.indexOf("]]>", i + 9)
                val stop = if (end < 0) n else end
                cur.append(html, i + 9, stop)
                i = if (end < 0) n else end + 3
                continue
            }
            val close = html.indexOf('>', i + 1)
            if (close < 0) {
                // A stray '<' with no tag end: treat as text.
                cur.append(c)
                i++
                continue
            }
            var j = i + 1
            val closing = j < close && html[j] == '/'
            if (closing) j++
            val nameStart = j
            while (j < close && !html[j].isWhitespace() && html[j] != '/') j++
            val name = html.substring(nameStart, j).lowercase()
            if (name.isEmpty() || !(name[0].isLetter() || name[0] == '!' || name[0] == '?')) {
                // Not really a tag (for example "a < b"): keep the character.
                cur.append(c)
                i++
                continue
            }
            i = close + 1
            when {
                name in skipTags -> {
                    if (!closing && html[close - 1] != '/') {
                        val endTag = "</$name"
                        val end = indexOfIgnoreCase(html, endTag, i)
                        if (end < 0) {
                            i = n
                        } else {
                            val gt = html.indexOf('>', end)
                            i = if (gt < 0) n else gt + 1
                        }
                    }
                    if (name == "head") flush()
                }
                name in pageBreakTags -> {
                    flush()
                    heading = 0
                    pendingBreak = true
                }
                name.length == 2 && name[0] == 'h' && name[1] in '1'..'6' -> {
                    flush()
                    heading = if (closing) 0 else name[1] - '0'
                }
                name == "title" -> {
                    // Titles live in <head>, which is skipped; a stray one is ignored.
                    flush()
                }
                name in blockTags -> {
                    val keep = heading
                    flush()
                    // A <br> inside a heading should not end the heading.
                    heading = if (name == "br") keep else 0
                }
                name == "sup" && !closing -> {
                    // Drop footnote markers such as <sup>12</sup> so they are not read aloud.
                    val end = indexOfIgnoreCase(html, "</sup", i)
                    if (end in i..(i + 80)) {
                        val inner = html.substring(i, end).replace(Regex("<[^>]*>"), "").trim()
                        if (inner.isEmpty() || footnoteMark.matches(inner)) {
                            val gt = html.indexOf('>', end)
                            i = if (gt < 0) n else gt + 1
                        }
                    }
                }
                name == "td" || name == "th" || name == "img" -> cur.append(' ')
                else -> Unit
            }
        }
        flush()
        return out
    }

    private fun indexOfIgnoreCase(s: String, needle: String, from: Int): Int {
        val max = s.length - needle.length
        var i = from
        while (i <= max) {
            if (s.regionMatches(i, needle, 0, needle.length, ignoreCase = true)) return i
            i++
        }
        return -1
    }
}

/** Turns a flat list of blocks into chapters. */
object Chapterizer {
    private val headingWords = Regex(
        "^(chapter|cap[ií]tulo|part|parte|book|libro|prologue|pr[oó]logo|epilogue|ep[ií]logo|" +
            "introduction|introducci[oó]n|preface|prefacio|foreword|appendix|ap[eé]ndice|" +
            "acknowledg(e)?ments|agradecimientos|contents|[ií]ndice)\\b.{0,70}$",
        RegexOption.IGNORE_CASE
    )

    fun looksLikeHeading(line: String): Boolean {
        if (line.length > 80 || line.isEmpty()) return false
        val last = line[line.length - 1]
        if (last == ',' || last == ';') return false
        if (!headingWords.matches(line)) return false
        // "Part of the reason was..." is a sentence, not a heading.
        val words = line.split(' ')
        if (words.size > 2 && last == '.') return false
        if (words.size >= 2) {
            val second = words[1]
            val numeric = second.any { it.isDigit() } ||
                second.all { it.uppercaseChar() in "IVXLCDM.:" } ||
                second.lowercase().trimEnd('.', ':') in numberWords
            val firstWord = words[0].lowercase()
            val needsNumber = firstWord in setOf("chapter", "capítulo", "capitulo", "part", "parte", "book", "libro")
            if (needsNumber && !numeric) return false
        } else {
            val firstWord = words[0].lowercase().trimEnd('.', ':')
            if (firstWord in setOf("part", "parte", "book", "libro", "contents")) return false
        }
        return true
    }

    private val numberWords = setOf(
        "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
        "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
        "twenty", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez",
        "once", "doce", "trece", "catorce", "quince", "primero", "primera", "segundo", "segunda",
        "tercero", "tercera", "first", "second", "third", "the"
    )

    fun plainTextBlocks(paragraphs: List<String>): List<Block> =
        paragraphs.map { p -> if (looksLikeHeading(p)) Block(p, heading = 2) else Block(p) }

    fun build(blocks: List<Block>, fallbackTitlePrefix: String = "Section"): List<ParsedChapter> {
        class Draft(var title: String?, val paras: ArrayList<String> = ArrayList())

        val drafts = ArrayList<Draft>()
        var cur = Draft(null)
        var chars = 0
        for (b in blocks) {
            val startsChapter = b.breakBefore || (b.heading in 1..2)
            // Consecutive headings (e.g. "Chapter 1" then "The Beginning") stay together.
            val lastWasHeadingOnly = cur.title != null && chars == 0
            if (startsChapter && cur.paras.isNotEmpty() && !(b.heading in 1..2 && lastWasHeadingOnly && !b.breakBefore)) {
                drafts.add(cur)
                cur = Draft(null)
                chars = 0
            }
            if (b.heading in 1..3 && cur.title == null && cur.paras.size < 2) {
                cur.title = b.text
            } else if (b.heading in 1..2 && lastWasHeadingOnly && cur.title != null && cur.title!!.length < 60) {
                cur.title = cur.title + " \u00B7 " + b.text
            }
            cur.paras.add((if (b.heading in 1..3) HEADING_MARK else "") + b.text)
            if (b.heading == 0) chars += b.text.length
        }
        if (cur.paras.isNotEmpty()) drafts.add(cur)

        // Fold tiny fragments (cover pages, blank title pages) into the following chapter.
        val merged = ArrayList<Draft>()
        var carry: Draft? = null
        for (d in drafts) {
            val pending = carry
            if (pending != null) {
                pending.paras.addAll(d.paras)
                if (pending.title == null) pending.title = d.title
                carry = null
                if (pending.paras.sumOf { it.length } < 250 && pending.title == null) carry = pending else merged.add(pending)
                continue
            }
            val size = d.paras.sumOf { it.length }
            if (size < 250 && d.title == null) carry = d else merged.add(d)
        }
        carry?.let { tail ->
            if (merged.isNotEmpty()) merged[merged.size - 1].paras.addAll(tail.paras) else merged.add(tail)
        }

        return merged.mapIndexed { idx, d ->
            val t = d.title
            ParsedChapter(
                title = if (t.isNullOrBlank()) "$fallbackTitlePrefix ${idx + 1}" else t.take(90),
                paragraphs = d.paras,
                hasHeading = !t.isNullOrBlank()
            )
        }
    }

    /** Paragraphs that are headings carry this prefix in storage. */
    const val HEADING_MARK = "\u0001"
}

/** Splits paragraphs into speakable sentences. */
object Sentences {
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "sr", "sra", "srta", "st", "vs", "etc", "jr", "vol",
        "cap", "ud", "uds", "vd", "vds", "dña", "av", "gen", "col", "lt", "sgt", "capt", "rev",
        "mt", "fig", "núm", "pág", "pp", "ee", "uu", "inc", "ltd", "co", "approx", "dept", "gov"
    )
    private const val TERMINATORS = ".!?\u2026"
    private const val CLOSERS = "\"'\u201D\u2019\u00BB)]"
    private const val OPENERS = "\"'\u201C\u2018\u00AB\u00BF\u00A1\u2014\u2013-(["

    fun split(paragraph: String, maxLen: Int = 240): List<String> {
        val p = paragraph
        val n = p.length
        val raw = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < n) {
            val c = p[i]
            if (TERMINATORS.indexOf(c) >= 0) {
                var j = i + 1
                while (j < n && TERMINATORS.indexOf(p[j]) >= 0) j++
                while (j < n && CLOSERS.indexOf(p[j]) >= 0) j++
                if (j >= n) break
                if (p[j].isWhitespace()) {
                    var k = j
                    while (k < n && p[k].isWhitespace()) k++
                    val abbreviation = c == '.' && j == i + 1 && isAbbreviation(p, start, i)
                    if (k < n && isSentenceStart(p[k]) && !abbreviation) {
                        raw.add(p.substring(start, j).trim())
                        start = k
                        i = k
                        continue
                    }
                }
                i = j
                continue
            }
            i++
        }
        if (start < n) raw.add(p.substring(start).trim())

        // Break up very long sentences at natural pauses.
        val sized = ArrayList<String>()
        for (s in raw) {
            if (s.isEmpty()) continue
            if (s.length <= maxLen) sized.add(s) else sized.addAll(splitLong(s, maxLen))
        }

        // Glue very short fragments ("Yes.") to their neighbour so speech flows.
        val out = ArrayList<String>()
        var idx = 0
        while (idx < sized.size) {
            var s = sized[idx]
            while (s.length < 24 && idx + 1 < sized.size && s.length + sized[idx + 1].length + 1 <= 200) {
                idx++
                s = s + " " + sized[idx]
            }
            out.add(s)
            idx++
        }
        return out
    }

    private fun isSentenceStart(c: Char): Boolean =
        c.isUpperCase() || c.isDigit() || OPENERS.indexOf(c) >= 0

    private fun isAbbreviation(p: String, start: Int, dot: Int): Boolean {
        var b = dot - 1
        while (b >= start && (p[b].isLetter())) b--
        val word = p.substring(b + 1, dot)
        if (word.isEmpty()) return false
        // Initials such as "J. R. R. Tolkien" and forms like "e.g."
        if (word.length == 1 && (word[0].isUpperCase() || (b >= start && p[b] == '.'))) return true
        return word.lowercase() in abbreviations
    }

    private fun splitLong(s: String, maxLen: Int): List<String> {
        val out = ArrayList<String>()
        var rest = s
        while (rest.length > maxLen) {
            val target = minOf(maxLen, rest.length - 1)
            var cut = -1
            for (sep in arrayOf("; ", ": ", " \u2014 ", ", ", " ")) {
                val at = rest.lastIndexOf(sep, target)
                if (at > maxLen / 3) {
                    cut = at + sep.length
                    break
                }
            }
            if (cut <= 0) cut = target
            out.add(rest.substring(0, cut).trim())
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    /** True when there is something a voice can actually say. */
    fun speakable(s: String): Boolean = s.any { it.isLetterOrDigit() }
}

object LanguageGuess {
    private val es = setOf(
        "el", "la", "los", "las", "de", "que", "y", "en", "un", "una", "por", "con", "para", "no",
        "se", "su", "al", "lo", "como", "pero", "sus", "le", "ya", "porque", "cuando", "muy", "sin",
        "sobre", "también", "hasta", "donde", "quien", "desde", "todo", "nos", "uno", "ni", "ese",
        "eso", "había", "era", "fue", "más", "es", "del", "esta", "está", "tiene", "qué", "sí"
    )
    private val en = setOf(
        "the", "of", "and", "to", "in", "that", "was", "he", "it", "his", "her", "with", "as", "for",
        "had", "you", "not", "be", "on", "at", "by", "which", "have", "from", "this", "but", "she",
        "they", "were", "are", "or", "an", "there", "been", "one", "all", "would", "their", "we",
        "him", "what", "is", "when", "who", "will", "said", "them", "could", "my", "me", "so"
    )

    /** Returns "es" or "en". */
    fun detect(sample: String): String {
        var e = 0
        var s = 0
        val word = StringBuilder()
        fun endWord() {
            if (word.isNotEmpty()) {
                val w = word.toString()
                if (w in es) s++
                if (w in en) e++
                word.setLength(0)
            }
        }
        for (ch in sample) {
            if (ch.isLetter()) {
                word.append(ch.lowercaseChar())
                if (ch == '\u00F1' || ch == '\u00BF' || ch == '\u00A1') s++
            } else {
                if (ch == '\u00BF' || ch == '\u00A1') s += 2
                endWord()
            }
        }
        endWord()
        return if (s > e) "es" else "en"
    }
}
