package com.narra.reader.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.narra.reader.parse.BookParseException
import com.narra.reader.parse.Chapterizer
import com.narra.reader.parse.EpubParser
import com.narra.reader.parse.LanguageGuess
import com.narra.reader.parse.MobiParser
import com.narra.reader.parse.ParsedBook
import com.narra.reader.parse.PdfExtractor
import com.narra.reader.parse.Sentences
import com.narra.reader.parse.TxtParser
import com.narra.reader.tts.TtsEngine
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class Chapter(val title: String, val startPara: Int)

data class Book(
    val id: String,
    val title: String,
    val author: String,
    val lang: String,
    val format: String,
    val added: Long,
    val chapters: List<Chapter>,
    val paraCount: Int,
    val charCount: Int
)

class Segment(val text: String, val paraStart: Boolean, val heading: Boolean)

/** A book split into speakable sentences, ready to read aloud and display. */
class BookContent(
    val bookId: String,
    val segments: List<Segment>,
    val chapterStarts: IntArray,
    val chapterTitles: List<String>
) {
    private val charsBefore: IntArray = IntArray(segments.size + 1).also { acc ->
        for (i in segments.indices) acc[i + 1] = acc[i] + segments[i].text.length
    }

    val totalChars: Int get() = charsBefore[segments.size]

    fun charsBefore(segment: Int): Int = charsBefore[segment.coerceIn(0, segments.size)]

    fun chapterOf(segment: Int): Int {
        var result = 0
        for (i in chapterStarts.indices) {
            if (chapterStarts[i] <= segment) result = i else break
        }
        return result
    }

    fun chapterTitleAt(segment: Int): String =
        if (chapterTitles.isEmpty()) "" else chapterTitles[chapterOf(segment)]
}

sealed class ImportState {
    object Idle : ImportState()
    data class Working(val name: String) : ImportState()
    data class Done(val bookId: String) : ImportState()
    data class Failed(val message: String) : ImportState()
}

class Library private constructor(private val app: Context) {
    private val root = File(app.filesDir, "books")
    private val prefs = app.getSharedPreferences("narra", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _books = MutableStateFlow<List<Book>>(emptyList())
    val books: StateFlow<List<Book>> = _books

    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState

    private var cached: BookContent? = null

    init {
        root.mkdirs()
        val loaded = ArrayList<Book>()
        val fractions = HashMap<String, Float>()
        for (dir in root.listFiles() ?: emptyArray()) {
            val meta = File(dir, "book.json")
            if (!meta.exists()) continue
            try {
                val book = fromJson(JSONObject(meta.readText()))
                loaded.add(book)
                fractions[book.id] = prefs.getFloat("frac_" + book.id, 0f)
            } catch (e: Exception) {
                Log.w(TAG, "Skipping unreadable book in " + dir.name, e)
            }
        }
        loaded.sortByDescending { it.added }
        _books.value = loaded
        _progress.value = fractions
    }

    fun book(id: String): Book? = _books.value.firstOrNull { it.id == id }

    // ---- reading position -------------------------------------------------------------

    val lastBookId: String?
        get() = prefs.getString("last", null)?.takeIf { book(it) != null }

    fun savedSegment(id: String): Int = prefs.getInt("seg_$id", 0)

    fun savePosition(id: String, segment: Int, fraction: Float) {
        prefs.edit().putInt("seg_$id", segment).putFloat("frac_$id", fraction).putString("last", id).apply()
        _progress.update { it + (id to fraction) }
    }

    // ---- listening preferences --------------------------------------------------------

    var speed: Float
        get() = prefs.getFloat("speed", 1.0f)
        set(value) = prefs.edit().putFloat("speed", value).apply()

    /** "kokoro" (most natural) or "supertonic" (lighter and faster). */
    var engine: String
        get() = prefs.getString("engine", TtsEngine.KOKORO) ?: TtsEngine.KOKORO
        set(value) = prefs.edit().putString("engine", value).apply()

    fun voiceFor(lang: String): Int {
        val current = engine
        val options = TtsEngine.voices(current, lang)
        val saved = prefs.getInt("voice_${current}_$lang", -1)
        return if (options.any { it.id == saved }) saved else options.first().id
    }

    fun setVoiceFor(lang: String, voice: Int) = prefs.edit().putInt("voice_${engine}_$lang", voice).apply()

    fun setLanguage(id: String, lang: String) {
        val current = book(id) ?: return
        if (current.lang == lang) return
        val updated = current.copy(lang = lang)
        File(File(root, id), "book.json").writeText(toJson(updated).toString())
        _books.update { list -> list.map { if (it.id == id) updated else it } }
    }

    // ---- content ----------------------------------------------------------------------

    @Synchronized
    fun content(id: String): BookContent {
        cached?.let { if (it.bookId == id) return it }
        val book = book(id) ?: throw IllegalStateException("Book not found")
        val paragraphs = File(File(root, id), "paras.txt").readLines()
        val segments = ArrayList<Segment>(paragraphs.size * 3)
        val paraToSegment = IntArray(paragraphs.size + 1)
        for ((index, line) in paragraphs.withIndex()) {
            paraToSegment[index] = segments.size
            val heading = line.startsWith(Chapterizer.HEADING_MARK)
            val text = if (heading) line.substring(1) else line
            if (text.isBlank()) continue
            if (heading) {
                segments.add(Segment(text, paraStart = true, heading = true))
            } else {
                var first = true
                for (sentence in Sentences.split(text)) {
                    segments.add(Segment(sentence, paraStart = first, heading = false))
                    first = false
                }
            }
        }
        paraToSegment[paragraphs.size] = segments.size
        val starts = IntArray(book.chapters.size) { i ->
            paraToSegment[book.chapters[i].startPara.coerceIn(0, paragraphs.size)]
        }
        val result = BookContent(id, segments, starts, book.chapters.map { it.title })
        cached = result
        return result
    }

    // ---- import / delete --------------------------------------------------------------

    fun clearImportState() {
        _importState.value = ImportState.Idle
    }

    fun importBook(uri: Uri) {
        if (_importState.value is ImportState.Working) return
        val name = displayName(uri)
        _importState.value = ImportState.Working(name)
        scope.launch {
            val temp = File(app.cacheDir, "import-" + UUID.randomUUID().toString())
            try {
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw BookParseException("That file could not be opened.")
                input.use { stream -> temp.outputStream().use { stream.copyTo(it) } }
                val format = detectFormat(temp, name)
                val fallbackTitle = name.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Untitled" }
                val parsed: ParsedBook = when (format) {
                    "pdf" -> PdfExtractor.extract(app, temp, fallbackTitle)
                    "epub" -> EpubParser.parse(temp, fallbackTitle)
                    "mobi" -> MobiParser.parse(temp, fallbackTitle)
                    "txt" -> TxtParser.parse(temp, fallbackTitle)
                    else -> throw BookParseException("Narra can open PDF, EPUB, MOBI, AZW3 and TXT files.")
                }
                if (parsed.charCount < 20) throw BookParseException("No readable text was found in this file.")
                val book = store(parsed, format)
                _books.update { listOf(book) + it }
                _importState.value = ImportState.Done(book.id)
            } catch (e: BookParseException) {
                _importState.value = ImportState.Failed(e.message ?: "This file could not be opened.")
            } catch (e: OutOfMemoryError) {
                _importState.value = ImportState.Failed("This file is too large to open on this phone.")
            } catch (e: Exception) {
                Log.e(TAG, "Import failed", e)
                _importState.value = ImportState.Failed("This file could not be opened.")
            } finally {
                temp.delete()
            }
        }
    }

    private fun store(parsed: ParsedBook, format: String): Book {
        val id = UUID.randomUUID().toString()
        val dir = File(root, id)
        dir.mkdirs()
        val chapters = ArrayList<Chapter>()
        var paraIndex = 0
        val sample = StringBuilder()
        File(dir, "paras.txt").bufferedWriter().use { writer ->
            for (chapter in parsed.chapters) {
                chapters.add(Chapter(chapter.title, paraIndex))
                for (para in chapter.paragraphs) {
                    val line = para.replace('\n', ' ')
                    writer.write(line)
                    writer.write("\n")
                    paraIndex++
                    if (sample.length < 6000 && !line.startsWith(Chapterizer.HEADING_MARK)) sample.append(line).append(' ')
                }
            }
        }
        val book = Book(
            id = id,
            title = parsed.title.take(200),
            author = parsed.author.take(120),
            lang = LanguageGuess.detect(sample.toString()),
            format = format,
            added = System.currentTimeMillis(),
            chapters = chapters,
            paraCount = paraIndex,
            charCount = parsed.charCount
        )
        File(dir, "book.json").writeText(toJson(book).toString())
        return book
    }

    fun delete(id: String) {
        _books.update { list -> list.filter { it.id != id } }
        _progress.update { it - id }
        prefs.edit().remove("seg_$id").remove("frac_$id").apply()
        synchronized(this) { if (cached?.bookId == id) cached = null }
        scope.launch { File(root, id).deleteRecursively() }
    }

    private fun displayName(uri: Uri): String {
        try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val value = cursor.getString(0)
                    if (!value.isNullOrBlank()) return value
                }
            }
        } catch (e: Exception) {
            // Fall through to the path.
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "Book"
    }

    private fun detectFormat(file: File, name: String): String {
        val head = ByteArray(68)
        val read = file.inputStream().use { it.read(head) }
        if (read >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() && head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()) return "pdf"
        if (read >= 68) {
            val magic = String(head, 60, 8, Charsets.ISO_8859_1)
            if (magic == "BOOKMOBI" || magic == "TEXtREAd") return "mobi"
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (read >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) {
            return if (ext == "epub" || ext.isEmpty() || ext == "zip" || ext == "kepub") "epub" else if (ext == "docx") "unsupported" else "epub"
        }
        return when (ext) {
            "pdf" -> "pdf"
            "epub" -> "epub"
            "mobi", "azw", "azw3", "prc", "kf8" -> "mobi"
            "txt", "text", "md", "" -> "txt"
            else -> "unsupported"
        }
    }

    private fun toJson(book: Book): JSONObject {
        val chapters = JSONArray()
        for (c in book.chapters) chapters.put(JSONObject().put("title", c.title).put("start", c.startPara))
        return JSONObject()
            .put("id", book.id)
            .put("title", book.title)
            .put("author", book.author)
            .put("lang", book.lang)
            .put("format", book.format)
            .put("added", book.added)
            .put("paraCount", book.paraCount)
            .put("charCount", book.charCount)
            .put("chapters", chapters)
    }

    private fun fromJson(o: JSONObject): Book {
        val array = o.getJSONArray("chapters")
        val chapters = ArrayList<Chapter>(array.length())
        for (i in 0 until array.length()) {
            val c = array.getJSONObject(i)
            chapters.add(Chapter(c.getString("title"), c.getInt("start")))
        }
        return Book(
            id = o.getString("id"),
            title = o.getString("title"),
            author = o.optString("author", ""),
            lang = o.optString("lang", "en"),
            format = o.optString("format", ""),
            added = o.optLong("added", 0L),
            chapters = chapters,
            paraCount = o.optInt("paraCount", 0),
            charCount = o.optInt("charCount", 0)
        )
    }

    companion object {
        private const val TAG = "NarraLibrary"

        @Volatile
        private var instance: Library? = null

        fun get(context: Context): Library =
            instance ?: synchronized(this) {
                instance ?: Library(context.applicationContext).also { instance = it }
            }
    }
}
