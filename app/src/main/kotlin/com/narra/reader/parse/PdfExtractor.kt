package com.narra.reader.parse

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/** Pulls the text out of a PDF page by page; paragraph rebuilding lives in [PdfText]. */
object PdfExtractor {
    fun extract(context: Context, file: File, fallbackTitle: String): ParsedBook {
        PDFBoxResourceLoader.init(context.applicationContext)
        val document = try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly())
        } catch (e: InvalidPasswordException) {
            throw BookParseException("This PDF is password-protected.")
        } catch (e: Exception) {
            throw BookParseException("This PDF could not be opened.")
        }
        val pages = ArrayList<String>()
        var title: String? = null
        var author: String? = null
        try {
            try {
                title = document.documentInformation?.title
                author = document.documentInformation?.author
            } catch (e: Exception) {
                // Metadata is optional.
            }
            val stripper = PDFTextStripper()
            val count = document.numberOfPages
            for (page in 1..count) {
                stripper.startPage = page
                stripper.endPage = page
                val text = try {
                    stripper.getText(document)
                } catch (e: Exception) {
                    ""
                }
                pages.add(text)
            }
        } finally {
            try {
                document.close()
            } catch (e: Exception) {
                // Nothing useful to do.
            }
        }

        val paragraphs = PdfText.toParagraphs(pages)
        val letters = paragraphs.sumOf { p -> p.count { it.isLetter() } }
        if (letters < 40) {
            throw BookParseException("This PDF has no selectable text. It looks like scanned pages, which Narra cannot read yet.")
        }
        val cleanTitle = title?.trim().orEmpty()
        val usableTitle = cleanTitle.length in 2..150 && !cleanTitle.lowercase().startsWith("microsoft word") && !cleanTitle.lowercase().endsWith(".pdf") && !cleanTitle.lowercase().endsWith(".doc") && !cleanTitle.lowercase().endsWith(".docx")
        return ParsedBook(
            title = if (usableTitle) cleanTitle else fallbackTitle,
            author = author?.trim().orEmpty().take(120),
            chapters = Chapterizer.build(Chapterizer.plainTextBlocks(paragraphs))
        )
    }
}
